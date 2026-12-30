package io.vanillabp.migration.test.workflowtask;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mockito;

import io.vanillabp.integration.adapter.migration.config.AdapterConfigProperties;
import io.vanillabp.integration.adapter.migration.config.MigrationAdapterProperties;
import io.vanillabp.integration.adapter.migration.processservice.MigrationProcessService;
import io.vanillabp.integration.adapter.migration.startup.StartupFindings;
import io.vanillabp.integration.adapter.migration.workflowtask.WorkflowTaskRegistry;
import io.vanillabp.integration.adapter.spi.version.DeployedProcessVersion;
import io.vanillabp.integration.adapter.spi.version.ProcessVersionCatalog;
import io.vanillabp.integration.adapter.spi.workflowtask.BpmnTaskSpec;
import io.vanillabp.integration.spi.TransactionRunner;
import io.vanillabp.integration.spi.startup.StartupTopic;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.spi.service.BpmnProcess;
import io.vanillabp.spi.service.MultiInstanceElement;
import io.vanillabp.spi.service.WorkflowService;
import io.vanillabp.spi.service.WorkflowTask;

/**
 * A method which names a multi-instance element that none of its tasks runs in is warned
 * about, and a method which is right is not. See decision 153 in the repository's
 * DECISIONS.md.
 */
@ExtendWith(SuppressOutputExtension.class)
public class AHandlerNamesAnElementItNeverRunsInTest {

  private static final String MODULE = "test-module";

  private static final String ADAPTER = "c7";

  public static class Aggregate {
  }

  /** One process, one task, one item. */
  @WorkflowService(workflowAggregateClass = Aggregate.class, bpmnProcess = @BpmnProcess(bpmnProcessId = "Top"))
  public static class OneProcess {

    @WorkflowTask(taskDefinition = "pack")
    public void pack(
        @MultiInstanceElement("Orders") final Object order) {

    }

  }

  /** The same with a called process. */
  @WorkflowService(
      workflowAggregateClass = Aggregate.class,
      bpmnProcess = @BpmnProcess(bpmnProcessId = "Top"),
      secondaryBpmnProcesses = @BpmnProcess(bpmnProcessId = "Called"))
  public static class WithACalledProcess {

    @WorkflowTask(taskDefinition = "pack")
    public void pack(
        @MultiInstanceElement("Orders") final Object order) {

    }

  }

  /** A second process at the top, on the same aggregate. */
  @WorkflowService(workflowAggregateClass = Aggregate.class, bpmnProcess = @BpmnProcess(bpmnProcessId = "Other"))
  public static class AnotherProcess {
  }

  /** Serves version 1 only. */
  @WorkflowService(workflowAggregateClass = Aggregate.class, bpmnProcess = @BpmnProcess(bpmnProcessId = "Top"))
  public static class TwoGenerations {

    @WorkflowTask(taskDefinition = "pack", version = "1")
    public void packOld(
        @MultiInstanceElement("Orders") final Object order) {

    }

    @WorkflowTask(taskDefinition = "pack", version = ">1")
    public void packNew(
        @MultiInstanceElement("Items") final Object item) {

    }

  }

  private final MigrationAdapterProperties properties = new MigrationAdapterProperties();

  /** What the held versions of <code>Top</code> look like, <code>null</code> where unreadable. */
  private final Map<String, Collection<BpmnTaskSpec>> held = new LinkedHashMap<>();

  private final Map<String, List<BpmnTaskSpec>> deployed = new LinkedHashMap<>();

  private static BpmnTaskSpec task(
      final String definition,
      final String... chain) {

    return new BpmnTaskSpec("Activity_"
        + definition, definition).withMultiInstanceElements(List.of(chain));

  }

  @Test
  @DisplayName("A method which names an element its task never runs in is warned about")
  public void anElementItNeverRunsIn() {

    deployed.put("Top", List.of(task("pack", "Items")));

    final var findings = findingsOf(OneProcess.class);

    assertEquals(1, findings.size(), findings.toString());
    final var finding = findings.getFirst();
    assertEquals(StartupFindings.Severity.WARNING, finding.severity());
    assertEquals(StartupTopic.CODE, finding.topic());
    assertTrue(finding.scope().contains("pack"), finding.scope());
    assertTrue(
        finding.message().contains("reads the item of multi-instance element 'Orders', but none of its tasks runs"),
        finding.message());
    assertTrue(
        finding.message().contains("process 'Top', version '3', adapter 'c7': in 'Items'"),
        finding.message());

  }

  @Test
  @DisplayName("The warning says what the delivery of such a task does: it fails before the method runs")
  public void theDeliveryOfSuchATaskFails() {

    deployed.put("Top", List.of(task("pack", "Items")));

    final var message = findingsOf(OneProcess.class).getFirst().message();

    assertTrue(message.contains("the delivery of such a task fails before the method runs"), message);
    assertTrue(!message.contains("null"), message);

    // and that is what it does. The adapter tells the round of 'Items', and the method asks for
    // the item of 'Orders'
    final var refusal = org.junit.jupiter.api.Assertions
        .assertThrows(IllegalStateException.class,
            () -> deliverTheTaskOf("Top", OneProcess.class, OneProcess::new, "Items"));
    assertTrue(refusal.getMessage().contains("No multi-instance context named 'Orders'"), refusal.getMessage());

  }

  /** Hands the task to the method the way the core does it, with the round of one element only. */
  private static void deliverTheTaskOf(
      final String process,
      final Class<?> serviceClass,
      final Supplier<Object> service,
      final String elementOfTheRound) {

    final var registry = new WorkflowTaskRegistry(new NoTransaction());
    final var processService = Mockito.mock(MigrationProcessService.class);
    Mockito
        .when(processService.executeWorkflowTask(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
        .thenAnswer(call -> {
          call.<io.vanillabp.integration.adapter.migration.workflowtask.WorkflowTaskHandler>getArgument(0)
              .invoke(new Aggregate(), call.getArgument(1));
          return io.vanillabp.integration.adapter.spi.workflowtask.WorkflowTaskOutcome.completed();
        });
    registry.registerWorkflowService(MODULE, process, serviceClass, service, type -> null, processService);
    registry
        .invokeWorkflowTask(
            MODULE,
            process,
            new io.vanillabp.integration.adapter.spi.workflowtask.TaskInvocationContext() {

              @Override
              public String getTaskDefinition() {
                return "pack";
              }

              @Override
              public String getWorkflowAggregateId() {
                return "4711";
              }

              @Override
              public Map<String, io.vanillabp.integration.adapter.spi.workflowtask.MultiInstanceValue> getMultiInstances() {
                return Map
                    .of(elementOfTheRound,
                        new io.vanillabp.integration.adapter.spi.workflowtask.MultiInstanceValue("item", 0, 1));
              }

            });

  }

  @Test
  @DisplayName("A task in no multi-instance element at all is described as such")
  public void aTaskInNoElement() {

    deployed.put("Top", List.of(task("pack")));

    assertTrue(findingsOf(OneProcess.class).getFirst().message().contains("in no multi-instance element"));

  }

  @Test
  @DisplayName("A method whose task runs in the element is right, also if it is an outer one")
  public void anElementItRunsIn() {

    deployed.put("Top", List.of(task("pack", "Orders", "Items")));

    assertEquals(List.of(), findingsOf(OneProcess.class));

  }

  @Test
  @DisplayName("One of two tasks of a method in the element is enough")
  public void oneOfTwoTasks() {

    deployed.put("Top", List.of(task("pack"), new BpmnTaskSpec("Second", "pack")
        .withMultiInstanceElements(List.of("Orders"))));

    assertEquals(List.of(), findingsOf(OneProcess.class));

  }

  @Test
  @DisplayName("An adapter which does not report the chain keeps the check silent")
  public void noChain() {

    deployed.put("Top", List.of(new BpmnTaskSpec("Activity_pack", "pack")));

    assertEquals(List.of(), findingsOf(OneProcess.class));

  }

  @Test
  @DisplayName("An element which a held version has makes the method right")
  public void anElementOfAHeldVersion() {

    deployed.put("Top", List.of(task("pack", "Items")));
    held.put("1", List.of(task("pack", "Orders")));

    assertEquals(List.of(), findingsOf(OneProcess.class));

  }

  @Test
  @DisplayName("A held version is judged like the deployed one, and named")
  public void aHeldVersionIsNamed() {

    deployed.put("Top", List.of(task("pack", "Items")));
    held.put("1", List.of(task("pack", "Parcels")));

    final var findings = findingsOf(TwoGenerations.class);

    assertEquals(1, findings.size(), findings.toString());
    final var message = findings.getFirst().message();
    assertTrue(message.contains("process 'Top', version '1', adapter 'c7': in 'Parcels'"), message);
    assertTrue(!message.contains("version '3'"), message);

  }

  @Test
  @DisplayName("A held version nobody can read keeps the check silent")
  public void aHeldVersionNobodyCanRead() {

    deployed.put("Top", List.of(task("pack", "Items")));
    held.put("1", null);

    assertEquals(List.of(), findingsOf(OneProcess.class));

  }

  @Test
  @DisplayName("An element of the calling process is not reported, although the caller has it around another task")
  public void anElementOfTheCallingProcess() {

    deployed.put("Top", List.of(task("other", "Orders")));
    deployed.put("Called", List.of(task("pack")));

    assertEquals(List.of(), findingsOf(WithACalledProcess.class));

  }

  @Test
  @DisplayName("An id the called process has itself may be the caller's as well, so nothing is reported and the caller's round arrives")
  public void anElementIdOfBothProcesses() {

    // the caller calls the process once per order, and its call activity is the element 'Orders'.
    // No task runs in it, so no task of the caller shows it. The called process has an element of
    // the same id around another task
    deployed.put("Top", List.of());
    deployed.put("Called", List.of(task("pack"), task("other", "Orders")));

    assertEquals(List.of(), findingsOf(WithACalledProcess.class));

    // outside of its own 'Orders', the task is told the round of its caller. So the method gets
    // an item, and a warning would have been wrong
    final var items = new LinkedList<Object>();
    deliverTheTaskOf(
        "Called",
        WithACalledProcess.class,
        () -> new WithACalledProcess() {

          @Override
          public void pack(
              final Object order) {

            items.add(order);

          }

        },
        "Orders");
    assertEquals(List.of("item"), items);

  }

  @Test
  @DisplayName("A second process at the top on the same aggregate may be the caller, so nothing is reported")
  public void aSecondProcessAtTheTop() {

    deployed.put("Top", List.of(task("pack")));
    deployed.put("Other", List.of(task("other", "Orders")));

    assertEquals(List.of(), findingsOf(OneProcess.class, AnotherProcess.class));

  }

  private List<StartupFindings.Finding> findingsOf(
      final Class<?>... serviceClasses) {

    properties.setAdapters(Map.of(ADAPTER, AdapterConfigProperties.ofType("camunda7")));
    final var registry = new WorkflowTaskRegistry(new NoTransaction(), null, List.of(), properties);
    for (final var serviceClass : serviceClasses) {
      final var declared = serviceClass.getAnnotation(WorkflowService.class);
      register(registry, serviceClass, declared.bpmnProcess().bpmnProcessId());
      for (final var secondary : declared.secondaryBpmnProcesses()) {
        register(registry, serviceClass, secondary.bpmnProcessId());
      }
    }
    deployed
        .forEach((
            process,
            tasks) -> {
          registry.registerProcessVersions(ADAPTER, MODULE, process, new Held());
          // a task without a method of its own is somebody else's here, so only the wiring
          // of the method matters
          try {
            registry.validateTaskWiring(ADAPTER, MODULE, process, tasks);
          } catch (IllegalStateException theOtherTaskHasNoMethod) {
            // the registry keeps the tasks before it complains
          }
          registry.registerDeployedVersion(ADAPTER, MODULE, process, "3");
        });
    registry.resolveProcessVersions(MODULE);
    return properties
        .startupFindings()
        .findings()
        .stream()
        .filter(finding -> finding.message().contains("reads the item of multi-instance element"))
        .toList();

  }

  @SuppressWarnings({
      "unchecked", "rawtypes"
  })
  private static void register(
      final WorkflowTaskRegistry registry,
      final Class<?> serviceClass,
      final String process) {

    final var processService = Mockito.mock(MigrationProcessService.class);
    Mockito.when(processService.getWorkflowAggregateClass()).thenReturn((Class) Aggregate.class);
    registry.registerWorkflowService(MODULE, process, serviceClass, () -> null, type -> null, processService);

  }

  /** The versions the BPMS holds: those of the test and the deployed version 3. */
  private class Held implements ProcessVersionCatalog {

    @Override
    public List<DeployedProcessVersion> deployedVersionsOf(
        final String workflowModuleId,
        final String bpmnProcessId) {

      final var versions = new java.util.ArrayList<DeployedProcessVersion>();
      if ("Top".equals(bpmnProcessId)) {
        held
            .keySet()
            .forEach(version -> versions.add(DeployedProcessVersion.of(version)));
      }
      versions.add(DeployedProcessVersion.of("3"));
      return versions;

    }

    @Override
    public DeployedProcessVersion resolveVersion(
        final String workflowModuleId,
        final String bpmnProcessId,
        final String versionOrVersionTag) {

      return null;

    }

    @Override
    public Collection<BpmnTaskSpec> tasksOfVersion(
        final String workflowModuleId,
        final String bpmnProcessId,
        final String version) {

      return held.get(version);

    }

  }

  private static class NoTransaction implements TransactionRunner {

    @Override
    public <T> T requireNew(
        final Supplier<T> work) {

      return work.get();

    }

    @Override
    public <T> T inCurrent(
        final Supplier<T> work) {

      return work.get();

    }

    @Override
    public boolean isRollbackOnly() {

      return false;

    }

  }

}
