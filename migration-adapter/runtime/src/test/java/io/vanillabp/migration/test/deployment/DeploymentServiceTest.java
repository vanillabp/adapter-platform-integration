package io.vanillabp.migration.test.deployment;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

import io.vanillabp.integration.adapter.migration.config.AdapterConfigProperties;
import io.vanillabp.integration.adapter.migration.config.AdapterProperties;
import io.vanillabp.integration.adapter.migration.config.DeploymentFailurePolicy;
import io.vanillabp.integration.adapter.migration.config.MigrationAdapterProperties;
import io.vanillabp.integration.adapter.migration.config.WorkflowAdapterProperties;
import io.vanillabp.integration.adapter.migration.config.WorkflowModuleAdapterProperties;
import io.vanillabp.integration.adapter.migration.deployment.DeploymentService;
import io.vanillabp.integration.adapter.migration.deployment.SuspendedWorkflowReporting;
import io.vanillabp.integration.adapter.spi.AdapterDeploymentService;
import io.vanillabp.integration.adapter.spi.AddressedSystem;
import io.vanillabp.integration.extension.spi.ExtensionWiringService;
import io.vanillabp.integration.extension.spi.runtime.SuspendedWorkflowFound;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.integration.test.utils.startup.StartupFindingsReader;
import io.vanillabp.integration.test.utils.startup.StartupFindingsReader.StartupFinding;

@ExtendWith(SuppressOutputExtension.class)
@ExtendWith(MockitoExtension.class)
public class DeploymentServiceTest {

  /**
   * The configuration on which the last deployment of this test ran. A check reports what it
   * finds into the collection of that configuration. So the test reads here what the
   * deployment said.
   */
  private MigrationAdapterProperties lastProperties;

  /**
   * Remembers the configuration which a test built, so that the assertions can read what the
   * deployment reported into it.
   */
  private MigrationAdapterProperties remember(
      final MigrationAdapterProperties properties) {

    lastProperties = properties;
    return properties;

  }

  /**
   * Every message the last deployment reported, whatever its severity.
   */
  private java.util.List<String> reported() {

    return StartupFindingsReader
        .findingsOf(lastProperties.startupFindings())
        .stream()
        .map(StartupFinding::message)
        .toList();

  }

  /**
   * What the last deployment reported as a warning.
   */
  private java.util.List<String> reportedWarnings() {

    return StartupFindingsReader
        .findingsOf(lastProperties.startupFindings())
        .stream()
        .filter(finding -> finding
            .severity() == io.vanillabp.integration.adapter.migration.startup.StartupFindings.Severity.WARNING)
        .map(StartupFinding::message)
        .toList();

  }

  @Mock
  private AdapterDeploymentService<Integer, Integer> adapter1DeploymentService;

  @Mock
  private AdapterDeploymentService<Long, Long> adapter2DeploymentService;

  @Mock
  private ExtensionWiringService<Integer, Integer> adapter1WiringService;

  @Mock
  private ExtensionWiringService<Long, Long> adapter2WiringService;

  @Mock
  private ExtensionWiringService<Integer, Integer> extension1WiringService;

  @Mock
  private ExtensionWiringService<Comparable<Integer>, Comparable<Integer>> interfaceTypeWiringService;

  @BeforeEach
  public void initializeTests() {

    // extension matching uses the DECLARED types of the adapters. Stub them for all tests
    // (real adapters always provide them)
    org.mockito.Mockito.lenient().when(adapter1DeploymentService.getModelType()).thenReturn(Integer.class);
    org.mockito.Mockito.lenient().when(adapter1DeploymentService.getProcessContextType()).thenReturn(Integer.class);
    org.mockito.Mockito.lenient().when(adapter2DeploymentService.getModelType()).thenReturn(Long.class);
    org.mockito.Mockito.lenient().when(adapter2DeploymentService.getProcessContextType()).thenReturn(Long.class);

  }

  @Nested
  @DisplayName("Constructor Tests")
  class ConstructorTests {

    @Test
    @DisplayName("Wiring services are sorted by order")
    public void wiringServicesAreSortedByOrder() {

      when(adapter1WiringService.getOrder()).thenReturn(3);
      when(adapter2WiringService.getOrder()).thenReturn(1);
      when(extension1WiringService.getOrder()).thenReturn(2);

      final var properties = createPropertiesWithAdapter("adapter-test1");
      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService), List.of(adapter1WiringService, extension1WiringService,
              adapter2WiringService));

      // the sorting is internal and can only be tested indirectly, so only the creation is
      // checked
      assertNotNull(testee);

    }

  }

  @Nested
  @DisplayName("deployResources Tests")
  class DeployResourcesTests {

    @Test
    @DisplayName("A reason not to start which was found earlier ends the start before anything is deployed")
    public void aRefusalFoundEarlierEndsTheStartBeforeTheDeployment() {

      final var properties = createPropertiesWithAdapter("adapter-test1");
      // what the checks before the deployment found. They ask the application about itself,
      // and the deployment is the first step which reaches a BPMS
      properties
          .startupFindings()
          .refuse(
              io.vanillabp.integration.spi.startup.StartupTopic.CODE,
              "process 'TestProcess' of workflow module 'test-module'",
              "Nothing can dispatch what this workflow sends to its BPMS.");

      final var failure = assertThrows(
          IllegalStateException.class,
          () -> new DeploymentService(properties, List.of(adapter1DeploymentService), List.of())
              .deployResources(List.of("test-module"), bpmnFilesOnly(location -> Map.of())));

      // the developer reads the message which named the gap in their application, not what
      // the deployment would have run into afterwards
      assertTrue(
          failure.getMessage().contains("Nothing can dispatch what this workflow sends to its BPMS."),
          failure.getMessage());
      verifyNoInteractions(adapter1DeploymentService);

    }

    @Test
    @DisplayName("Correct deployment service is found for configured adapter")
    public void findsCorrectDeploymentServiceForAdapter() {

      final var properties = createPropertiesWithAdapter("adapter-test1");

      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");

      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of("test-process.bpmn",
              createDummyBpmnInputStream()));

      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("TestProcess", 42)));

      when(adapter1DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(100);

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService), List.of());

      testee.deployResources(List.of("test-module"), resourcesLoader);

      // the deployment service of the configured adapter was used
      verify(adapter1DeploymentService).readBpmn(
          eq("test-module"),
          eq("test-process.bpmn"),
          any(InputStream.class),
          eq(false));

    }

    @Test
    @DisplayName("IllegalStateException is thrown when no deployment service exists for adapter")
    public void throwsExceptionWhenNoDeploymentServiceFound() {

      final var properties = createPropertiesWithAdapter("non-existent-adapter");

      final var testee = new DeploymentService(
          properties, List.of(), List.of());

      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(location -> Map.of());

      final var exception = assertThrows(
          IllegalStateException.class,
          () -> testee.deployResources(List.of("test-module"), resourcesLoader));
      assertTrue(exception.getMessage().contains("No deployment service found for adapter"));

    }

    @Test
    @DisplayName("Warning is logged when BPMN contains no executable processes")
    public void logsWarningWhenBpmnHasNoExecutableProcesses() {

      final var properties = createPropertiesWithAdapter("adapter-test1");

      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");

      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of("empty-process.bpmn",
              createDummyBpmnInputStream()));

      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of());

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService), List.of());

      testee.deployResources(List.of("test-module"), resourcesLoader);

      // a warning was reported
      final var reportedScopes = lastProperties
          .startupFindings()
          .findings()
          .stream()
          .filter(finding -> finding.message().contains("contains no executable process"))
          .map(finding -> finding.scope())
          .toList();

      assertEquals(1, reportedScopes.size());
      assertTrue(reportedScopes.getFirst().contains("empty-process.bpmn"));

    }

    @Test
    @DisplayName("BPMN is read, prepared, wired and deployed")
    public void fullDeploymentPipelineIsExecuted() {

      final var properties = createPropertiesWithAdapter("adapter-test1");

      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");

      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of("my-process.bpmn",
              createDummyBpmnInputStream()));

      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("MyProcess", 42)));
      when(adapter1DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(100);

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService), List.of());

      testee.deployResources(List.of("test-module"), resourcesLoader);

      // all steps of the pipeline were called
      verify(adapter1DeploymentService).readBpmn(
          eq("test-module"), eq("my-process.bpmn"), any(InputStream.class), eq(false));
      verify(adapter1DeploymentService).prepareBpmn(
          eq("test-module"), eq(null), eq("my-process.bpmn"), eq("MyProcess"), eq(42));
      verify(adapter1DeploymentService).wireBpmn(
          eq("test-module"), eq("my-process.bpmn"), eq("MyProcess"), eq(42), eq(100));
      verify(adapter1DeploymentService).deployResources(eq("test-module"), eq(100));

    }

    @Test
    @DisplayName("A DMN file is read after the processes, into the context they produced")
    public void aDecisionTableTravelsWithTheProcessesCallingIt() throws Exception {

      final var properties = createPropertiesWithAdapter("adapter-test1");
      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");

      // a ByteArrayInputStream cannot say whether it was closed. So the test brings a stream
      // which remembers it
      final var closed = new java.util.concurrent.atomic.AtomicBoolean();
      final var decisionTable = new java.io.FilterInputStream(createDummyBpmnInputStream()) {

        @Override
        public void close() throws java.io.IOException {

          closed.set(true);
          super.close();

        }

      };
      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = (
          location,
          extension) -> DeploymentService.BPMN_EXTENSION.equals(extension)
              ? Map.of("my-process.bpmn", createDummyBpmnInputStream())
              : Map.of("rating.dmn", decisionTable);

      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("MyProcess", 42)));
      when(adapter1DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(100);
      when(adapter1DeploymentService.readDmn(anyString(), any(), anyString(), any(InputStream.class)))
          .thenReturn(200);

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService), List.of());

      testee.deployResources(List.of("test-module"), resourcesLoader);

      // the decision table is added to the context which the processes produced. What the
      // adapter returned from it is what gets deployed
      verify(adapter1DeploymentService).readDmn(
          eq("test-module"), eq(100), eq("rating.dmn"), any(InputStream.class));
      verify(adapter1DeploymentService).deployResources(eq("test-module"), eq(200));
      assertTrue(
          closed.get(),
          "the pipeline owns the stream of a DMN file and closes it, like it does for BPMN");

    }

    @Test
    @DisplayName("A module without an executable process is told that its DMN is not deployed either")
    public void aModuleWithoutProcessesDeploysNoDecisionTableEither() {

      final var properties = createPropertiesWithAdapter("adapter-test1");
      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");
      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of());

      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of("empty-process.bpmn", createDummyBpmnInputStream()));

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService), List.of());

      testee.deployResources(List.of("test-module"), resourcesLoader);

      final var warnings = reportedWarnings();

      assertTrue(
          warnings.stream().anyMatch(message -> message.contains("DMN")),
          "the message says that a decision table alone is not deployed, logged: "
              + warnings);
      verify(adapter1DeploymentService, never())
          .readDmn(anyString(), any(), anyString(), any(InputStream.class));

    }

    @Test
    @DisplayName("Multiple BPMN files are processed sequentially with shared context")
    public void multipleBpmnFilesShareProcessingContext() {

      final var properties = createPropertiesWithAdapter("adapter-test1");

      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");

      // two BPMN files, in a LinkedHashMap to keep their order
      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(location -> {
        final var resources = new LinkedHashMap<String, InputStream>();
        resources.put("process1.bpmn", createDummyBpmnInputStream());
        resources.put("process2.bpmn", createDummyBpmnInputStream());
        return resources;
      });

      // the first BPMN file creates the context, the second one uses it
      when(adapter1DeploymentService.readBpmn(anyString(), eq("process1.bpmn"), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("Process1", 1)));
      when(adapter1DeploymentService.readBpmn(anyString(), eq("process2.bpmn"), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("Process2", 2)));
      when(adapter1DeploymentService.prepareBpmn(anyString(), eq(null), eq("process1.bpmn"), anyString(), any()))
          .thenReturn(100);
      when(adapter1DeploymentService.prepareBpmn(anyString(), eq(100), eq("process2.bpmn"), anyString(), any()))
          .thenReturn(100);

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService), List.of());

      testee.deployResources(List.of("test-module"), resourcesLoader);

      // prepareBpmn for process2 receives the context from process1
      verify(adapter1DeploymentService).prepareBpmn(
          eq("test-module"), eq(null), eq("process1.bpmn"), eq("Process1"), eq(1));
      verify(adapter1DeploymentService).prepareBpmn(
          eq("test-module"), eq(100), eq("process2.bpmn"), eq("Process2"), eq(2));

    }

    @Test
    @DisplayName("All executable processes of a single BPMN file are processed with threaded context")
    public void allProcessesOfBpmnFileAreProcessedWithThreadedContext() {

      final var properties = createPropertiesWithAdapter("adapter-test1");

      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");

      // a single BPMN file with two executable processes
      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of("multi-process.bpmn",
              createDummyBpmnInputStream()));

      // readBpmn returns TWO executable processes for the same file
      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("ProcessA", 41), Map.entry("ProcessB", 42)));

      // the context of the first process has to be passed to the second process as the
      // existing context
      when(adapter1DeploymentService.prepareBpmn(anyString(), eq(null), anyString(), eq("ProcessA"), eq(41)))
          .thenReturn(100);
      when(adapter1DeploymentService.prepareBpmn(anyString(), eq(100), anyString(), eq("ProcessB"), eq(42)))
          .thenReturn(200);

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService), List.of());

      testee.deployResources(List.of("test-module"), resourcesLoader);

      // BOTH processes are wired with their own context
      verify(adapter1DeploymentService).wireBpmn(
          eq("test-module"), eq("multi-process.bpmn"), eq("ProcessA"), eq(41), eq(100));
      verify(adapter1DeploymentService).wireBpmn(
          eq("test-module"), eq("multi-process.bpmn"), eq("ProcessB"), eq(42), eq(200));

      // the FINAL context is deployed
      verify(adapter1DeploymentService).deployResources(eq("test-module"), eq(200));

    }

    @Test
    @DisplayName("Extension wiring services receive the same processing context as the adapter")
    public void extensionWiringServicesReceiveSameContextAsAdapter() {

      final var properties = createPropertiesWithAdapter("adapter-test1");

      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");

      // getOrder() is not called when there is only one service in the list
      lenient().when(adapter1WiringService.getOrder()).thenReturn(1);
      when(adapter1WiringService.getModelType()).thenReturn(Integer.class);
      when(adapter1WiringService.getProcessContextType()).thenReturn(Integer.class);

      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of("process.bpmn",
              createDummyBpmnInputStream()));

      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("TestProcess", 42)));
      when(adapter1DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(100);

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService), List.of(adapter1WiringService));

      testee.deployResources(List.of("test-module"), resourcesLoader);

      // the extension receives the context which prepareBpmn returned (the same one passed to
      // the adapter's wireBpmn), not the context of an earlier file
      verify(adapter1DeploymentService).wireBpmn(
          eq("test-module"), eq("process.bpmn"), eq("TestProcess"), eq(42), eq(100));
      verify(adapter1WiringService).wireBpmn(
          eq("test-module"), eq("process.bpmn"), eq("TestProcess"), eq(42), eq(100));

    }

    @Test
    @DisplayName("Extension wiring services declaring an interface as model type are matched")
    public void extensionWiringServicesWithInterfaceModelTypeAreMatched() {

      final var properties = createPropertiesWithAdapter("adapter-test1");

      // the model and context types of the adapter are classes
      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");
      when(adapter1DeploymentService.getModelType()).thenReturn(Integer.class);
      when(adapter1DeploymentService.getProcessContextType()).thenReturn(Integer.class);

      // a wiring service which declares INTERFACES as model and context types
      lenient().when(interfaceTypeWiringService.getOrder()).thenReturn(1);
      doReturn(Comparable.class).when(interfaceTypeWiringService).getModelType();
      doReturn(Comparable.class).when(interfaceTypeWiringService).getProcessContextType();

      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of("process.bpmn",
              createDummyBpmnInputStream()));

      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("TestProcess", 42)));
      when(adapter1DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(100);

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService), List.of(interfaceTypeWiringService));

      testee.deployResources(List.of("test-module"), resourcesLoader);

      // the extension is matched by assignability (Integer implements Comparable)
      verify(interfaceTypeWiringService).wireBpmn(
          eq("test-module"), eq("process.bpmn"), eq("TestProcess"), eq(42), eq(100));

      testee.startWorkflowProcessing(List.of("test-module"));

      // the extension is also started by assignability
      verify(interfaceTypeWiringService).startWorkflowProcessing(eq("test-module"), eq(100));

    }

    @Test
    @DisplayName("All prioritized adapters are deployed and started")
    public void allPrioritizedAdaptersAreDeployedAndStarted() {

      final var properties = createPropertiesWithAdapters("adapter-test1", "adapter-test2");

      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");
      when(adapter2DeploymentService.getAdapterId()).thenReturn("adapter-test2");

      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of("process.bpmn",
              createDummyBpmnInputStream()));

      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("TestProcess", 42)));
      when(adapter1DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(100);
      when(adapter2DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("TestProcess", 4711L)));
      when(adapter2DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(4200L);

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService, adapter2DeploymentService), List.of());

      testee.deployResources(List.of("test-module"), resourcesLoader);

      // the resources are deployed to BOTH adapters
      verify(adapter1DeploymentService).deployResources(eq("test-module"), eq(100));
      verify(adapter2DeploymentService).deployResources(eq("test-module"), eq(4200L));

      testee.startWorkflowProcessing(List.of("test-module"));

      // BOTH adapters keep processing workflows, which a BPMS migration needs
      verify(adapter1DeploymentService).startWorkflowProcessing(eq("test-module"), eq(100));
      verify(adapter2DeploymentService).startWorkflowProcessing(eq("test-module"), eq(4200L));

    }

    @Test
    @DisplayName("Extension wiring services are filtered by model type and process context type")
    public void extensionWiringServicesAreFilteredAndCalled() {

      final var properties = createPropertiesWithAdapter("adapter-test1");

      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");

      // the constructor sorts the wiring services by their order
      when(adapter1WiringService.getOrder()).thenReturn(1);
      when(adapter1WiringService.getModelType()).thenReturn(Integer.class);
      when(adapter1WiringService.getProcessContextType()).thenReturn(Integer.class);
      when(adapter2WiringService.getOrder()).thenReturn(2);
      lenient().when(adapter2WiringService.getModelType()).thenReturn(Long.class);
      lenient().when(adapter2WiringService.getProcessContextType()).thenReturn(Long.class);

      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of("process.bpmn",
              createDummyBpmnInputStream()));

      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("TestProcess", 42)));
      when(adapter1DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(100);

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService), List.of(adapter1WiringService, adapter2WiringService));

      testee.deployResources(List.of("test-module"), resourcesLoader);

      // adapter1WiringService is called, because Integer/Integer matches
      verify(adapter1WiringService).wireBpmn(
          eq("test-module"), eq("process.bpmn"), eq("TestProcess"), eq(42), any());

      // adapter2WiringService is NOT called, because Long/Long does not match Integer/Integer
      verify(adapter2WiringService, never()).wireBpmn(anyString(), anyString(), anyString(), any(), any());

    }

    @Test
    @DisplayName("VanillaBP BPMN flag is passed correctly to readBpmn")
    public void vanillaBpBpmnFlagIsPassedCorrectly() {

      // properties with a VanillaBP resources location which is not specific to an adapter
      final var properties = remember(MigrationAdapterProperties
          .builder()
          .adapters(Map.of("adapter-test1", AdapterConfigProperties.ofType("dummy")))
          .prioritizedAdapters(List.of("adapter-test1"))
          .resourcesLocation("classpath:vanillabp-processes")
          .workflowModules(Map.of(
              "test-module",
              WorkflowModuleAdapterProperties
                  .builder()
                  .workflowModuleId("test-module")
                  .build()))
          .build());
      properties.validateAndLink();

      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");

      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of("process.bpmn",
              createDummyBpmnInputStream()));

      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("TestProcess", 42)));
      when(adapter1DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(100);

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService), List.of());

      testee.deployResources(List.of("test-module"), resourcesLoader);

      // isVanillaBpBpmn is true with the global resourcesLocation
      verify(adapter1DeploymentService).readBpmn(
          eq("test-module"), eq("process.bpmn"), any(InputStream.class), eq(true));

    }

    @Test
    @DisplayName("Each kind of location hands the adapter its own value of the flag, in one deployment")
    public void eachKindOfLocationHandsTheAdapterItsOwnFlag() {

      // the first adapter has a location of its own in the module. The second has none, so
      // it reads the neutral location of the application
      final var properties = remember(MigrationAdapterProperties
          .builder()
          .adapters(Map.of(
              "adapter-test1", AdapterConfigProperties.ofType("dummy"),
              "adapter-test2", AdapterConfigProperties.ofType("dummy")))
          .resourcesLocation("classpath:vanillabp-processes")
          .workflowModules(Map.of(
              "test-module",
              WorkflowModuleAdapterProperties
                  .builder()
                  .workflowModuleId("test-module")
                  .prioritizedAdapters(List.of("adapter-test1", "adapter-test2"))
                  .adapters(Map.of(
                      "adapter-test1",
                      AdapterProperties
                          .builder()
                          .resourcesLocation("classpath:test-module/processes/adapter-test1")
                          .build()))
                  .build()))
          .build());
      properties.validateAndLink();

      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");
      when(adapter2DeploymentService.getAdapterId()).thenReturn("adapter-test2");
      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of(
              location.endsWith("adapter-test1") ? "for-one-bpms.bpmn" : "for-every-bpms.bpmn",
              createDummyBpmnInputStream()));
      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("TestProcess", 42)));
      when(adapter1DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(100);
      when(adapter2DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("TestProcess", 4711L)));
      when(adapter2DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(4200L);

      new DeploymentService(properties, List.of(adapter1DeploymentService, adapter2DeploymentService), List.of())
          .deployResources(List.of("test-module"), resourcesLoader);

      // a location of one adapter holds a model for that BPMS
      verify(adapter1DeploymentService).readBpmn(
          eq("test-module"), eq("for-one-bpms.bpmn"), any(InputStream.class), eq(false));
      // the neutral location holds plain BPMN, meant for every BPMS
      verify(adapter2DeploymentService).readBpmn(
          eq("test-module"), eq("for-every-bpms.bpmn"), any(InputStream.class), eq(true));

    }

  }

  @Nested
  @DisplayName("startWorkflowProcessing Tests")
  class StartWorkflowProcessingTests {

    @Test
    @DisplayName("startWorkflowProcessing is called for deployed modules")
    public void startWorkflowProcessingIsCalledForDeployedModules() {

      final var properties = createPropertiesWithAdapter("adapter-test1");

      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");

      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of("process.bpmn",
              createDummyBpmnInputStream()));

      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("TestProcess", 42)));
      when(adapter1DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(100);

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService), List.of());

      testee.deployResources(List.of("test-module"), resourcesLoader);

      testee.startWorkflowProcessing(List.of("test-module"));

      verify(adapter1DeploymentService).startWorkflowProcessing(eq("test-module"), eq(100));

    }

    @Test
    @DisplayName("startWorkflowProcessing skips non-deployed modules")
    public void startWorkflowProcessingSkipsNonDeployedModules() {

      final var properties = createPropertiesWithAdapter("adapter-test1");

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService), List.of());

      testee.startWorkflowProcessing(List.of("non-deployed-module"));

      verify(adapter1DeploymentService, never()).startWorkflowProcessing(anyString(), any());

    }

    @Test
    @DisplayName("Extension wiring services are called on start")
    public void extensionWiringServicesAreCalledOnStart() {

      final var properties = createPropertiesWithAdapter("adapter-test1");

      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");
      when(adapter1DeploymentService.getModelType()).thenReturn(Integer.class);
      when(adapter1DeploymentService.getProcessContextType()).thenReturn(Integer.class);

      // getOrder() is not called when there is only one service in the list
      lenient().when(adapter1WiringService.getOrder()).thenReturn(1);
      when(adapter1WiringService.getModelType()).thenReturn(Integer.class);
      when(adapter1WiringService.getProcessContextType()).thenReturn(Integer.class);

      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of("process.bpmn",
              createDummyBpmnInputStream()));

      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("TestProcess", 42)));
      when(adapter1DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(100);

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService), List.of(adapter1WiringService));

      testee.deployResources(List.of("test-module"), resourcesLoader);
      testee.startWorkflowProcessing(List.of("test-module"));

      verify(adapter1WiringService).startWorkflowProcessing(eq("test-module"), eq(100));

    }

    @Test
    @DisplayName("Only matching extension wiring services are called on start")
    public void onlyMatchingExtensionWiringServicesAreCalledOnStart() {

      final var properties = createPropertiesWithAdapter("adapter-test1");

      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");
      when(adapter1DeploymentService.getModelType()).thenReturn(Integer.class);
      when(adapter1DeploymentService.getProcessContextType()).thenReturn(Integer.class);

      when(adapter1WiringService.getOrder()).thenReturn(1);
      when(adapter1WiringService.getModelType()).thenReturn(Integer.class);
      when(adapter1WiringService.getProcessContextType()).thenReturn(Integer.class);
      when(adapter2WiringService.getOrder()).thenReturn(2);
      lenient().when(adapter2WiringService.getModelType()).thenReturn(Long.class);
      lenient().when(adapter2WiringService.getProcessContextType()).thenReturn(Long.class);

      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of("process.bpmn",
              createDummyBpmnInputStream()));

      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("TestProcess", 42)));
      when(adapter1DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(100);

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService), List.of(adapter1WiringService, adapter2WiringService));

      testee.deployResources(List.of("test-module"), resourcesLoader);
      testee.startWorkflowProcessing(List.of("test-module"));

      // adapter1WiringService is called, because it matches
      verify(adapter1WiringService).startWorkflowProcessing(eq("test-module"), eq(100));

      // adapter2WiringService is NOT called, because it does not match
      verify(adapter2WiringService, never()).startWorkflowProcessing(anyString(), any());

    }

  }

  @Nested
  @DisplayName("An adapter runs before every extension")
  class AdapterBeforeExtensionsTests {

    /**
     * The promise on which every extension builds. The adapter of the BPMS has wired a BPMN
     * process before an extension sees it. And it processes workflows before an extension is
     * started. So an extension can hook in its own listeners relative to what the adapter put
     * there, instead of at a position it has to guess. The way down is the mirror image, and
     * {@code extensionWiringServicesAreStoppedBeforeAdapter} holds it.
     */
    @Test
    @DisplayName("The adapter wires and starts a process before any extension does")
    public void theAdapterIsFirstOnTheWayUp() {

      final var properties = createPropertiesWithAdapter("adapter-test1");
      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");
      when(adapter1WiringService.getModelType()).thenReturn(Integer.class);
      when(adapter1WiringService.getProcessContextType()).thenReturn(Integer.class);
      when(extension1WiringService.getModelType()).thenReturn(Integer.class);
      when(extension1WiringService.getProcessContextType()).thenReturn(Integer.class);
      // the two extensions are ordered by what they ask for. They are handed in the other
      // order, to show that the order of the list decides nothing
      when(adapter1WiringService.getOrder()).thenReturn(1);
      when(extension1WiringService.getOrder()).thenReturn(2);
      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("TestProcess", 42)));
      when(adapter1DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(100);

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService), List.of(extension1WiringService, adapter1WiringService));

      testee
          .deployResources(
              List.of("test-module"),
              bpmnFilesOnly(location -> Map.of("process.bpmn", createDummyBpmnInputStream())));
      testee.startWorkflowProcessing(List.of("test-module"));

      final var order = Mockito
          .inOrder(adapter1DeploymentService, adapter1WiringService, extension1WiringService);
      order
          .verify(adapter1DeploymentService)
          .wireBpmn(eq("test-module"), eq("process.bpmn"), eq("TestProcess"), eq(42), eq(100));
      order
          .verify(adapter1WiringService)
          .wireBpmn(eq("test-module"), eq("process.bpmn"), eq("TestProcess"), eq(42), eq(100));
      order
          .verify(extension1WiringService)
          .wireBpmn(eq("test-module"), eq("process.bpmn"), eq("TestProcess"), eq(42), eq(100));
      order
          .verify(adapter1DeploymentService)
          .startWorkflowProcessing(eq("test-module"), eq(100));
      order
          .verify(adapter1WiringService)
          .startWorkflowProcessing(eq("test-module"), eq(100));
      order
          .verify(extension1WiringService)
          .startWorkflowProcessing(eq("test-module"), eq(100));

    }

  }

  @Nested
  @DisplayName("stopWorkflowProcessing Tests")
  class StopWorkflowProcessingTests {

    @Test
    @DisplayName("stopWorkflowProcessing is called for deployed modules using the deployed context")
    public void stopWorkflowProcessingIsCalledForDeployedModules() {

      final var properties = createPropertiesWithAdapter("adapter-test1");

      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");

      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of("process.bpmn",
              createDummyBpmnInputStream()));

      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("TestProcess", 42)));
      when(adapter1DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(100);

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService), List.of());

      testee.deployResources(List.of("test-module"), resourcesLoader);
      testee.startWorkflowProcessing(List.of("test-module"));
      testee.stopWorkflowProcessing(List.of("test-module"));

      // stopWorkflowProcessing was called with the deployed context
      verify(adapter1DeploymentService).stopWorkflowProcessing(eq("test-module"), eq(100));

    }

    @Test
    @DisplayName("stopWorkflowProcessing skips non-deployed modules")
    public void stopWorkflowProcessingSkipsNonDeployedModules() {

      final var properties = createPropertiesWithAdapter("adapter-test1");

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService), List.of());

      testee.stopWorkflowProcessing(List.of("non-deployed-module"));

      verify(adapter1DeploymentService, never()).stopWorkflowProcessing(anyString(), any());

    }

    @Test
    @DisplayName("Matching extension wiring services are stopped before the adapter")
    public void extensionWiringServicesAreStoppedBeforeAdapters() {

      final var properties = createPropertiesWithAdapter("adapter-test1");

      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");
      when(adapter1DeploymentService.getModelType()).thenReturn(Integer.class);
      when(adapter1DeploymentService.getProcessContextType()).thenReturn(Integer.class);

      when(adapter1WiringService.getOrder()).thenReturn(1);
      when(adapter1WiringService.getModelType()).thenReturn(Integer.class);
      when(adapter1WiringService.getProcessContextType()).thenReturn(Integer.class);
      when(adapter2WiringService.getOrder()).thenReturn(2);
      lenient().when(adapter2WiringService.getModelType()).thenReturn(Long.class);
      lenient().when(adapter2WiringService.getProcessContextType()).thenReturn(Long.class);

      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of("process.bpmn",
              createDummyBpmnInputStream()));

      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("TestProcess", 42)));
      when(adapter1DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(100);

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService), List.of(adapter1WiringService, adapter2WiringService));

      testee.deployResources(List.of("test-module"), resourcesLoader);
      testee.startWorkflowProcessing(List.of("test-module"));
      testee.stopWorkflowProcessing(List.of("test-module"));

      // the matching extension is stopped BEFORE the adapter (the reverse of the start order)
      final var inOrder = Mockito.inOrder(adapter1WiringService, adapter1DeploymentService);
      inOrder.verify(adapter1WiringService).stopWorkflowProcessing(eq("test-module"), eq(100));
      inOrder.verify(adapter1DeploymentService).stopWorkflowProcessing(eq("test-module"), eq(100));

      // the extension which does not match is NOT stopped
      verify(adapter2WiringService, never()).stopWorkflowProcessing(anyString(), any());

    }

  }

  @Nested
  @DisplayName("Deployment-failure policy Tests")
  class DeploymentFailurePolicyTests {

    @Test
    @DisplayName("Failure of a non-first-priority adapter with policy 'warn' boots anyway")
    public void nonPrimaryAdapterFailureWithWarnPolicyBootsAnyway() {

      // TWO prioritized adapters, and the second one may fail
      final var properties = createPropertiesWithAdapters("adapter-test1", "adapter-test2");
      properties.getAdapters().get("adapter-test2").setDeploymentFailure(DeploymentFailurePolicy.WARN);

      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");
      when(adapter2DeploymentService.getAdapterId()).thenReturn("adapter-test2");

      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of("process.bpmn",
              createDummyBpmnInputStream()));

      // the first adapter deploys fine, the second one fails (for example an old BPMS which
      // cannot be reached)
      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("TestProcess", 42)));
      when(adapter1DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(100);
      when(adapter2DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenThrow(new IllegalStateException("BPMS unreachable"));

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService, adapter2DeploymentService), List.of());

      // the deployment does NOT fail
      testee.deployResources(List.of("test-module"), resourcesLoader);

      // the first adapter was deployed
      verify(adapter1DeploymentService).deployResources(eq("test-module"), eq(100));

      // a warning which names the failing adapter was reported
      final var warningLogs = reportedWarnings()
          .stream()
          .filter(message -> message.contains("adapter-test2"))
          .filter(message -> message.contains("deployment-failure"))
          .toList();
      assertEquals(1, warningLogs.size());

      // only the adapter which deployed successfully starts processing
      testee.startWorkflowProcessing(List.of("test-module"));
      verify(adapter1DeploymentService).startWorkflowProcessing(eq("test-module"), eq(100));
      verify(adapter2DeploymentService, never()).startWorkflowProcessing(anyString(), any());

    }

    @Test
    @DisplayName("Failure of the first-priority adapter fails the boot even with policy 'warn'")
    public void primaryAdapterFailureFailsEvenWithWarnPolicy() {

      // TWO prioritized adapters, and the FIRST one may fail (the policy is ignored)
      final var properties = createPropertiesWithAdapters("adapter-test1", "adapter-test2");
      properties.getAdapters().get("adapter-test1").setDeploymentFailure(DeploymentFailurePolicy.WARN);

      // the first adapter fails
      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");
      lenient().when(adapter2DeploymentService.getAdapterId()).thenReturn("adapter-test2");
      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenThrow(new IllegalStateException("BPMS unreachable"));

      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of("process.bpmn",
              createDummyBpmnInputStream()));

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService, adapter2DeploymentService), List.of());

      // the deployment fails
      final var exception = assertThrows(
          IllegalStateException.class,
          () -> testee.deployResources(List.of("test-module"), resourcesLoader));
      assertTrue(exception.getMessage().contains("BPMS unreachable"));

    }

    @Test
    @DisplayName("Failure of a non-first-priority adapter fails the boot by default")
    public void nonPrimaryAdapterFailureFailsByDefault() {

      // TWO prioritized adapters without any deployment-failure policy
      final var properties = createPropertiesWithAdapters("adapter-test1", "adapter-test2");

      // the second adapter fails
      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");
      when(adapter2DeploymentService.getAdapterId()).thenReturn("adapter-test2");
      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("TestProcess", 42)));
      when(adapter1DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(100);
      when(adapter2DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenThrow(new IllegalStateException("BPMS unreachable"));

      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of("process.bpmn",
              createDummyBpmnInputStream()));

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService, adapter2DeploymentService), List.of());

      // the deployment fails ('deployment-failure' defaults to 'fail')
      final var exception = assertThrows(
          IllegalStateException.class,
          () -> testee.deployResources(List.of("test-module"), resourcesLoader));
      assertTrue(exception.getMessage().contains("BPMS unreachable"));

    }

  }

  @Nested
  @DisplayName("Workflow-level priorities Tests")
  class WorkflowLevelPrioritiesTests {

    @Test
    @DisplayName("Adapter named at the workflow level only receives the module's deployment (union)")
    public void workflowLevelAdapterIsIncludedInDeploymentUnion() {

      // the list of the module names adapter-test1 only, and one workflow overrides it with
      // adapter-test2
      final var properties = createPropertiesWithWorkflowOverride(
          List.of("adapter-test1"),
          "ProcessOnB",
          List.of("adapter-test2"));

      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");
      when(adapter2DeploymentService.getAdapterId()).thenReturn("adapter-test2");

      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of("process.bpmn",
              createDummyBpmnInputStream()));

      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("ProcessOnB", 42)));
      when(adapter1DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(100);
      when(adapter2DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("ProcessOnB", 4711L)));
      when(adapter2DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(4200L);

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService, adapter2DeploymentService), List.of());

      testee.deployResources(List.of("test-module"), resourcesLoader);

      // BOTH adapters receive the module's resources, although the list of the module names
      // adapter-test1 only. Otherwise starting 'ProcessOnB' with adapter-test2 would fail at
      // runtime
      verify(adapter1DeploymentService).deployResources(eq("test-module"), eq(100));
      verify(adapter2DeploymentService).deployResources(eq("test-module"), eq(4200L));

      testee.startWorkflowProcessing(List.of("test-module"));

      // BOTH adapters start processing workflows
      verify(adapter1DeploymentService).startWorkflowProcessing(eq("test-module"), eq(100));
      verify(adapter2DeploymentService).startWorkflowProcessing(eq("test-module"), eq(4200L));

    }

    @Test
    @DisplayName("Failure of an adapter being first priority for a single workflow fails the boot even with policy 'warn'")
    public void workflowLevelFirstPriorityAdapterFailureFailsEvenWithWarnPolicy() {

      // adapter-test2 is NOT first for the module, but it IS first for one workflow
      final var properties = createPropertiesWithWorkflowOverride(
          List.of("adapter-test1", "adapter-test2"),
          "ProcessOnB",
          List.of("adapter-test2", "adapter-test1"));
      properties.getAdapters().get("adapter-test2").setDeploymentFailure(DeploymentFailurePolicy.WARN);

      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");
      when(adapter2DeploymentService.getAdapterId()).thenReturn("adapter-test2");

      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of("process.bpmn",
              createDummyBpmnInputStream()));

      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("ProcessOnB", 42)));
      when(adapter1DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(100);
      when(adapter2DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenThrow(new IllegalStateException("BPMS unreachable"));

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService, adapter2DeploymentService), List.of());

      // the deployment fails although the policy is 'warn'. 'ProcessOnB' could not be started
      // without adapter-test2
      final var exception = assertThrows(
          IllegalStateException.class,
          () -> testee.deployResources(List.of("test-module"), resourcesLoader));
      assertTrue(exception.getMessage().contains("BPMS unreachable"));

    }

    @Test
    @DisplayName("Configured workflow ID matching no BPMN process is reported by a WARN naming the known IDs")
    public void unknownConfiguredWorkflowIdIsWarned() {

      final var properties = createPropertiesWithWorkflowOverride(
          List.of("adapter-test1"),
          "NoSuchProcess",
          List.of());

      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");

      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of("process.bpmn",
              createDummyBpmnInputStream()));

      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("TestProcess", 42)));
      when(adapter1DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(100);

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService), List.of());

      // only a WARN, because the BPMN may arrive later (for example during a BPMS migration)
      testee.deployResources(List.of("test-module"), resourcesLoader);

      final var warningLogs = reportedWarnings()
          .stream()
          .filter(msg -> msg.contains("vanillabp.workflow-modules.test-module.workflows.NoSuchProcess"))
          .toList();
      assertEquals(1, warningLogs.size());
      assertTrue(warningLogs.getFirst().contains("'TestProcess'"));

    }

    @Test
    @DisplayName("Configured workflow ID matching a BPMN process is not warned about")
    public void knownConfiguredWorkflowIdIsNotWarned() {

      final var properties = createPropertiesWithWorkflowOverride(
          List.of("adapter-test1"),
          "TestProcess",
          List.of());

      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");

      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of("process.bpmn",
              createDummyBpmnInputStream()));

      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("TestProcess", 42)));
      when(adapter1DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(100);

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService), List.of());

      testee.deployResources(List.of("test-module"), resourcesLoader);

      assertTrue(reportedWarnings()
          .stream()
          .noneMatch(msg -> msg.contains("workflows.TestProcess")));

    }

  }

  @Nested
  @DisplayName("BPMN processes no workflow service claims")
  class UnclaimedBpmnProcessesTests {

    private static final String FILE = "two-processes.bpmn";

    /**
     * A wiring interface whose application claims the given processes of 'test-module', and no
     * other. The registry answers that once the workflow services are registered.
     */
    private io.vanillabp.integration.adapter.spi.workflowtask.WorkflowTaskWiring wiringClaiming(
        final String... claimedProcessIds) {

      return new io.vanillabp.integration.adapter.spi.workflowtask.WorkflowTaskWiring() {

        @Override
        public void validateTaskWiring(
            final String workflowModuleId,
            final String bpmnProcessId,
            final java.util.Collection<io.vanillabp.integration.adapter.spi.workflowtask.BpmnTaskSpec> tasks) {
        }

        @Override
        public void validateNoUnwiredWorkflowTaskMethods(
            final String workflowModuleId) {
        }

        @Override
        public String resolveWorkflowAggregateIdName(
            final String workflowModuleId,
            final String bpmnProcessId) {

          if (List.of(claimedProcessIds).contains(bpmnProcessId)) {
            return "id";
          }
          throw new IllegalStateException("No @WorkflowService class is registered for "
              + bpmnProcessId);

        }

      };

    }

    /**
     * The configuration of 'test-module', deployed by 'adapter-test1', with a section for the
     * process 'Unclaimed' where one is given.
     */
    private MigrationAdapterProperties propertiesWith(
        final WorkflowAdapterProperties unclaimedWorkflow,
        final Boolean moduleSaysImplementedExternally) {

      final var properties = MigrationAdapterProperties
          .builder()
          .adapters(Map.of(
              "adapter-test1", AdapterConfigProperties.ofType("dummy"),
              "adapter-test2", AdapterConfigProperties.ofType("dummy")))
          .workflowModules(Map.of(
              "test-module",
              WorkflowModuleAdapterProperties
                  .builder()
                  .workflowModuleId("test-module")
                  .prioritizedAdapters(List.of("adapter-test1"))
                  .implementedExternally(moduleSaysImplementedExternally)
                  .adapters(Map.of("adapter-test1", AdapterProperties
                      .builder()
                      .resourcesLocation("classpath:test-module/processes")
                      .build()))
                  .workflows(unclaimedWorkflow == null
                      ? Map.of()
                      : Map.of("Unclaimed", unclaimedWorkflow))
                  .build()))
          .build();
      properties.validateAndLink();
      return remember(properties);

    }

    private void deployTwoProcessesOfOneFile(
        final MigrationAdapterProperties properties,
        final io.vanillabp.integration.adapter.spi.workflowtask.WorkflowTaskWiring workflowTaskWiring) {

      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");

      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of(FILE, createDummyBpmnInputStream()));

      // one file with two executable processes. A modeller produces that by drawing a called
      // process next to the calling one
      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("Claiming", 42), Map.entry("Unclaimed", 43)));
      when(adapter1DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(100);

      new DeploymentService(properties, List.of(adapter1DeploymentService), List.of(), workflowTaskWiring)
          .deployResources(List.of("test-module"), resourcesLoader);

    }

    private String refusalOf(
        final MigrationAdapterProperties properties,
        final io.vanillabp.integration.adapter.spi.workflowtask.WorkflowTaskWiring workflowTaskWiring) {

      final var refusal = assertThrows(
          IllegalStateException.class,
          () -> deployTwoProcessesOfOneFile(properties, workflowTaskWiring));
      verify(adapter1DeploymentService, never()).deployResources(anyString(), any());
      return refusal.getMessage();

    }

    @Test
    @DisplayName("The start ends, naming the process, its file, the workflow module and both ways out")
    public void anUnclaimedProcessEndsTheStart() {

      final var refusal = refusalOf(propertiesWith(null, null), wiringClaiming("Claiming"));

      assertTrue(refusal.contains("Workflow module 'test-module' deploys BPMN processes which no "
          + "@WorkflowService class of this application claims"), refusal);
      assertTrue(refusal.contains("process 'Unclaimed' of file 'two-processes.bpmn'"), refusal);
      assertTrue(refusal.contains("@WorkflowService(bpmnProcess"), refusal);
      assertTrue(refusal.contains(
          "vanillabp.workflow-modules.test-module.workflows.Unclaimed.implemented-externally=true"), refusal);
      assertFalse(refusal.contains("'Claiming'"), "the claimed process of the same file is not named: "
          + refusal);

    }

    @Test
    @DisplayName("A process marked as somebody else's is deployed with its file and not reported")
    public void aMarkedProcessIsDeployed() {

      deployTwoProcessesOfOneFile(
          propertiesWith(WorkflowAdapterProperties
              .builder()
              .bpmnProcessId("Unclaimed")
              .implementedExternally(true)
              .build(), null),
          wiringClaiming("Claiming"));

      verify(adapter1DeploymentService).deployResources(eq("test-module"), eq(100));
      assertTrue(
          reported()
              .stream()
              .noneMatch(message -> message.contains("no @WorkflowService class")),
          "a process the application marked is not reported: "
              + reported());

    }

    @Test
    @DisplayName("A process marked for the deploying adapter is deployed")
    public void aProcessMarkedForTheAdapterIsDeployed() {

      deployTwoProcessesOfOneFile(
          propertiesWith(WorkflowAdapterProperties
              .builder()
              .bpmnProcessId("Unclaimed")
              .adapters(Map.of("adapter-test1", AdapterProperties
                  .builder()
                  .implementedExternally(true)
                  .build()))
              .build(), null),
          wiringClaiming("Claiming"));

      verify(adapter1DeploymentService).deployResources(eq("test-module"), eq(100));

    }

    @Test
    @DisplayName("A process marked for another adapter ends the start")
    public void aProcessMarkedForAnotherAdapterEndsTheStart() {

      final var refusal = refusalOf(
          propertiesWith(WorkflowAdapterProperties
              .builder()
              .bpmnProcessId("Unclaimed")
              .adapters(Map.of("adapter-test2", AdapterProperties
                  .builder()
                  .implementedExternally(true)
                  .build()))
              .build(), null),
          wiringClaiming("Claiming"));

      assertTrue(refusal.contains("process 'Unclaimed' of file 'two-processes.bpmn'"), refusal);

    }

    @Test
    @DisplayName("A line at the workflow module does not mark a process nobody claims")
    public void aLineAtTheModuleMarksNoProcess() {

      final var refusal = refusalOf(propertiesWith(null, true), wiringClaiming("Claiming"));

      assertTrue(refusal.contains("process 'Unclaimed' of file 'two-processes.bpmn'"), refusal);

    }

    @Test
    @DisplayName("A line at the workflow saying false is no mark")
    public void aLineSayingFalseIsNoMark() {

      final var refusal = refusalOf(
          propertiesWith(WorkflowAdapterProperties
              .builder()
              .bpmnProcessId("Unclaimed")
              .implementedExternally(false)
              .build(), null),
          wiringClaiming("Claiming"));

      assertTrue(refusal.contains("process 'Unclaimed' of file 'two-processes.bpmn'"), refusal);

    }

    @Test
    @DisplayName("A module whose processes are all claimed is deployed and not reported")
    public void claimedProcessesAreDeployed() {

      deployTwoProcessesOfOneFile(propertiesWith(null, null), wiringClaiming("Claiming", "Unclaimed"));

      verify(adapter1DeploymentService).deployResources(eq("test-module"), eq(100));
      assertTrue(
          reported()
              .stream()
              .noneMatch(message -> message.contains("no @WorkflowService class")),
          "nothing to report where every deployed process is served");

    }

    @Test
    @DisplayName("A pipeline without the core's wiring interface asks nobody")
    public void aPipelineWithoutTheWiringInterfaceAsksNobody() {

      // tests which exercise only the pipeline run it without the core's wiring interface,
      // and then it has to stay silent
      final var properties = createPropertiesWithAdapter("adapter-test1");
      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");
      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of("process.bpmn", createDummyBpmnInputStream()));
      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("TestProcess", 42)));
      when(adapter1DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(100);

      new DeploymentService(properties, List.of(adapter1DeploymentService), List.of())
          .deployResources(List.of("test-module"), resourcesLoader);

      verify(adapter1DeploymentService).deployResources(eq("test-module"), eq(100));
      assertTrue(
          reported()
              .stream()
              .noneMatch(message -> message.contains("no @WorkflowService class")),
          "no wiring interface, nothing to ask");

    }

  }

  @Nested
  @DisplayName("Adapters as wiring services Tests")
  class AdaptersAsWiringServicesTests {

    @Test
    @DisplayName("Adapters passed as wiring services are not wired a second time")
    public void adaptersPassedAsWiringServicesAreFiltered() {

      final var properties = createPropertiesWithAdapter("adapter-test1");

      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");

      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of("process.bpmn",
              createDummyBpmnInputStream()));

      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("TestProcess", 42)));
      when(adapter1DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(100);

      // the ADAPTER is also passed as a wiring service, as bean containers which collect by
      // type would do, because AdapterDeploymentService extends ExtensionWiringService
      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService), List.of(adapter1DeploymentService));

      testee.deployResources(List.of("test-module"), resourcesLoader);
      testee.startWorkflowProcessing(List.of("test-module"));

      // the adapter is wired and started exactly ONCE, and not again as an extension
      verify(adapter1DeploymentService, Mockito.times(1)).wireBpmn(
          eq("test-module"), eq("process.bpmn"), eq("TestProcess"), eq(42), eq(100));
      verify(adapter1DeploymentService, Mockito.times(1)).startWorkflowProcessing(
          eq("test-module"), eq(100));

    }

  }


  @Nested
  @DisplayName("A module none of its adapters found BPMN files for")
  class ModuleWithoutBpmnFilesTests {

    private static final String RECOGNISED = "The application's own JAR or directory holds this workflow module, so "
        + "'classpath*:processes/<adapter>' was searched as well.";

    private static final String NOT_RECOGNISED = "The file 'META-INF/workflow-module' of this module was not found in "
        + "the application's own JAR or directory, so 'classpath*:processes/<adapter>' was not searched.";

    @Test
    @DisplayName("The message says that the module was seen as the application itself")
    public void theMessageSaysThatTheModuleIsTheApplication() {

      final var reported = whatIsReportedWithoutBpmnFiles(true);

      assertTrue(reported.contains(RECOGNISED), reported);
      assertTrue(reported.contains("Locations searched: 'classpath*:test-module/processes/adapter-test1', "
          + "'classpath*:processes/adapter-test1'"), reported);

    }

    @Test
    @DisplayName("The message says that the module was not seen as the application itself")
    public void theMessageSaysThatTheModuleIsNotTheApplication() {

      final var reported = whatIsReportedWithoutBpmnFiles(false);

      assertTrue(reported.contains(NOT_RECOGNISED), reported);
      assertFalse(reported.contains(RECOGNISED), reported);

    }

    private String whatIsReportedWithoutBpmnFiles(
        final boolean fromMainArtifact) {

      final var properties = new MigrationAdapterProperties();
      properties.setAdapters(Map.of("adapter-test1", AdapterConfigProperties.ofType("dummy")));
      properties.setPrioritizedAdapters(List.of("adapter-test1"));
      properties.validateProperties(
          new io.vanillabp.integration.adapter.migration.config.ClasspathFacts(
              List.of("dummy"), List
                  .of(new io.vanillabp.integration.adapter.migration.config.ClasspathFacts.WorkflowModuleInfo(
                      "test-module", fromMainArtifact))),
          null);
      remember(properties);
      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");

      new DeploymentService(properties, List.of(adapter1DeploymentService), List.of())
          .deployResources(List.of("test-module"), bpmnFilesOnly(location -> Map.of()));

      return reported()
          .stream()
          .filter(message -> message.startsWith("No BPMN resources were found for workflow module 'test-module'"))
          .findFirst()
          .orElseThrow(() -> new AssertionError("nothing reported about the missing BPMN files: "
              + reported()));

    }

  }

  /**
   * Creates properties with a configured adapter and workflow module.
   */
  private MigrationAdapterProperties createPropertiesWithAdapter(
      final String adapterId) {

    final var properties = MigrationAdapterProperties
        .builder()
        .adapters(Map.of(adapterId, AdapterConfigProperties.ofType("dummy")))
        .workflowModules(Map.of(
            "test-module",
            WorkflowModuleAdapterProperties
                .builder()
                .workflowModuleId("test-module")
                .prioritizedAdapters(List.of(adapterId))
                .adapters(Map.of(adapterId, AdapterProperties
                    .builder()
                    .resourcesLocation("classpath:test-module/processes")
                    .build()))
                .build()))
        .build();
    // link the references back (workflowModuleId and so on)
    properties.validateAndLink();
    return remember(properties);

  }

  /**
   * Properties of module 'test-module' with the given prioritized adapters of the module, and
   * ONE workflow with its own prioritized-adapters override, which may be empty. There are
   * adapter sections for all adapter ids of both lists.
   */
  private MigrationAdapterProperties createPropertiesWithWorkflowOverride(
      final List<String> moduleAdapterIds,
      final String bpmnProcessId,
      final List<String> workflowAdapterIds) {

    final var adapters = new LinkedHashMap<String, AdapterConfigProperties>();
    final var adapterProperties = new LinkedHashMap<String, AdapterProperties>();
    for (final var adapterId : Stream
        .concat(moduleAdapterIds.stream(), workflowAdapterIds.stream())
        .distinct()
        .toList()) {
      adapters.put(adapterId, AdapterConfigProperties.ofType("dummy"));
      adapterProperties.put(adapterId, AdapterProperties
          .builder()
          .resourcesLocation("classpath:test-module/processes/"
              + adapterId)
          .build());
    }

    final var properties = MigrationAdapterProperties
        .builder()
        .adapters(adapters)
        .workflowModules(Map.of(
            "test-module",
            WorkflowModuleAdapterProperties
                .builder()
                .workflowModuleId("test-module")
                .prioritizedAdapters(moduleAdapterIds)
                .adapters(adapterProperties)
                .workflows(Map.of(bpmnProcessId, WorkflowAdapterProperties
                    .builder()
                    .bpmnProcessId(bpmnProcessId)
                    .prioritizedAdapters(workflowAdapterIds)
                    .build()))
                .build()))
        .build();
    // link the references back (workflowModuleId and so on)
    properties.validateAndLink();
    return remember(properties);

  }

  /**
   * Creates properties with several configured adapters (in the given priority) and a
   * workflow module.
   */
  private MigrationAdapterProperties createPropertiesWithAdapters(
      final String... adapterIds) {

    final var adapters = new LinkedHashMap<String, AdapterConfigProperties>();
    final var adapterProperties = new LinkedHashMap<String, AdapterProperties>();
    for (final var adapterId : adapterIds) {
      adapters.put(adapterId, AdapterConfigProperties.ofType("dummy"));
      adapterProperties.put(adapterId, AdapterProperties
          .builder()
          .resourcesLocation("classpath:test-module/processes/"
              + adapterId)
          .build());
    }

    final var properties = MigrationAdapterProperties
        .builder()
        .adapters(adapters)
        .workflowModules(Map.of(
            "test-module",
            WorkflowModuleAdapterProperties
                .builder()
                .workflowModuleId("test-module")
                .prioritizedAdapters(List.of(adapterIds))
                .adapters(adapterProperties)
                .build()))
        .build();
    // link the references back (workflowModuleId and so on)
    properties.validateAndLink();
    return remember(properties);

  }

  /**
   * An input stream which tracks whether it was closed. It is used to pin down the contract
   * of the deployment pipeline about who owns the streams.
   */
  private static class CountingCloseInputStream extends ByteArrayInputStream {

    private boolean closed = false;

    /**
     * Creates a dummy input stream for BPMN tests.
     */
    private CountingCloseInputStream() {
      super("<bpmn>dummy</bpmn>".getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public void close() throws java.io.IOException {
      closed = true;
      super.close();
    }

  }

  @Nested
  @DisplayName("Pipeline hygiene tests")
  class PipelineHygieneTests {

    @Test
    @DisplayName("All BPMN streams are closed even if parsing the first of several files fails")
    public void allStreamsAreClosedOnParseFailure() {

      final var properties = createPropertiesWithAdapter("adapter-test1");
      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");

      final var stream1 = new CountingCloseInputStream();
      final var stream2 = new CountingCloseInputStream();
      final var files = new java.util.LinkedHashMap<String, InputStream>();
      files.put("first.bpmn", stream1);
      files.put("second.bpmn", stream2);
      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(location -> files);

      // parsing the FIRST file fails, so the second file is never processed
      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenThrow(new io.vanillabp.integration.adapter.spi.BpmnParseException("parse failure of first.bpmn"));

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService), List.of());

      assertThrows(
          io.vanillabp.integration.adapter.spi.BpmnParseException.class,
          () -> testee.deployResources(List.of("test-module"), resourcesLoader));

      // no streams stay open, also not the one which was never processed
      assertTrue(stream1.closed, "stream of the failing file has to be closed");
      assertTrue(stream2.closed, "stream of the never-processed file has to be closed");

    }

    @Test
    @DisplayName("Zero executable processes skip the adapter with a warning instead of a null context")
    public void zeroExecutableProcessesSkipAdapter() {

      final var properties = createPropertiesWithAdapter("adapter-test1");
      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");

      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of("collab.bpmn",
              createDummyBpmnInputStream()));

      // the file has no executable processes
      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of());

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService), List.of());

      testee.deployResources(List.of("test-module"), resourcesLoader);
      testee.startWorkflowProcessing(List.of("test-module"));
      testee.stopWorkflowProcessing(List.of("test-module"));

      // the adapter is never called with a null processing context
      verify(adapter1DeploymentService, never()).deployResources(anyString(), any());
      verify(adapter1DeploymentService, never()).startWorkflowProcessing(anyString(), any());
      verify(adapter1DeploymentService, never()).stopWorkflowProcessing(anyString(), any());

      // the warning names the location and the property key to change
      assertTrue(reported()
          .stream()
          .anyMatch(msg -> msg.contains("No executable BPMN processes found") && msg.contains("test-module") && msg
              .contains("resources-location")));

    }

    @Test
    @DisplayName("A null context returned by prepareBpmn fails with a guiding message")
    public void nullContextFromPrepareBpmnFails() {

      final var properties = createPropertiesWithAdapter("adapter-test1");
      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");

      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of("process.bpmn",
              createDummyBpmnInputStream()));

      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("TestProcess", 42)));
      when(adapter1DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(null);

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService), List.of());

      final var exception = assertThrows(
          IllegalStateException.class,
          () -> testee.deployResources(List.of("test-module"), resourcesLoader));
      assertTrue(exception.getMessage().contains("prepareBpmn"));
      assertTrue(exception.getMessage().contains("adapter-test1"));

    }

    @Test
    @DisplayName("Extension matching uses declared types: subtype extension is neither wired nor started")
    public void subtypeExtensionIsNeitherWiredNorStarted() {

      final var properties = createPropertiesWithAdapter("adapter-test1");

      // an adapter which declares Number as model type, but delivers an Integer instance at
      // runtime
      @SuppressWarnings("unchecked")
      final AdapterDeploymentService<Number, Number> numberAdapter = org.mockito.Mockito
          .mock(AdapterDeploymentService.class);
      lenient().when(numberAdapter.getAdapterId()).thenReturn("adapter-test1");
      lenient().when(numberAdapter.getModelType()).thenReturn(Number.class);
      lenient().when(numberAdapter.getProcessContextType()).thenReturn(Number.class);
      lenient().when(numberAdapter.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("TestProcess", 42)));
      lenient().when(numberAdapter.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(100);

      // an extension which declares the SUBTYPE Integer. With the former isInstance matching it
      // was wired (the real model IS an Integer), but never started. Matching the declared
      // types makes it consistently neither
      lenient().when(adapter1WiringService.getOrder()).thenReturn(1);
      lenient().when(adapter1WiringService.getModelType()).thenReturn(Integer.class);
      lenient().when(adapter1WiringService.getProcessContextType()).thenReturn(Integer.class);

      final BiFunction<String, String, Map<String, InputStream>> resourcesLoader = bpmnFilesOnly(
          location -> Map.of("process.bpmn",
              createDummyBpmnInputStream()));

      final var testee = new DeploymentService(
          properties, List.of(numberAdapter), List.of(adapter1WiringService));

      testee.deployResources(List.of("test-module"), resourcesLoader);
      testee.startWorkflowProcessing(List.of("test-module"));

      verify(adapter1WiringService, never()).wireBpmn(anyString(), anyString(), anyString(), any(), any());
      verify(adapter1WiringService, never()).startWorkflowProcessing(anyString(), any());

    }

  }


  /**
   * The rule: several ids of ONE adapter type only make sense if they address DIFFERENT
   * systems. Whether two configurations differ is BPMS knowledge, so the adapter decides. The
   * SPI documents WHEN the adapter is asked: once per type, on the first deployment service
   * of that type, with the ids in priority order, and before anything reaches a BPMS. This
   * test holds that. Ids of DIFFERENT types are compared by the core itself, by the key of the
   * system each id works on (see decision 129 in the repository's DECISIONS.md).
   */
  @Nested
  @DisplayName("Several ids of one adapter type Tests")
  class DistinctAdapterInstancesTests {

    @Test
    @DisplayName("A single id of a type is not asked whether its instances differ")
    public void aSingleIdIsNotAsked() {

      final var properties = propertiesWithGlobalPriorities(List.of("adapter-test1"));
      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");
      when(adapter1DeploymentService.getAdapterType()).thenReturn("dummy");
      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of());

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService), List.of());

      testee.deployResources(List.of("test-module"), oneBpmnFile());

      verify(adapter1DeploymentService, never()).validateDistinctAdapterInstances(any());

    }

    @Test
    @DisplayName("Two ids of ONE type are asked once, on the first service, in priority order")
    public void twoIdsOfOneTypeAreAskedOnce() {

      // the order of the services and the order of the priorities differ on purpose
      final var properties = propertiesWithGlobalPriorities(List.of("adapter-test2", "adapter-test1"));
      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");
      when(adapter2DeploymentService.getAdapterId()).thenReturn("adapter-test2");
      when(adapter1DeploymentService.getAdapterType()).thenReturn("dummy");
      when(adapter2DeploymentService.getAdapterType()).thenReturn("dummy");
      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of());
      when(adapter2DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of());

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService, adapter2DeploymentService), List.of());

      testee.deployResources(List.of("test-module"), oneBpmnFile());

      verify(adapter1DeploymentService)
          .validateDistinctAdapterInstances(List.of("adapter-test2", "adapter-test1"));
      verify(adapter2DeploymentService, never()).validateDistinctAdapterInstances(any());

    }

    @Test
    @DisplayName("Two ids of DIFFERENT types are two single instances - neither is asked")
    public void twoTypesAreNotAsked() {

      final var properties = propertiesWithGlobalPriorities(List.of("adapter-test1", "adapter-test2"));
      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");
      when(adapter2DeploymentService.getAdapterId()).thenReturn("adapter-test2");
      when(adapter1DeploymentService.getAdapterType()).thenReturn("dummy");
      when(adapter2DeploymentService.getAdapterType()).thenReturn("another-dummy");
      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of());
      when(adapter2DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of());

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService, adapter2DeploymentService), List.of());

      testee.deployResources(List.of("test-module"), oneBpmnFile());

      verify(adapter1DeploymentService, never()).validateDistinctAdapterInstances(any());
      verify(adapter2DeploymentService, never()).validateDistinctAdapterInstances(any());

    }

    @Test
    @DisplayName("Ids which cannot be told apart end the boot before any BPMN was read")
    public void aFailingValidationEndsTheBootBeforeDeploying() {

      final var properties = propertiesWithGlobalPriorities(List.of("adapter-test1", "adapter-test2"));
      lenient().when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");
      lenient().when(adapter2DeploymentService.getAdapterId()).thenReturn("adapter-test2");
      when(adapter1DeploymentService.getAdapterType()).thenReturn("dummy");
      when(adapter2DeploymentService.getAdapterType()).thenReturn("dummy");
      doThrow(new IllegalStateException("Both adapter ids address the same engine!"))
          .when(adapter1DeploymentService)
          .validateDistinctAdapterInstances(any());

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService, adapter2DeploymentService), List.of());

      final var exception = assertThrows(
          IllegalStateException.class,
          () -> testee.deployResources(List.of("test-module"), oneBpmnFile()));
      assertTrue(exception.getMessage().contains("address the same engine"));

      verify(adapter1DeploymentService, never())
          .readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean());
      verify(adapter2DeploymentService, never())
          .readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean());

    }

    @Test
    @DisplayName("Two ids of DIFFERENT types on the same system end the boot before any BPMN was read")
    public void twoTypesOnTheSameSystemEndTheBoot() {

      final var properties = propertiesWithGlobalPriorities(List.of("adapter-test2", "adapter-test1"));
      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");
      when(adapter2DeploymentService.getAdapterId()).thenReturn("adapter-test2");
      when(adapter1DeploymentService.getAdapterType()).thenReturn("camunda7");
      when(adapter2DeploymentService.getAdapterType()).thenReturn("cibseven");
      // both types build the key of their family the same way, and so give the same advice
      final var sameTables = new AddressedSystem(
          "tables|default|none", "datasource <default>, table prefix <none>", "an own 'vanillabp.adapters.<id>.table-prefix'");
      when(adapter1DeploymentService.getAddressedSystem()).thenReturn(Optional.of(sameTables));
      when(adapter2DeploymentService.getAddressedSystem()).thenReturn(Optional.of(sameTables));

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService, adapter2DeploymentService), List.of());

      final var exception = assertThrows(
          IllegalStateException.class,
          () -> testee.deployResources(List.of("test-module"), oneBpmnFile()));
      final var message = exception.getMessage();
      // in priority order, with their types
      assertTrue(
          message.contains("The adapters 'adapter-test2' (type 'cibseven'), 'adapter-test1' (type 'camunda7') "
              + "work on the SAME system: datasource <default>, table prefix <none>."),
          message);
      assertTrue(
          message.contains("  - for type 'cibseven', 'camunda7': an own 'vanillabp.adapters.<id>.table-prefix'"),
          message);
      assertTrue(message.contains("or remove all but one of these adapters"), message);

      verify(adapter1DeploymentService, never())
          .readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean());
      verify(adapter2DeploymentService, never())
          .readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean());

    }

    @Test
    @DisplayName("Each type's own advice is listed when two types on one system give different advice")
    public void eachAdviceIsListedWithItsType() {

      final var properties = propertiesWithGlobalPriorities(List.of("adapter-test1", "adapter-test2"));
      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");
      when(adapter2DeploymentService.getAdapterId()).thenReturn("adapter-test2");
      when(adapter1DeploymentService.getAdapterType()).thenReturn("camunda7");
      when(adapter2DeploymentService.getAdapterType()).thenReturn("operaton");
      when(adapter1DeploymentService.getAddressedSystem())
          .thenReturn(Optional.of(new AddressedSystem("tables|default|none", "the default tables", "advice A")));
      when(adapter2DeploymentService.getAddressedSystem())
          .thenReturn(Optional.of(new AddressedSystem("tables|default|none", "the default tables", "advice B")));

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService, adapter2DeploymentService), List.of());

      final var message = assertThrows(
          IllegalStateException.class,
          () -> testee.deployResources(List.of("test-module"), oneBpmnFile()))
          .getMessage();
      assertTrue(message.contains("  - for type 'camunda7': advice A"), message);
      assertTrue(message.contains("  - for type 'operaton': advice B"), message);

    }

    @Test
    @DisplayName("Two ids of DIFFERENT types on different systems pass, which is the migration case")
    public void twoTypesOnDifferentSystemsPass() {

      final var properties = propertiesWithGlobalPriorities(List.of("adapter-test1", "adapter-test2"));
      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");
      when(adapter2DeploymentService.getAdapterId()).thenReturn("adapter-test2");
      when(adapter1DeploymentService.getAdapterType()).thenReturn("camunda7");
      when(adapter2DeploymentService.getAdapterType()).thenReturn("cibseven");
      when(adapter1DeploymentService.getAddressedSystem())
          .thenReturn(Optional.of(new AddressedSystem("tables|default|none", "the default tables", "advice")));
      when(adapter2DeploymentService.getAddressedSystem())
          .thenReturn(Optional.of(new AddressedSystem("tables|default|CIB_", "the tables 'CIB_'", "advice")));
      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of());
      when(adapter2DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of());

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService, adapter2DeploymentService), List.of());

      testee.deployResources(List.of("test-module"), oneBpmnFile());

      verify(adapter1DeploymentService)
          .readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean());
      verify(adapter2DeploymentService)
          .readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean());

    }

    private BiFunction<String, String, Map<String, InputStream>> oneBpmnFile() {

      return bpmnFilesOnly(location -> Map.of("process.bpmn", createDummyBpmnInputStream()));

    }

    /**
     * Properties whose GLOBAL prioritized adapters are the given ids, in that order. The
     * adapter is told this order, however the deployment services happen to be sorted.
     */
    private MigrationAdapterProperties propertiesWithGlobalPriorities(
        final List<String> prioritizedAdapters) {

      final var adapters = new LinkedHashMap<String, AdapterConfigProperties>();
      final var adapterProperties = new LinkedHashMap<String, AdapterProperties>();
      for (final var adapterId : prioritizedAdapters) {
        adapters.put(adapterId, AdapterConfigProperties.ofType("dummy"));
        adapterProperties
            .put(adapterId, AdapterProperties
                .builder()
                .resourcesLocation("classpath:test-module/processes/"
                    + adapterId)
                .build());
      }

      final var properties = remember(MigrationAdapterProperties
          .builder()
          .prioritizedAdapters(prioritizedAdapters)
          .adapters(adapters)
          .workflowModules(Map.of(
              "test-module",
              WorkflowModuleAdapterProperties
                  .builder()
                  .workflowModuleId("test-module")
                  .prioritizedAdapters(prioritizedAdapters)
                  .adapters(adapterProperties)
                  .build()))
          .build());
      properties.validateAndLink();
      return properties;

    }

  }

  @Nested
  @DisplayName("The BPMN processes an application declares without deploying them")
  class ProcessesNobodyDeployedTests {

    /**
     * A renamed BPMN process leaves its old id in the BPMS, and only the core knows that the
     * application still declares it. So the core asks each adapter of the module, once the
     * module is deployed. And it does that before the reverse wiring check, which needs the
     * answer to tell a method kept for the old id from one wired to nothing.
     */
    @Test
    @DisplayName("Every adapter of the workflow module is asked, before the module is judged")
    public void everyAdapterIsAskedBeforeTheChecks() {

      final var properties = createPropertiesWithAdapters("adapter-test1", "adapter-test2");
      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");
      when(adapter2DeploymentService.getAdapterId()).thenReturn("adapter-test2");
      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of());
      when(adapter2DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of());
      final var wiring = org.mockito.Mockito
          .mock(io.vanillabp.integration.adapter.spi.workflowtask.WorkflowTaskWiring.class);

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService, adapter2DeploymentService), List.of(), wiring);
      testee
          .deployResources(
              List.of("test-module"),
              bpmnFilesOnly(location -> Map.of("process.bpmn", createDummyBpmnInputStream())));

      final var order = org.mockito.Mockito.inOrder(wiring);
      order
          .verify(wiring)
          .registerVersionsOfProcessesNobodyDeployed(
              org.mockito.ArgumentMatchers.eq("test-module"),
              org.mockito.ArgumentMatchers.eq("adapter-test1"),
              org.mockito.ArgumentMatchers.any());
      order
          .verify(wiring)
          .registerVersionsOfProcessesNobodyDeployed(
              org.mockito.ArgumentMatchers.eq("test-module"),
              org.mockito.ArgumentMatchers.eq("adapter-test2"),
              org.mockito.ArgumentMatchers.any());
      order.verify(wiring).validateNoUnwiredWorkflowTaskMethods("test-module");
      order.verify(wiring).resolveProcessVersions("test-module");
      // and last the report which judges nothing
      order.verify(wiring).reportExtensionHandlerWiring("test-module");

    }

    @Test
    @DisplayName("What the core is handed asks the adapter of that very id")
    public void theAnswerComesFromTheAdapterItself() {

      final var properties = createPropertiesWithAdapters("adapter-test1");
      when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");
      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of());
      final var wiring = org.mockito.Mockito
          .mock(io.vanillabp.integration.adapter.spi.workflowtask.WorkflowTaskWiring.class);

      final var testee = new DeploymentService(
          properties, List.of(adapter1DeploymentService), List.of(), wiring);
      testee
          .deployResources(
              List.of("test-module"),
              bpmnFilesOnly(location -> Map.of("process.bpmn", createDummyBpmnInputStream())));

      @SuppressWarnings("unchecked")
      final var catalogOfProcess = org.mockito.ArgumentCaptor
          .forClass(java.util.function.BiFunction.class);
      verify(wiring)
          .registerVersionsOfProcessesNobodyDeployed(
              org.mockito.ArgumentMatchers.eq("test-module"),
              org.mockito.ArgumentMatchers.eq("adapter-test1"),
              catalogOfProcess.capture());
      catalogOfProcess.getValue().apply("test-module", "RenamedProcess");

      verify(adapter1DeploymentService).processVersionCatalogOf("test-module", "RenamedProcess");

    }

  }

  /**
   * A loader which hands out the given BPMN files and nothing else. The pipeline asks
   * separately for the DMN files of a location, and most of these tests bring none.
   *
   * @param bpmnFiles What to answer where the BPMN extension is asked for
   * @return The loader
   */
  private static BiFunction<String, String, Map<String, InputStream>> bpmnFilesOnly(
      final Function<String, Map<String, InputStream>> bpmnFiles) {

    return (
        location,
        extension) -> DeploymentService.BPMN_EXTENSION.equals(extension)
            ? bpmnFiles.apply(location)
            : Map.of();

  }

  private InputStream createDummyBpmnInputStream() {

    return new ByteArrayInputStream("<bpmn>dummy</bpmn>".getBytes(StandardCharsets.UTF_8));

  }

  @Nested
  @DisplayName("An extension hears that an adapter found a workflow suspended")
  class SuspendedWorkflowTests {

    @Mock
    private ExtensionWiringService<Integer, Integer> throwingExtension;

    private SuspendedWorkflowFound found(
        final String adapterId,
        final String workflowModuleId) {

      return new SuspendedWorkflowFound(
          adapterId, workflowModuleId, "TestProcess", "aggregate-1", "4711", "task-1", Instant.parse(
              "2026-11-04T10:00:00Z"), SuspendedWorkflowFound.Phase.CALL);

    }

    private DeploymentService deployedWith(
        final List<ExtensionWiringService<?, ?>> extensions) {

      final var properties = createPropertiesWithAdapter("adapter-test1");
      lenient().when(adapter1DeploymentService.getAdapterId()).thenReturn("adapter-test1");
      when(adapter1DeploymentService.readBpmn(anyString(), anyString(), any(InputStream.class), anyBoolean()))
          .thenReturn(List.of(Map.entry("TestProcess", 42)));
      when(adapter1DeploymentService.prepareBpmn(anyString(), any(), anyString(), anyString(), any()))
          .thenReturn(100);

      final var testee = new DeploymentService(properties, List.of(adapter1DeploymentService), extensions);
      testee.deployResources(
          List.of("test-module"), bpmnFilesOnly(location -> Map.of("process.bpmn", createDummyBpmnInputStream())));
      return testee;

    }

    @Test
    @DisplayName("Only the matching extension hears it, with the processing context of the adapter")
    public void onlyTheMatchingExtensionHearsIt() {

      lenient().when(extension1WiringService.getModelType()).thenReturn(Integer.class);
      lenient().when(extension1WiringService.getProcessContextType()).thenReturn(Integer.class);
      lenient().when(adapter2WiringService.getModelType()).thenReturn(Long.class);
      lenient().when(adapter2WiringService.getProcessContextType()).thenReturn(Long.class);

      final var testee = deployedWith(List.of(extension1WiringService, adapter2WiringService));
      final var found = found("adapter-test1", "test-module");

      testee.tellExtensionsAbout(found);

      verify(extension1WiringService).workflowFoundSuspended(found, 100);
      verify(adapter2WiringService, never()).workflowFoundSuspended(any(), any());

    }

    @Test
    @DisplayName("An extension which throws neither stops the next one nor reaches the adapter")
    public void anExtensionWhichThrowsIsIsolated() {

      when(throwingExtension.getOrder()).thenReturn(-1);
      lenient().when(throwingExtension.getModelType()).thenReturn(Integer.class);
      lenient().when(throwingExtension.getProcessContextType()).thenReturn(Integer.class);
      when(throwingExtension.getExtensionName()).thenReturn("throwing");
      doThrow(new IllegalStateException("the extension broke"))
          .when(throwingExtension)
          .workflowFoundSuspended(any(), any());
      when(extension1WiringService.getOrder()).thenReturn(1);
      lenient().when(extension1WiringService.getModelType()).thenReturn(Integer.class);
      lenient().when(extension1WiringService.getProcessContextType()).thenReturn(Integer.class);

      final var testee = deployedWith(List.of(extension1WiringService, throwingExtension));
      final var found = found("adapter-test1", "test-module");

      assertDoesNotThrow(() -> testee.tellExtensionsAbout(found));

      verify(throwingExtension).workflowFoundSuspended(found, 100);
      verify(extension1WiringService).workflowFoundSuspended(found, 100);

    }

    @Test
    @DisplayName("A report about another adapter or a module this start did not deploy reaches nobody")
    public void aReportAboutSomethingElseReachesNobody() {

      lenient().when(extension1WiringService.getModelType()).thenReturn(Integer.class);
      lenient().when(extension1WiringService.getProcessContextType()).thenReturn(Integer.class);

      final var testee = deployedWith(List.of(extension1WiringService));

      testee.tellExtensionsAbout(found("adapter-test2", "test-module"));
      testee.tellExtensionsAbout(found("adapter-test1", "other-module"));

      verify(extension1WiringService, never()).workflowFoundSuspended(any(), any());

    }

    @Test
    @DisplayName("The core's reporter drops a report before it is connected, and lets nothing out afterwards")
    public void theReporterLetsNothingOut() {

      final var reporting = new SuspendedWorkflowReporting();
      final var found = found("adapter-test1", "test-module");

      // before the start connected it, nothing runs a workflow, but a report must not fail
      assertDoesNotThrow(() -> reporting.found(found));

      final var deploymentService = org.mockito.Mockito.mock(DeploymentService.class);
      reporting.connect(deploymentService);
      reporting.found(found);
      verify(deploymentService).tellExtensionsAbout(found);

      doThrow(new IllegalStateException("a defect of the core"))
          .when(deploymentService)
          .tellExtensionsAbout(any());
      assertDoesNotThrow(() -> reporting.found(found));

    }

  }

}
