package io.vanillabp.migration.test.processservice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrowsExactly;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.vanillabp.integration.adapter.migration.config.AdapterConfigProperties;
import io.vanillabp.integration.adapter.migration.config.MigrationAdapterProperties;
import io.vanillabp.integration.adapter.migration.processservice.MigrationProcessService;
import io.vanillabp.integration.adapter.spi.MigratableProcessService;
import io.vanillabp.integration.extension.spi.resolver.PhaseTwoOutboxResolver;
import io.vanillabp.integration.spi.AggregatePersistenceAware;
import io.vanillabp.integration.spi.PhaseOperation;
import io.vanillabp.integration.spi.PhaseTwoCall;
import io.vanillabp.integration.spi.PhaseTwoOutbox;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

@ExtendWith(SuppressOutputExtension.class)
@ExtendWith(MockitoExtension.class)
public class MigrationProcessServiceTest {

  /**
   * What a probe is asked about. Any scope does here. The adapters of this test answer from
   * what the test told them, not from a deployment.
   */
  private static final io.vanillabp.integration.adapter.spi.WorkflowScope SCOPE = io.vanillabp.integration.adapter.spi.WorkflowScope
      .of("test-module", "TestProcess");

  @Mock
  private MigratableProcessService<Object> processService;

  /**
   * What the adapter was asked to do. A mocked adapter answers no phase operations at all
   * unless it is told to, see {@link io.vanillabp.migration.test.AdapterMocks}.
   */
  private io.vanillabp.migration.test.RecordedPhaseOperations<Object> recorded;

  @org.junit.jupiter.api.BeforeEach
  public void adapterRecordsItsOperations() {

    recorded = io.vanillabp.migration.test.AdapterMocks.recordingItsOperations(processService);

  }

  @Mock
  private AggregatePersistenceAware<Object> aggregatePersistence;

  @Mock
  private PhaseTwoOutbox phaseTwoOutbox;

  @Mock
  private PhaseTwoOutboxResolver phaseTwoOutboxResolver;

  /**
   * Creates properties with one configured and prioritized adapter, 'test-adapter'.
   */
  private MigrationAdapterProperties createProperties() {

    final var properties = MigrationAdapterProperties
        .builder()
        .adapters(Map.of("test-adapter", AdapterConfigProperties.ofType("dummy")))
        .prioritizedAdapters(List.of("test-adapter"))
        .build();
    properties.validateAndLink();
    return properties;

  }

  /**
   * The call which a start of aggregate 42 schedules. Everything of it is fixed except the
   * moment it was planned. That moment only has to be there.
   */
  private static boolean isTheStartOfAggregate42(
      final PhaseTwoCall call) {

    final var withoutTheMoment = new java.util.HashMap<>(call.args());
    final var plannedAt = withoutTheMoment.remove(PhaseTwoCall.ARG_PLANNED_AT);
    return (plannedAt != null) && PhaseTwoCall
        .of(PhaseOperation.START_WORKFLOW, "test-module", "TestProcess", "42", "test-adapter", Map.of())
        .equals(PhaseTwoCall
            .of(PhaseOperation.START_WORKFLOW, call.workflowModuleId(), call.bpmnProcessId(), call
                .workflowAggregateId(), call.adapterId(), withoutTheMoment));

  }

  @Test
  @DisplayName("Constructor fails if no process services are given at all")
  public void constructorFailsOnEmptyListOfProcessServices() {

    final var exception = assertThrowsExactly(
        IllegalStateException.class,
        () -> MigrationProcessService
            .forBpmnProcess("test-module", "TestProcess", Object.class)
            .properties(createProperties())
            .aggregatePersistence(aggregatePersistence)
            .processServices(List.of())
            .build());

    // the exception has to name the workflow module, the BPMN process ID and the
    // prioritized adapters
    assertTrue(exception.getMessage().contains("test-module"));
    assertTrue(exception.getMessage().contains("TestProcess"));
    assertTrue(exception.getMessage().contains("test-adapter"));

  }

  @Test
  @DisplayName("Constructor fails if no process service matches any prioritized adapter")
  public void constructorFailsIfNoProcessServiceMatches() {

    when(processService.getAdapterId()).thenReturn("other-adapter");

    final var exception = assertThrowsExactly(
        IllegalStateException.class,
        () -> MigrationProcessService
            .forBpmnProcess("test-module", "TestProcess", Object.class)
            .properties(createProperties())
            .aggregatePersistence(aggregatePersistence)
            .processServices(List
                .of(processService))
            .build());

    assertTrue(exception.getMessage().contains("test-module"));
    assertTrue(exception.getMessage().contains("TestProcess"));
    assertTrue(exception.getMessage().contains("test-adapter"));

  }

  /**
   * Creates properties with two configured and prioritized adapters, 'first-adapter' and
   * 'second-adapter', in this order of priority.
   */
  private MigrationAdapterProperties createTwoAdapterProperties() {

    final var properties = MigrationAdapterProperties
        .builder()
        .adapters(Map.of(
            "first-adapter", AdapterConfigProperties.ofType("dummy"), "second-adapter", AdapterConfigProperties
                .ofType("other")))
        .prioritizedAdapters(List.of("first-adapter", "second-adapter"))
        .build();
    properties.validateAndLink();
    return properties;

  }

  @Test
  @DisplayName("Constructor fails fast if ANY prioritized adapter has no process service (B2)")
  public void constructorFailsFastOnAnyMissingPrioritizedAdapter() {

    // only the SECOND prioritized adapter is served. Before the fix, the missing one was
    // silently dropped, and workflows started in the wrong BPMS
    when(processService.getAdapterId()).thenReturn("second-adapter");

    final var exception = assertThrowsExactly(
        IllegalStateException.class,
        () -> MigrationProcessService
            .forBpmnProcess("test-module", "TestProcess", Object.class)
            .properties(createTwoAdapterProperties())
            .aggregatePersistence(aggregatePersistence)
            .processServices(List
                .of(processService))
            .build());

    // the guiding message has to name the adapter id, module and process. It also names
    // the likely causes: a missing dependency, or a typo in the keys of prioritized-adapters
    assertTrue(exception.getMessage().contains("first-adapter"));
    assertTrue(exception.getMessage().contains("test-module"));
    assertTrue(exception.getMessage().contains("TestProcess"));
    assertTrue(exception.getMessage().contains("classpath"));
    assertTrue(exception.getMessage().contains("vanillabp.prioritized-adapters"));
    assertTrue(exception.getMessage().contains("vanillabp.workflow-modules.test-module.prioritized-adapters"));

  }

  @Test
  @DisplayName("Election order follows the configured priorities, not the bean registration order")
  public void electionOrderFollowsConfiguredPriorities() {

    @SuppressWarnings("unchecked")
    final MigratableProcessService<Object> secondAdapter = org.mockito.Mockito.mock(MigratableProcessService.class);
    final var recordedOfSecondAdapter = io.vanillabp.migration.test.AdapterMocks
        .recordingItsOperations(secondAdapter);
    when(processService.getAdapterId()).thenReturn("first-adapter");
    when(secondAdapter.getAdapterId()).thenReturn("second-adapter");

    // the beans come in REVERSE order of priority. The election must still follow the
    // configured priorities
    final var testee = MigrationProcessService
        .forBpmnProcess("test-module", "TestProcess", Object.class)
        .properties(createTwoAdapterProperties())
        .aggregatePersistence(aggregatePersistence)
        .processServices(List
            .of(secondAdapter, processService))
        .phaseTwoOutboxResolver(phaseTwoOutboxResolver)
        .build();

    final var aggregate = new Object();
    when(aggregatePersistence.save(aggregate)).thenReturn(aggregate);
    when(aggregatePersistence.getAggregateId(aggregate)).thenReturn(42L);
    when(phaseTwoOutboxResolver.resolveFor(Object.class)).thenReturn(phaseTwoOutbox);

    testee.startWorkflow(aggregate);

    // phase one has to run only in the adapter with the highest priority
    final var phaseOne = recorded.phaseOneOf(PhaseOperation.START_WORKFLOW);
    assertEquals(1, phaseOne.size());
    assertEquals("test-module", phaseOne.getFirst().workflowModuleId());
    assertEquals("TestProcess", phaseOne.getFirst().bpmnProcessId());
    assertEquals(aggregatePersistence, phaseOne.getFirst().aggregatePersistence());
    assertEquals(aggregate, phaseOne.getFirst().workflowAggregate());
    assertTrue(recordedOfSecondAdapter.phaseOne().isEmpty());

  }

  @Test
  @DisplayName("startWorkflow fails fast on a null or blank aggregate ID (checked once, in core)")
  public void startWorkflowFailsOnNullOrBlankAggregateId() {

    when(processService.getAdapterId()).thenReturn("test-adapter");

    final var testee = MigrationProcessService
        .forBpmnProcess("test-module", "TestProcess", Object.class)
        .properties(createProperties())
        .aggregatePersistence(aggregatePersistence)
        .processServices(List
            .of(processService))
        .build();

    final var aggregate = new Object();
    when(aggregatePersistence.save(aggregate)).thenReturn(aggregate);

    // null ID
    when(aggregatePersistence.getAggregateId(aggregate)).thenReturn(null);
    final var nullException = assertThrowsExactly(
        IllegalStateException.class,
        () -> testee.startWorkflow(aggregate));
    assertTrue(nullException.getMessage().contains(Object.class.getName()));
    assertTrue(nullException.getMessage().contains("starting the workflow"));

    // blank ID
    when(aggregatePersistence.getAggregateId(aggregate)).thenReturn("  ");
    assertThrowsExactly(
        IllegalStateException.class,
        () -> testee.startWorkflow(aggregate));

    // the adapter is never reached
    assertTrue(recorded.phaseOne().isEmpty());

  }

  @Test
  @DisplayName("startWorkflow passes the attached aggregate to phase one")
  public void startWorkflowPassesAttachedAggregateToPhaseOne() {

    when(processService.getAdapterId()).thenReturn("test-adapter");
    when(phaseTwoOutboxResolver.resolveFor(Object.class)).thenReturn(phaseTwoOutbox);

    final var testee = MigrationProcessService
        .forBpmnProcess("test-module", "TestProcess", Object.class)
        .properties(createProperties())
        .aggregatePersistence(aggregatePersistence)
        .processServices(List
            .of(processService))
        .phaseTwoOutboxResolver(phaseTwoOutboxResolver)
        .build();

    // with JPA and generated IDs, the attached aggregate which save returns may be another
    // object than the detached one passed to startWorkflow
    final var detachedAggregate = new Object();
    final var attachedAggregate = new Object();
    when(aggregatePersistence.save(detachedAggregate)).thenReturn(attachedAggregate);
    when(aggregatePersistence.getAggregateId(attachedAggregate)).thenReturn(42L);

    final var result = testee.startWorkflow(detachedAggregate);

    assertSame(attachedAggregate, result);
    // the ATTACHED aggregate reaches phase one, never the one which the caller handed in
    final var phaseOne = recorded.phaseOneOf(PhaseOperation.START_WORKFLOW);
    assertEquals(1, phaseOne.size());
    assertEquals(attachedAggregate, phaseOne.getFirst().workflowAggregate());
    assertNotEquals(detachedAggregate, phaseOne.getFirst().workflowAggregate());

  }

  @Test
  @DisplayName("startWorkflow schedules phase two via the outbox")
  public void startWorkflowSchedulesPhaseTwo() {

    when(processService.getAdapterId()).thenReturn("test-adapter");
    when(phaseTwoOutboxResolver.resolveFor(Object.class)).thenReturn(phaseTwoOutbox);

    final var testee = MigrationProcessService
        .forBpmnProcess("test-module", "TestProcess", Object.class)
        .properties(createProperties())
        .aggregatePersistence(aggregatePersistence)
        .processServices(List
            .of(processService))
        .phaseTwoOutboxResolver(phaseTwoOutboxResolver)
        .build();

    final var aggregate = new Object();
    when(aggregatePersistence.save(aggregate)).thenReturn(aggregate);
    when(aggregatePersistence.getAggregateId(aggregate)).thenReturn(42L);

    testee.startWorkflow(aggregate);

    // the adapter elected in phase one is part of the scheduled call. Phase two uses exactly
    // this adapter. It does not elect one again from the priorities of that later moment
    verify(phaseTwoOutbox)
        .schedule(
            org.mockito.ArgumentMatchers.argThat(MigrationProcessServiceTest::isTheStartOfAggregate42));

  }

  @Test
  @DisplayName("startWorkflowPhaseTwo uses the adapter persisted with the outbox entry")
  public void startWorkflowPhaseTwoUsesPersistedAdapter() {

    when(processService.getAdapterId()).thenReturn("test-adapter");

    final var testee = MigrationProcessService
        .forBpmnProcess("test-module", "TestProcess", Object.class)
        .properties(createProperties())
        .aggregatePersistence(aggregatePersistence)
        .processServices(List
            .of(processService))
        .phaseTwoOutboxResolver(phaseTwoOutboxResolver)
        .build();

    testee.executePhaseTwo(PhaseOperation.START_WORKFLOW, 42L, "test-adapter", Map.of(), false);

    final var phaseTwo = recorded.phaseTwoOf(PhaseOperation.START_WORKFLOW);
    assertEquals(1, phaseTwo.size());
    assertEquals(42L, phaseTwo.getFirst().workflowAggregate());

  }

  @Test
  @DisplayName("startWorkflowPhaseTwo fails with a guiding message if the persisted adapter is no longer configured")
  public void startWorkflowPhaseTwoFailsOnStaleAdapter() {

    when(processService.getAdapterId()).thenReturn("test-adapter");

    final var testee = MigrationProcessService
        .forBpmnProcess("test-module", "TestProcess", Object.class)
        .properties(createProperties())
        .aggregatePersistence(aggregatePersistence)
        .processServices(List
            .of(processService))
        .phaseTwoOutboxResolver(phaseTwoOutboxResolver)
        .build();

    final var exception = assertThrowsExactly(
        IllegalStateException.class,
        () -> testee.executePhaseTwo(PhaseOperation.START_WORKFLOW, 42L, "removed-adapter", Map.of(), false));

    // the message has to name the stale adapter, the BPMN process and the workflow module.
    // It also says that the entry is stale after a configuration change
    assertTrue(exception.getMessage().contains("removed-adapter"));
    assertTrue(exception.getMessage().contains("TestProcess"));
    assertTrue(exception.getMessage().contains("test-module"));
    assertTrue(exception.getMessage().contains("configuration"));
    assertTrue(recorded.phaseTwo().isEmpty());

  }

  @Test
  @DisplayName("Re-dispatch mitigation: a previously attempted start entry probes the adapter and skips if the workflow is known")
  public void redispatchedStartSkipsIfWorkflowIsKnown() {

    when(processService.getAdapterId()).thenReturn("test-adapter");
    when(processService.awarenessOfWorkflowForRedispatch(SCOPE, aggregatePersistence, 42L, null))
        .thenReturn(io.vanillabp.integration.adapter.spi.WorkflowAwareness.ACTIVE);

    final var testee = MigrationProcessService
        .forBpmnProcess("test-module", "TestProcess", Object.class)
        .properties(createProperties())
        .aggregatePersistence(aggregatePersistence)
        .processServices(List
            .of(processService))
        .phaseTwoOutboxResolver(phaseTwoOutboxResolver)
        .build();

    testee.executePhaseTwo(PhaseOperation.START_WORKFLOW, 42L, "test-adapter", Map.of(), true);

    // the previous dispatch already started the workflow, so there is no second start
    assertTrue(recorded.phaseTwo().isEmpty());

  }

  @Test
  @DisplayName("Re-dispatch mitigation: an unknown workflow proceeds with the (idempotent) start")
  public void redispatchedStartProceedsIfWorkflowIsUnknown() {

    when(processService.getAdapterId()).thenReturn("test-adapter");
    when(processService.awarenessOfWorkflowForRedispatch(SCOPE, aggregatePersistence, 42L, null))
        .thenReturn(io.vanillabp.integration.adapter.spi.WorkflowAwareness.UNKNOWN_TO_BPMS);

    final var testee = MigrationProcessService
        .forBpmnProcess("test-module", "TestProcess", Object.class)
        .properties(createProperties())
        .aggregatePersistence(aggregatePersistence)
        .processServices(List
            .of(processService))
        .phaseTwoOutboxResolver(phaseTwoOutboxResolver)
        .build();

    testee.executePhaseTwo(PhaseOperation.START_WORKFLOW, 42L, "test-adapter", Map.of(), true);

    final var phaseTwo = recorded.phaseTwoOf(PhaseOperation.START_WORKFLOW);
    assertEquals(1, phaseTwo.size());
    assertEquals(42L, phaseTwo.getFirst().workflowAggregate());

  }

  @Test
  @DisplayName("Re-dispatch mitigation: an unavailable BPMS fails the dispatch - the outbox entry stays pending")
  public void redispatchedStartFailsIfBpmsIsUnavailable() {

    when(processService.getAdapterId()).thenReturn("test-adapter");
    when(processService.awarenessOfWorkflowForRedispatch(SCOPE, aggregatePersistence, 42L, null))
        .thenReturn(io.vanillabp.integration.adapter.spi.WorkflowAwareness.BPMS_UNAVAILABLE);

    final var testee = MigrationProcessService
        .forBpmnProcess("test-module", "TestProcess", Object.class)
        .properties(createProperties())
        .aggregatePersistence(aggregatePersistence)
        .processServices(List
            .of(processService))
        .phaseTwoOutboxResolver(phaseTwoOutboxResolver)
        .build();

    final var exception = assertThrowsExactly(
        IllegalStateException.class,
        () -> testee.executePhaseTwo(PhaseOperation.START_WORKFLOW, 42L, "test-adapter", Map.of(), true));

    assertTrue(exception.getMessage().contains("test-adapter"));
    assertTrue(exception.getMessage().contains("retried"));
    assertTrue(recorded.phaseTwo().isEmpty());

  }

  @Test
  @DisplayName("A first-time start dispatch never probes - the mitigation is for re-dispatches only")
  public void firstStartDispatchNeverProbes() {

    when(processService.getAdapterId()).thenReturn("test-adapter");

    final var testee = MigrationProcessService
        .forBpmnProcess("test-module", "TestProcess", Object.class)
        .properties(createProperties())
        .aggregatePersistence(aggregatePersistence)
        .processServices(List
            .of(processService))
        .phaseTwoOutboxResolver(phaseTwoOutboxResolver)
        .build();

    testee.executePhaseTwo(PhaseOperation.START_WORKFLOW, 42L, "test-adapter", Map.of(), false);

    verify(processService, never()).awarenessOfWorkflowForRedispatch(any(), any(), any(), any());
    final var phaseTwo = recorded.phaseTwoOf(PhaseOperation.START_WORKFLOW);
    assertEquals(1, phaseTwo.size());
    assertEquals(42L, phaseTwo.getFirst().workflowAggregate());

  }

  @Test
  @DisplayName("Re-dispatch mitigation applies to starting by message, too")
  public void redispatchedStartByMessageSkipsIfWorkflowIsKnown() {

    when(processService.getAdapterId()).thenReturn("test-adapter");
    when(processService.awarenessOfWorkflowForRedispatch(SCOPE, aggregatePersistence, 42L, null))
        .thenReturn(io.vanillabp.integration.adapter.spi.WorkflowAwareness.COMPLETED);

    final var testee = MigrationProcessService
        .forBpmnProcess("test-module", "TestProcess", Object.class)
        .properties(createProperties())
        .aggregatePersistence(aggregatePersistence)
        .processServices(List
            .of(processService))
        .phaseTwoOutboxResolver(phaseTwoOutboxResolver)
        .build();

    testee
        .executePhaseTwo(
            PhaseOperation.START_WORKFLOW_BY_MESSAGE,
            42L,
            "test-adapter",
            Map.of(PhaseTwoCall.ARG_MESSAGE_NAME, "test-message"),
            true);

    assertTrue(recorded.phaseTwo().isEmpty());

  }

  @Test
  @DisplayName("startWorkflow fails if no outbox is available")
  public void startWorkflowFailsIfOutboxIsMissing() {

    when(processService.getAdapterId()).thenReturn("test-adapter");

    final var testee = MigrationProcessService
        .forBpmnProcess("test-module", "TestProcess", Object.class)
        .properties(createProperties())
        .aggregatePersistence(aggregatePersistence)
        .processServices(List
            .of(processService))
        .build();

    final var aggregate = new Object();
    when(aggregatePersistence.save(aggregate)).thenReturn(aggregate);
    when(aggregatePersistence.getAggregateId(aggregate)).thenReturn(42L);

    final var exception = assertThrowsExactly(
        IllegalStateException.class,
        () -> testee.startWorkflow(aggregate));

    // the exception has to name the adapter, the BPMN process ID, the workflow module and
    // the missing SPI interface
    assertTrue(exception.getMessage().contains("test-adapter"));
    assertTrue(exception.getMessage().contains("TestProcess"));
    assertTrue(exception.getMessage().contains("test-module"));
    assertTrue(exception.getMessage().contains("PhaseTwoOutbox"));

  }

  @Test
  @DisplayName("Startup validation fails with remedies if no outbox resolves")
  public void startupValidationFailsIfOutboxNotResolvable() {

    when(processService.getAdapterId()).thenReturn("test-adapter");
    when(phaseTwoOutboxResolver.resolveFor(Object.class)).thenReturn(null);
    when(phaseTwoOutboxResolver.remediesDescription()).thenReturn("- add the platform's outbox starter, or");

    final var properties = createProperties();
    final var testee = MigrationProcessService
        .forBpmnProcess("test-module", "TestProcess", Object.class)
        .properties(properties)
        .aggregatePersistence(aggregatePersistence)
        .processServices(List
            .of(processService))
        .phaseTwoOutboxResolver(phaseTwoOutboxResolver)
        .build();

    testee.validatePhaseTwoOutboxAtStartup();

    // the reason is collected and thrown once, at the end of the start
    final var exception = properties.startupFindings().theRefusal();
    assertNotNull(exception, "the start has to be refused");

    // the message names the adapter, process, module and aggregate, the remedies of the
    // platform and the escape hatches of the SPI
    assertTrue(exception.getMessage().contains("test-adapter"));
    assertTrue(exception.getMessage().contains("TestProcess"));
    assertTrue(exception.getMessage().contains("test-module"));
    assertTrue(exception.getMessage().contains(Object.class.getName()));
    assertTrue(exception.getMessage().contains("add the platform's outbox starter"));
    assertTrue(exception.getMessage().contains("PhaseTwoOutbox"));
    assertTrue(exception.getMessage().contains("PhaseTwoOutboxAware"));
    // the box indents what it renders. So the rule about consecutive spaces is about the
    // message a check reported, not about the block it ends up in
    final var reported = properties
        .startupFindings()
        .findings()
        .getFirst()
        .message();
    assertFalse(reported.contains("  "), "message must not contain consecutive spaces");

  }

  @Test
  @DisplayName("The outbox resolved at startup is reused when starting workflows")
  public void outboxResolvedAtStartupIsReused() {

    when(processService.getAdapterId()).thenReturn("test-adapter");
    when(phaseTwoOutboxResolver.resolveFor(Object.class)).thenReturn(phaseTwoOutbox);

    final var testee = MigrationProcessService
        .forBpmnProcess("test-module", "TestProcess", Object.class)
        .properties(createProperties())
        .aggregatePersistence(aggregatePersistence)
        .processServices(List
            .of(processService))
        .phaseTwoOutboxResolver(phaseTwoOutboxResolver)
        .build();

    testee.validatePhaseTwoOutboxAtStartup();

    final var aggregate = new Object();
    when(aggregatePersistence.save(aggregate)).thenReturn(aggregate);
    when(aggregatePersistence.getAggregateId(aggregate)).thenReturn(42L);
    testee.startWorkflow(aggregate);

    verify(phaseTwoOutbox)
        .schedule(
            org.mockito.ArgumentMatchers.argThat(MigrationProcessServiceTest::isTheStartOfAggregate42));
    // resolved exactly once (at startup), not per start of a workflow
    verify(phaseTwoOutboxResolver).resolveFor(Object.class);

  }

  @Test
  @DisplayName("An unconvertible aggregate-ID type fails at construction with a guiding message")
  public void unconvertibleAggregateIdTypeFailsAtConstruction() {

    when(processService.getAdapterId()).thenReturn("test-adapter");
    when(aggregatePersistence.getAggregateIdType()).thenAnswer(invocation -> java.io.InputStream.class);

    final var exception = assertThrowsExactly(
        IllegalStateException.class,
        () -> MigrationProcessService
            .forBpmnProcess("test-module", "TestProcess", Object.class)
            .properties(createProperties())
            .aggregatePersistence(aggregatePersistence)
            .processServices(List
                .of(processService))
            .phaseTwoOutboxResolver(phaseTwoOutboxResolver)
            .build());

    assertTrue(exception.getMessage().contains(Object.class.getName()));
    assertTrue(exception.getMessage().contains("round-trip losslessly"));

  }

  @Test
  @DisplayName("The serialized aggregate ID is converted using the persistence's ID type")
  public void convertAggregateIdUsesPersistenceIdType() {

    when(processService.getAdapterId()).thenReturn("test-adapter");
    when(aggregatePersistence.getAggregateIdType()).thenAnswer(invocation -> Long.class);

    final var testee = MigrationProcessService
        .forBpmnProcess("test-module", "TestProcess", Object.class)
        .properties(createProperties())
        .aggregatePersistence(aggregatePersistence)
        .processServices(List
            .of(processService))
        .phaseTwoOutboxResolver(phaseTwoOutboxResolver)
        .build();

    assertEquals(42L, testee.convertAggregateId("42"));

  }

  @Test
  @DisplayName("Without a determinable ID type the serialized aggregate ID is passed through")
  public void convertAggregateIdPassesThroughWithoutIdType() {

    when(processService.getAdapterId()).thenReturn("test-adapter");

    final var testee = MigrationProcessService
        .forBpmnProcess("test-module", "TestProcess", Object.class)
        .properties(createProperties())
        .aggregatePersistence(aggregatePersistence)
        .processServices(List
            .of(processService))
        .phaseTwoOutboxResolver(phaseTwoOutboxResolver)
        .build();

    assertEquals("custom-id-4711", testee.convertAggregateId("custom-id-4711"));

  }


  @Test
  @DisplayName("A phase-two failure the adapter calls permanent is marked as such")
  public void permanentPhaseTwoFailuresAreMarked() {

    when(processService.getAdapterId()).thenReturn("test-adapter");
    final var rejected = new IllegalArgumentException("the engine rejects this request");
    org.mockito.Mockito
        .lenient()
        .when(processService.phaseOperations())
        .thenReturn(
            io.vanillabp.migration.test.TestPhaseOperations
                .failingInPhaseTwo(PhaseOperation.START_WORKFLOW, rejected));
    when(processService.isPhaseTwoFailureRepeatable(rejected)).thenReturn(false);

    final var testee = MigrationProcessService
        .forBpmnProcess("test-module", "TestProcess", Object.class)
        .properties(createProperties())
        .aggregatePersistence(aggregatePersistence)
        .processServices(List
            .of(processService))
        .phaseTwoOutboxResolver(phaseTwoOutboxResolver)
        .build();

    final var failure = assertThrowsExactly(
        io.vanillabp.integration.spi.PhaseTwoPermanentFailure.class,
        () -> testee.executePhaseTwo(PhaseOperation.START_WORKFLOW, 42L, "test-adapter", Map.of(), false));

    assertEquals(rejected, failure.getCause());
    // the store blocks the entry on this. So the message has to say why it will not be
    // tried again
    assertTrue(failure.getMessage().contains("test-adapter"), failure.getMessage());
    assertTrue(failure.getMessage().contains("repeating it cannot help"), failure.getMessage());

  }

  @Test
  @DisplayName("A start the core refused is permanent, and the adapter is not asked")
  public void aStartTheCoreRefusedIsPermanent() {

    when(processService.getAdapterId()).thenReturn("test-adapter");
    // an engine wraps what its listener threw
    final var wrapped = new IllegalStateException(
        "the engine rolled back", new RuntimeException(new io.vanillabp.integration.adapter.migration.workflowstart.RefusedStart(
            "nobody builds the aggregate")));
    org.mockito.Mockito
        .lenient()
        .when(processService.phaseOperations())
        .thenReturn(
            io.vanillabp.migration.test.TestPhaseOperations
                .failingInPhaseTwo(PhaseOperation.START_WORKFLOW, wrapped));

    final var testee = MigrationProcessService
        .forBpmnProcess("test-module", "TestProcess", Object.class)
        .properties(createProperties())
        .aggregatePersistence(aggregatePersistence)
        .processServices(List
            .of(processService))
        .phaseTwoOutboxResolver(phaseTwoOutboxResolver)
        .build();

    final var failure = assertThrowsExactly(
        io.vanillabp.integration.spi.PhaseTwoPermanentFailure.class,
        () -> testee.executePhaseTwo(PhaseOperation.START_WORKFLOW, 42L, "test-adapter", Map.of(), false));

    assertEquals(wrapped, failure.getCause());
    assertTrue(failure.getMessage().contains("VanillaBP itself refused to start a workflow"), failure.getMessage());
    org.mockito.Mockito
        .verify(processService, org.mockito.Mockito.never())
        .isPhaseTwoFailureRepeatable(org.mockito.ArgumentMatchers.any());

  }

  @Test
  @DisplayName("A phase-two failure worth repeating travels unchanged - the store retries it")
  public void repeatablePhaseTwoFailuresTravelUnchanged() {

    when(processService.getAdapterId()).thenReturn("test-adapter");
    final var conflict = new IllegalStateException("another transaction touched the same row");
    org.mockito.Mockito
        .lenient()
        .when(processService.phaseOperations())
        .thenReturn(
            io.vanillabp.migration.test.TestPhaseOperations
                .failingInPhaseTwo(PhaseOperation.START_WORKFLOW, conflict));
    when(processService.isPhaseTwoFailureRepeatable(conflict)).thenReturn(true);

    final var testee = MigrationProcessService
        .forBpmnProcess("test-module", "TestProcess", Object.class)
        .properties(createProperties())
        .aggregatePersistence(aggregatePersistence)
        .processServices(List
            .of(processService))
        .phaseTwoOutboxResolver(phaseTwoOutboxResolver)
        .build();

    assertEquals(
        conflict,
        assertThrowsExactly(
            IllegalStateException.class,
            () -> testee.executePhaseTwo(PhaseOperation.START_WORKFLOW, 42L, "test-adapter", Map.of(), false)));

  }

  @Test
  @DisplayName("A phase-two failure the adapter calls a collision is marked, so the router repeats it at once")
  public void collisionsInPhaseTwoAreMarked() {

    when(processService.getAdapterId()).thenReturn("test-adapter");
    final var lostRace = new IllegalStateException("another transaction changed the same workflow");
    org.mockito.Mockito
        .lenient()
        .when(processService.phaseOperations())
        .thenReturn(
            io.vanillabp.migration.test.TestPhaseOperations
                .failingInPhaseTwo(PhaseOperation.START_WORKFLOW, lostRace));
    when(processService.isPhaseTwoFailureRepeatable(lostRace)).thenReturn(true);
    when(processService.kindOfPhaseTwoFailure(lostRace))
        .thenReturn(io.vanillabp.integration.adapter.spi.PhaseTwoFailureKind.COLLISION);

    final var testee = MigrationProcessService
        .forBpmnProcess("test-module", "TestProcess", Object.class)
        .properties(createProperties())
        .aggregatePersistence(aggregatePersistence)
        .processServices(List
            .of(processService))
        .phaseTwoOutboxResolver(phaseTwoOutboxResolver)
        .build();

    final var collision = assertThrowsExactly(
        io.vanillabp.integration.adapter.migration.processservice.PhaseTwoCollision.class,
        () -> testee.executePhaseTwo(PhaseOperation.START_WORKFLOW, 42L, "test-adapter", Map.of(), false));
    assertEquals(lostRace, collision.getCause());

  }

  @Test
  @DisplayName("A phase-two failure the adapter calls busy is marked, so the store plans it again without counting an attempt")
  public void busyAnswersInPhaseTwoAreMarked() {

    when(processService.getAdapterId()).thenReturn("test-adapter");
    final var backpressure = new IllegalStateException("RESOURCE_EXHAUSTED");
    org.mockito.Mockito
        .lenient()
        .when(processService.phaseOperations())
        .thenReturn(
            io.vanillabp.migration.test.TestPhaseOperations
                .failingInPhaseTwo(PhaseOperation.START_WORKFLOW, backpressure));
    when(processService.isPhaseTwoFailureRepeatable(backpressure)).thenReturn(true);
    when(processService.kindOfPhaseTwoFailure(backpressure))
        .thenReturn(io.vanillabp.integration.adapter.spi.PhaseTwoFailureKind.BUSY);

    final var testee = MigrationProcessService
        .forBpmnProcess("test-module", "TestProcess", Object.class)
        .properties(createProperties())
        .aggregatePersistence(aggregatePersistence)
        .processServices(List
            .of(processService))
        .phaseTwoOutboxResolver(phaseTwoOutboxResolver)
        .build();

    final var busy = assertThrowsExactly(
        io.vanillabp.integration.spi.PhaseTwoBpmsBusy.class,
        () -> testee.executePhaseTwo(PhaseOperation.START_WORKFLOW, 42L, "test-adapter", Map.of(), false));
    assertEquals(backpressure, busy.getCause());
    // the store writes this message into its WARN line, and the entry does not know the adapter
    assertTrue(busy.getMessage().contains("adapter 'test-adapter'"), busy.getMessage());
    assertTrue(busy.getMessage().contains("RESOURCE_EXHAUSTED"), busy.getMessage());

  }

  @Test
  @DisplayName("Phase two of a start records which adapter holds the workflow - no probing needed")
  public void phaseTwoOfAStartFillsTheAdapterCache() {

    when(processService.getAdapterId()).thenReturn("test-adapter");
    final var cache = new io.vanillabp.integration.adapter.migration.processservice.InMemoryWorkflowAdapterCache();

    final var testee = MigrationProcessService
        .forBpmnProcess("test-module", "TestProcess", Object.class)
        .properties(createProperties())
        .aggregatePersistence(aggregatePersistence)
        .processServices(List
            .of(processService))
        .phaseTwoOutboxResolver(phaseTwoOutboxResolver)
        .workflowAdapterCache(cache)
        .build();
    testee.executePhaseTwo(PhaseOperation.START_WORKFLOW, 42L, "test-adapter", Map.of(), false);

    // the next operation on that workflow probes this adapter first. That lets it wait
    // out an eventually consistent BPMS instead of failing
    assertEquals(
        "test-adapter", cache.get("test-module", "TestProcess", "42").orElseThrow());

  }

  @Test
  @DisplayName("An inbound delivery records which adapter holds the workflow")
  public void anInboundDeliveryFillsTheAdapterCache() {

    when(processService.getAdapterId()).thenReturn("test-adapter");
    final var cache = new io.vanillabp.integration.adapter.migration.processservice.InMemoryWorkflowAdapterCache();
    final var testee = MigrationProcessService
        .forBpmnProcess("test-module", "TestProcess", Object.class)
        .properties(createProperties())
        .aggregatePersistence(aggregatePersistence)
        .processServices(List
            .of(processService))
        .phaseTwoOutboxResolver(phaseTwoOutboxResolver)
        .workflowAdapterCache(cache)
        .build();

    // a handler which does not subscribe to the delivered event. The delivery still proves
    // where the workflow lives. That is why the recording happens first
    final var handler = org.mockito.Mockito
        .mock(io.vanillabp.integration.adapter.migration.workflowtask.WorkflowTaskHandler.class);
    when(handler.acceptsEvent(any())).thenReturn(false);
    testee.executeWorkflowTask(
        handler, new io.vanillabp.integration.adapter.spi.workflowtask.TaskInvocationContext() {

          @Override
          public String getAdapterId() {
            return "test-adapter";
          }

          @Override
          public String getTaskDefinition() {
            return "someTask";
          }

          @Override
          public String getWorkflowAggregateId() {
            return "42";
          }

          @Override
          public io.vanillabp.spi.service.TaskEvent.Event getTaskEvent() {
            return io.vanillabp.spi.service.TaskEvent.Event.CANCELED;
          }

        }, null, List.of());

    assertEquals(
        "test-adapter", cache.get("test-module", "TestProcess", "42").orElseThrow());

  }

  /**
   * Runs the work it is handed, right here. A delivery which reaches the workflow aggregate
   * needs a transaction, and this test has no platform to open one.
   */
  private static class RunItRightHere implements io.vanillabp.integration.spi.TransactionRunner {

    @Override
    public <T> T requireNew(
        final java.util.function.Supplier<T> work) {
      return work.get();
    }

    @Override
    public <T> T inCurrent(
        final java.util.function.Supplier<T> work) {
      return work.get();
    }

    @Override
    public boolean isRollbackOnly() {
      return false;
    }

  }

  /**
   * A delivery of the task 'someTask' of workflow aggregate '42', as an adapter hands it
   * in.
   *
   * @param workflowId What the BPMS calls the workflow, or <code>null</code> for a
   *          delivery which carries no such id
   */
  private static io.vanillabp.integration.adapter.spi.workflowtask.TaskInvocationContext deliveryOfAggregate42(
      final String workflowId) {

    return new io.vanillabp.integration.adapter.spi.workflowtask.TaskInvocationContext() {

      @Override
      public String getAdapterId() {
        return "test-adapter";
      }

      @Override
      public String getTaskDefinition() {
        return "someTask";
      }

      @Override
      public String getWorkflowAggregateId() {
        return "42";
      }

      @Override
      public String getWorkflowId() {
        return workflowId;
      }

    };

  }

  /**
   * The process service of this test, ready to take a delivery.
   */
  private MigrationProcessService<Object> serviceTakingDeliveries() {

    when(processService.getAdapterId()).thenReturn("test-adapter");
    return MigrationProcessService
        .forBpmnProcess("test-module", "TestProcess", Object.class)
        .properties(createProperties())
        .aggregatePersistence(aggregatePersistence)
        .processServices(List
            .of(processService))
        .phaseTwoOutboxResolver(phaseTwoOutboxResolver)
        .build();

  }

  /**
   * A handler which subscribes to whatever is delivered. So the delivery reaches the
   * workflow aggregate.
   */
  private static io.vanillabp.integration.adapter.migration.workflowtask.WorkflowTaskHandler aHandlerTakingEverything() {

    final var handler = org.mockito.Mockito
        .mock(io.vanillabp.integration.adapter.migration.workflowtask.WorkflowTaskHandler.class);
    when(handler.acceptsEvent(any())).thenReturn(true);
    return handler;

  }

  @Test
  @DisplayName("A delivery for a workflow aggregate this application does not have is refused, and the message says why without blaming anybody")
  public void aDeliveryOfAnUnknownWorkflowIsRefusedWithAMessageWhichExplainsIt() {

    // there is no workflow aggregate '42' here. Either it belongs to another application on
    // the same BPMS, or it was deleted here. Nothing can tell the two apart
    when(aggregatePersistence.loadById(any())).thenReturn(null);

    final var testee = serviceTakingDeliveries();

    final var exception = assertThrowsExactly(
        io.vanillabp.integration.adapter.spi.workflowtask.DeliveryOfAnUnknownWorkflowException.class,
        () -> testee
            .executeWorkflowTask(
                aHandlerTakingEverything(),
                deliveryOfAggregate42("2251799813685249"),
                new RunItRightHere(),
                List.of()));

    final var message = exception.getMessage();

    // what happened, in the words of somebody who knows that it may be the fault of neither
    // side
    assertTrue(
        message.startsWith("This application was given a task of a workflow it does not own."),
        message);
    assertFalse(
        message.contains("must not be deleted while the workflow is active"),
        "the message must not read as if the developer had deleted the aggregate: "
            + message);

    // what the BPMS named, so the reader can search for it on the other side
    assertTrue(message.contains("workflow aggregate '42'"), message);
    assertTrue(message.contains("'"
        + Object.class.getName()
        + "'"), message);
    assertTrue(message.contains("adapter 'test-adapter'"), message);
    assertTrue(message.contains("task 'someTask'"), message);
    assertTrue(message.contains("BPMN process 'TestProcess'"), message);
    assertTrue(message.contains("workflow module 'test-module'"), message);
    assertTrue(message.contains("workflow '2251799813685249'"), message);

    // both readings of what happened, and a next step for the one which has one
    assertTrue(message.contains("Another application shares this BPMS and owns this workflow"), message);
    assertTrue(
        message
            .contains(
                "'vanillabp.workflow-modules.test-module.adapters.test-adapter.name-clash-avoidance: use-prefix'"),
        message);
    assertTrue(message.contains("the workflow aggregate was deleted while the workflow was still running"), message);
    assertTrue(message.contains("the BPMS still holds the task"), message);

    // the facts which an adapter reads off the refusal, instead of off its text
    assertEquals("test-adapter", exception.getAdapterId());
    assertEquals("test-module", exception.getWorkflowModuleId());
    assertEquals("TestProcess", exception.getBpmnProcessId());
    assertEquals("someTask", exception.getTaskDefinition());
    assertEquals("42", exception.getWorkflowAggregateId());
    assertEquals("2251799813685249", exception.getWorkflowId());

  }

  @Test
  @DisplayName("A refused delivery is counted, so the second one has an answer to 'does this happen often'")
  public void aRefusedDeliveryIsCounted() {

    when(aggregatePersistence.loadById(any())).thenReturn(null);

    final var counted = new java.util.ArrayList<String>();
    final var testee = serviceTakingDeliveries();
    testee.setMetrics(new io.vanillabp.integration.adapter.migration.observability.VanillaBpMetrics() {

      @Override
      public void taskDeliveredForAnUnknownWorkflow(
          final String adapterId,
          final String workflowModuleId,
          final String bpmnProcessId,
          final String taskDefinition) {

        counted.add(String.join("/", adapterId, workflowModuleId, bpmnProcessId, taskDefinition));

      }

    });

    assertThrowsExactly(
        io.vanillabp.integration.adapter.spi.workflowtask.DeliveryOfAnUnknownWorkflowException.class,
        () -> testee
            .executeWorkflowTask(
                aHandlerTakingEverything(),
                deliveryOfAggregate42(null),
                new RunItRightHere(),
                List.of()));

    assertEquals(List.of("test-adapter/test-module/TestProcess/someTask"), counted);

  }

  @Test
  @DisplayName("A delivery refused because the workflow is not ours leaves no note about it behind")
  public void aRefusedDeliveryTakesItsNoteBack() {

    // the note which adapter holds a workflow is written when the delivery arrives. It has
    // to hold also for a delivery to which the handler does not subscribe. And only reading
    // the aggregate tells whether this application owns the workflow
    when(aggregatePersistence.loadById(any())).thenReturn(null);
    when(processService.getAdapterId()).thenReturn("test-adapter");

    final var cache = new io.vanillabp.integration.adapter.migration.processservice.InMemoryWorkflowAdapterCache();
    final var testee = MigrationProcessService
        .forBpmnProcess("test-module", "TestProcess", Object.class)
        .properties(createProperties())
        .aggregatePersistence(aggregatePersistence)
        .processServices(List.of(processService))
        .phaseTwoOutboxResolver(phaseTwoOutboxResolver)
        .workflowAdapterCache(cache)
        .build();

    assertThrowsExactly(
        io.vanillabp.integration.adapter.spi.workflowtask.DeliveryOfAnUnknownWorkflowException.class,
        () -> testee
            .executeWorkflowTask(
                aHandlerTakingEverything(),
                deliveryOfAggregate42("2251799813685249"),
                new RunItRightHere(),
                List.of()));

    assertTrue(
        cache.hintOf("test-module", "TestProcess", "42").isEmpty(),
        "a delivery this application refused must leave no note about an aggregate id it never had");

  }

  @Test
  @DisplayName("A delivery this application takes leaves the note the next operation reads")
  public void anAcceptedDeliveryLeavesItsNote() {

    when(aggregatePersistence.loadById(any())).thenReturn(new Object());
    when(processService.getAdapterId()).thenReturn("test-adapter");

    final var cache = new io.vanillabp.integration.adapter.migration.processservice.InMemoryWorkflowAdapterCache();
    final var testee = MigrationProcessService
        .forBpmnProcess("test-module", "TestProcess", Object.class)
        .properties(createProperties())
        .aggregatePersistence(aggregatePersistence)
        .processServices(List.of(processService))
        .phaseTwoOutboxResolver(phaseTwoOutboxResolver)
        .workflowAdapterCache(cache)
        .build();

    testee
        .executeWorkflowTask(
            aHandlerTakingEverything(),
            deliveryOfAggregate42("2251799813685249"),
            new RunItRightHere(),
            List.of());

    // the counterpart of the test above. Withdrawing on a refusal must not withdraw on the
    // ordinary delivery, and the note exists for that one
    final var hint = cache.hintOf("test-module", "TestProcess", "42");
    assertTrue(hint.isPresent(), "an accepted delivery has to leave its note");
    assertEquals("test-adapter", hint.get().adapterId());

  }

  @Test
  @DisplayName("A delivery carrying no workflow id of the BPMS leaves that out instead of naming 'null'")
  public void aRefusalWithoutAWorkflowIdSaysNothingAboutIt() {

    when(aggregatePersistence.loadById(any())).thenReturn(null);

    final var testee = serviceTakingDeliveries();

    final var exception = assertThrowsExactly(
        io.vanillabp.integration.adapter.spi.workflowtask.DeliveryOfAnUnknownWorkflowException.class,
        () -> testee
            .executeWorkflowTask(
                aHandlerTakingEverything(),
                deliveryOfAggregate42(null),
                new RunItRightHere(),
                List.of()));

    assertTrue(exception.getMessage().contains("workflow module 'test-module'."), exception.getMessage());
    assertFalse(exception.getMessage().contains("null"), exception.getMessage());

  }


}
