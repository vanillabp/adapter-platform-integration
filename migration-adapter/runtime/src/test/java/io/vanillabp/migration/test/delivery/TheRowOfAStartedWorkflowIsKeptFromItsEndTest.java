package io.vanillabp.migration.test.delivery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mockito;

import io.vanillabp.integration.adapter.migration.config.AdapterConfigProperties;
import io.vanillabp.integration.adapter.migration.config.MigrationAdapterProperties;
import io.vanillabp.integration.adapter.migration.delivery.ExpiredWorkflowStarts;
import io.vanillabp.integration.adapter.migration.delivery.JdbcConnectionAccess;
import io.vanillabp.integration.adapter.migration.delivery.JdbcTaskDeliveryStore;
import io.vanillabp.integration.adapter.migration.processservice.ExtensionWorkflowElection;
import io.vanillabp.integration.adapter.migration.processservice.MigrationProcessService;
import io.vanillabp.integration.adapter.migration.processservice.PhaseTwoRouter;
import io.vanillabp.integration.adapter.migration.workflowtask.WorkflowTaskRegistry;
import io.vanillabp.integration.adapter.spi.MigratableProcessService;
import io.vanillabp.integration.adapter.spi.PhaseOperationHandler;
import io.vanillabp.integration.adapter.spi.WorkflowAwareness;
import io.vanillabp.integration.adapter.spi.WorkflowScope;
import io.vanillabp.integration.adapter.spi.workflowend.WorkflowEndedContext;
import io.vanillabp.integration.extension.spi.resolver.TaskDeliveryLogResolver;
import io.vanillabp.integration.spi.AggregatePersistenceAware;
import io.vanillabp.integration.spi.PhaseOperation;
import io.vanillabp.integration.spi.PhaseTwoCall;
import io.vanillabp.integration.spi.TaskDelivery;
import io.vanillabp.integration.spi.TaskDeliveryLog;
import io.vanillabp.integration.spi.TransactionRunner;
import io.vanillabp.integration.spi.WorkflowStartSieve;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.spi.service.BpmnProcess;
import io.vanillabp.spi.service.WorkflowEnd;
import io.vanillabp.spi.service.WorkflowService;

/**
 * The row about a started workflow is kept for its period, counted from the END of the workflow.
 * This holds every answer the cleanup gets, against the store of the relational database. The two
 * MongoDB stores and the wiring of both platforms have a test of their own.
 */
@ExtendWith(SuppressOutputExtension.class)
public class TheRowOfAStartedWorkflowIsKeptFromItsEndTest {

  private static final String MODULE = "test-module";

  private static final String PROCESS = "TestProcess";

  private static final String ADAPTER = "c8";

  private static final String AGGREGATE = "4711";

  private static final String WORKFLOW = "instance-4711";

  private static final Duration PERIOD = Duration.ofDays(30);

  /** Longer ago than the period. */
  private static final Instant LONG_AGO = Instant.now().minus(Duration.ofDays(40)).truncatedTo(ChronoUnit.MILLIS);

  public static class AnAggregate {
  }

  @WorkflowService(workflowAggregateClass = AnAggregate.class, bpmnProcess = @BpmnProcess(bpmnProcessId = PROCESS))
  public static class AWorkflowService {
  }

  /** The BPMS. It answers what the test says and remembers who it was asked about. */
  private static class TheBpms implements MigratableProcessService<AnAggregate> {

    private final String adapterId;

    private Supplier<WorkflowAwareness> answer = () -> WorkflowAwareness.UNKNOWN_TO_BPMS;

    private boolean canLocateWorkflows = true;

    private final List<String> askedAbout = new LinkedList<>();

    /** Runs while the adapter starts a workflow, as an engine in the same process works. */
    private Runnable whileStarting = () -> {
    };

    private TheBpms(
        final String adapterId) {

      this.adapterId = adapterId;

    }

    @Override
    public String getAdapterId() {
      return adapterId;
    }

    @Override
    public Map<PhaseOperation, PhaseOperationHandler<AnAggregate>> phaseOperations() {

      return Map.of(PhaseOperation.START_WORKFLOW, PhaseOperationHandler.of(request -> {
      }, request -> {
        whileStarting.run();
        request.reportStartedWorkflow(WORKFLOW);
      }));

    }

    @Override
    public boolean canLocateWorkflows() {
      return canLocateWorkflows;
    }

    @Override
    public WorkflowAwareness awarenessOfTask(
        final WorkflowScope scope,
        final Object workflowAggregateId,
        final String taskId) {
      return WorkflowAwareness.UNKNOWN_TO_BPMS;
    }

    @Override
    public WorkflowAwareness awarenessOfUserTask(
        final WorkflowScope scope,
        final Object workflowAggregateId,
        final String taskId) {
      return WorkflowAwareness.UNKNOWN_TO_BPMS;
    }

    @Override
    public WorkflowAwareness awarenessOfWorkflow(
        final WorkflowScope scope,
        final AggregatePersistenceAware<AnAggregate> aggregatePersistence,
        final Object workflowAggregateId) {
      throw new AssertionError("the id of the workflow is known, so it has to be handed over");
    }

    @Override
    public WorkflowAwareness awarenessOfWorkflow(
        final WorkflowScope scope,
        final AggregatePersistenceAware<AnAggregate> aggregatePersistence,
        final Object workflowAggregateId,
        final String workflowId) {

      askedAbout.add(workflowId);
      return answer.get();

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
    public boolean isTransactionActive() {
      return false;
    }

    @Override
    public boolean isRollbackOnly() {
      return false;
    }

  }

  private final JdbcTaskDeliveryStore store;

  private final TheBpms bpms = new TheBpms(ADAPTER);

  private final TheBpms otherBpms = new TheBpms("c7");

  private final PhaseTwoRouter router = new PhaseTwoRouter(new NoTransaction());

  private final MigrationProcessService<AnAggregate> processService;

  public TheRowOfAStartedWorkflowIsKeptFromItsEndTest() {

    final var url = "jdbc:h2:mem:kept-from-its-end-%s;DB_CLOSE_DELAY=-1".formatted(UUID.randomUUID());
    final JdbcConnectionAccess connections = () -> DriverManager.getConnection(url, "sa", "");
    store = new JdbcTaskDeliveryStore(connections, "VANILLABP_TASK_DELIVERY");
    store.createSchemaIfNotExists();

    final var adapters = new HashMap<String, AdapterConfigProperties>();
    adapters.put(ADAPTER, AdapterConfigProperties.ofType("dummy"));
    adapters.put("c7", AdapterConfigProperties.ofType("dummy"));
    final var properties = MigrationAdapterProperties
        .builder()
        .adapters(adapters)
        .prioritizedAdapters(List.of(ADAPTER, "c7"))
        .build();
    properties.validateAndLink();
    processService = MigrationProcessService
        .forBpmnProcess(MODULE, PROCESS, AnAggregate.class)
        .properties(properties)
        .aggregatePersistence(new AggregatePersistenceAware<>() {

          @Override
          public Class<AnAggregate> getAggregateClass() {
            return AnAggregate.class;
          }

          @Override
          public Class<?> getAggregateIdType() {
            return String.class;
          }

        })
        .processServices(List.of(bpms, otherBpms))
        .taskDeliveryLogResolver(new TaskDeliveryLogResolver() {

          @Override
          public TaskDeliveryLog resolveFor(
              final Class<?> workflowAggregateClass) {
            return logOf(store);
          }

          @Override
          public String remediesDescription() {
            return "";
          }

        })
        .build();
    router.register(processService);
    router.setApplicationRuns(true);

  }

  /** The store behind the interface an application's workflow uses. */
  private static TaskDeliveryLog logOf(
      final JdbcTaskDeliveryStore store) {

    return new TaskDeliveryLog() {

      @Override
      public java.util.Optional<TaskDelivery> recordedDelivery(
          final String deliveryKey) {
        return store.recordedDelivery(deliveryKey);
      }

      @Override
      public boolean record(
          final TaskDelivery delivery) {
        return store.record(delivery);
      }

      @Override
      public boolean recordWorkflowStart(
          final TaskDelivery workflowStart) {
        return store.recordWorkflowStart(workflowStart);
      }

      @Override
      public boolean recordWorkflowEnd(
          final String workflowModuleId,
          final String bpmnProcessId,
          final String workflowAggregateId,
          final String workflowId,
          final Instant endedAt) {
        return store.recordWorkflowEnd(workflowModuleId, bpmnProcessId, workflowAggregateId, workflowId, endedAt);
      }

    };

  }

  private void started(
      final String adapterId,
      final String aggregateId,
      final String workflowId,
      final Instant startedAt) {

    store
        .recordWorkflowStart(
            TaskDelivery.workflowStart(adapterId, MODULE, PROCESS, aggregateId, workflowId, startedAt));

  }

  private TaskDelivery rowOf(
      final String aggregateId) {

    return logOf(store).workflowStartOf(MODULE, PROCESS, aggregateId).orElse(null);

  }

  private int cleanUp() {

    return cleanUp(null);

  }

  private int cleanUp(
      final WorkflowStartSieve sieve) {

    return new ExpiredWorkflowStarts(() -> router, sieve).cleanUp(store, PERIOD);

  }

  private boolean isDueAgainWithin(
      final Duration time) {

    return !store.expiredWorkflowStarts(Instant.now().minus(PERIOD).plus(time), false, 10).isEmpty();

  }

  @Test
  @DisplayName("A workflow which runs longer than the period keeps its row for another one")
  public void aWorkflowWhichRuns() {

    started(ADAPTER, AGGREGATE, WORKFLOW, LONG_AGO);
    bpms.answer = () -> WorkflowAwareness.ACTIVE;

    assertEquals(0, cleanUp());
    assertEquals(0, cleanUp());

    assertEquals(WORKFLOW, rowOf(AGGREGATE).workflowId());
    assertEquals(List.of(WORKFLOW), bpms.askedAbout, "one question per period");
    assertFalse(isDueAgainWithin(PERIOD.minusDays(1)));
    assertEquals(LONG_AGO, rowOf(AGGREGATE).recordedAt(), "the row still says when the workflow started");

  }

  @Test
  @DisplayName("A workflow which ended unnoticed keeps its row for one period, and is not asked about again")
  public void aWorkflowWhichEndedUnnoticed() {

    started(ADAPTER, AGGREGATE, WORKFLOW, LONG_AGO);
    bpms.answer = () -> WorkflowAwareness.COMPLETED;

    assertEquals(0, cleanUp());

    assertTrue(rowOf(AGGREGATE).taskClosedAt().isAfter(Instant.now().minusSeconds(60)));
    assertEquals(LONG_AGO, rowOf(AGGREGATE).recordedAt());
    assertEquals(0, store.deleteEndedWorkflowStarts(Instant.now().minus(PERIOD)));
    assertEquals(1, store.deleteEndedWorkflowStarts(Instant.now().plusSeconds(1)));
    assertEquals(1, bpms.askedAbout.size());

  }

  @Test
  @DisplayName("The row of a workflow the BPMS does not know goes at once")
  public void aWorkflowNobodyKnows() {

    started(ADAPTER, AGGREGATE, WORKFLOW, LONG_AGO);

    assertEquals(1, cleanUp());
    assertNull(rowOf(AGGREGATE));

  }

  @Test
  @DisplayName("An unreachable BPMS deletes nothing, is asked once per run, and does not hold up the others")
  public void anUnreachableBpms() {

    started(ADAPTER, "1", "a", LONG_AGO);
    started(ADAPTER, "2", "b", LONG_AGO.plusSeconds(1));
    started("c7", "3", "c", LONG_AGO.plusSeconds(2));
    bpms.answer = () -> {
      throw new IllegalStateException("connection refused");
    };

    assertEquals(1, cleanUp());

    assertEquals("a", rowOf("1").workflowId());
    assertEquals("b", rowOf("2").workflowId());
    assertNull(rowOf("3"), "the other BPMS answered");
    assertEquals(1, bpms.askedAbout.size());
    assertFalse(isDueAgainWithin(Duration.ofHours(23)));
    assertTrue(isDueAgainWithin(Duration.ofHours(25)), "and the question comes again after a day");

  }

  @Test
  @DisplayName("A BPMS which says it is unavailable deletes nothing either")
  public void anUnavailableBpms() {

    started(ADAPTER, AGGREGATE, WORKFLOW, LONG_AGO);
    bpms.answer = () -> WorkflowAwareness.BPMS_UNAVAILABLE;

    assertEquals(0, cleanUp());
    assertEquals(WORKFLOW, rowOf(AGGREGATE).workflowId());

  }

  /** One row per reason why no answer will ever come. */
  private void startedWhereNobodyCanEverAnswer() {

    started(ADAPTER, "1", "a", LONG_AGO);
    started("retired", "2", "b", LONG_AGO);
    store
        .recordWorkflowStart(
            TaskDelivery.workflowStart(ADAPTER, MODULE, "AProcessOfThePast", "3", "c", LONG_AGO));
    bpms.canLocateWorkflows = false;

  }

  private long rowsOfThoseLeft() {

    return store.expiredWorkflowStarts(Instant.now().plus(PERIOD), false, 10).size();

  }

  @Test
  @DisplayName("Where nobody can ever answer, the row goes once the period passed since the start")
  public void nobodyCanEverAnswer() {

    startedWhereNobodyCanEverAnswer();
    started("retired", "young", "d", Instant.now().minus(PERIOD).plus(Duration.ofDays(1)));

    assertEquals(3, cleanUp());

    assertEquals(List.of(), bpms.askedAbout, "an adapter which cannot find workflows would answer with a guess");
    assertEquals(1, rowsOfThoseLeft());
    assertEquals("d", rowOf("young").workflowId(), "its period has not passed");

  }

  @Test
  @DisplayName("Where nobody can ever answer, the aggregate, an open task and a reported end still count")
  public void whatStillKeepsARowNobodyCanJudge() {

    startedWhereNobodyCanEverAnswer();
    assertEquals(0, cleanUp(row -> false));
    assertEquals(0, cleanUp(row -> null));
    assertEquals(3, rowsOfThoseLeft());

    started("retired", "with-a-task", "e", LONG_AGO);
    store
        .record(
            new TaskDelivery(
                "key", "retired", MODULE, PROCESS, "with-a-task", "e", "sign", null, "task-1", "COMPLETION_PENDING", null, null, Instant
                    .now(), null));
    started("retired", "ended", "f", LONG_AGO);
    store.recordWorkflowEnd(MODULE, PROCESS, "ended", "f", Instant.now().minus(Duration.ofDays(1)));

    cleanUp();

    assertEquals("e", rowOf("with-a-task").workflowId());
    assertEquals("f", rowOf("ended").workflowId());

  }

  @Test
  @DisplayName("While the application starts or stops, a missing adapter or process proves nothing")
  public void whileTheApplicationIsNotUp() {

    startedWhereNobodyCanEverAnswer();
    router.setApplicationRuns(false);

    assertEquals(0, cleanUp());
    assertEquals(0, new ExpiredWorkflowStarts(() -> null, null).cleanUp(store, PERIOD));
    assertEquals(0, new ExpiredWorkflowStarts(null, null).cleanUp(store, PERIOD));
    assertEquals(3, rowsOfThoseLeft());

    // nothing was put off. The first run after the start judges the rows
    router.setApplicationRuns(true);
    assertEquals(3, cleanUp());

  }

  @Test
  @DisplayName("A stop which begins while the rows are judged ends the conclusions")
  public void aStopWhichBeginsMeanwhile() {

    started(ADAPTER, "first", "a", LONG_AGO);
    started("retired", "second", "b", LONG_AGO.plusSeconds(1));
    bpms.answer = () -> {
      router.setApplicationRuns(false);
      return WorkflowAwareness.ACTIVE;
    };

    assertEquals(0, cleanUp());
    assertEquals("b", rowOf("second").workflowId());

  }

  @Test
  @DisplayName("An open task proves that the workflow runs, and nobody is asked")
  public void anOpenTask() {

    started(ADAPTER, AGGREGATE, WORKFLOW, LONG_AGO);
    store
        .record(
            new TaskDelivery(
                "key", ADAPTER, MODULE, PROCESS, AGGREGATE, WORKFLOW, "sign", null, "task-1", "COMPLETION_PENDING", null, null, Instant
                    .now(), null));

    assertEquals(0, cleanUp());

    assertEquals(List.of(), bpms.askedAbout);
    assertEquals(WORKFLOW, rowOf(AGGREGATE).workflowId());
    assertFalse(isDueAgainWithin(PERIOD.minusDays(1)));

  }

  @Test
  @DisplayName("Two nodes look at one row, and one of them asks")
  public void twoNodes() {

    started(ADAPTER, AGGREGATE, WORKFLOW, LONG_AGO);
    // the second node runs its cleanup while the first one waits for the answer
    bpms.answer = () -> {
      if (bpms.askedAbout.size() == 1) {
        cleanUp();
      }
      return WorkflowAwareness.ACTIVE;
    };

    cleanUp();

    assertEquals(List.of(WORKFLOW), bpms.askedAbout);

  }

  @Test
  @DisplayName("A second workflow which starts while the BPMS is asked about the first one keeps its row")
  public void aSecondWorkflowStartsMeanwhile() {

    started(ADAPTER, AGGREGATE, WORKFLOW, LONG_AGO);
    bpms.answer = () -> {
      started(ADAPTER, AGGREGATE, "the-second", Instant.now());
      return WorkflowAwareness.UNKNOWN_TO_BPMS;
    };

    assertEquals(0, cleanUp());
    assertEquals("the-second", rowOf(AGGREGATE).workflowId());

  }

  @Test
  @DisplayName("A second workflow starts without the end of the first one, and the end of the first one does not reach it")
  public void theEndBelongsToOneWorkflow() {

    started(ADAPTER, AGGREGATE, WORKFLOW, LONG_AGO);
    assertTrue(store.recordWorkflowEnd(MODULE, PROCESS, AGGREGATE, WORKFLOW, LONG_AGO.plusSeconds(60)));
    started(ADAPTER, AGGREGATE, "the-second", Instant.now());

    assertNull(rowOf(AGGREGATE).taskClosedAt());
    assertFalse(store.recordWorkflowEnd(MODULE, PROCESS, AGGREGATE, WORKFLOW, Instant.now()));
    assertFalse(
        store.recordWorkflowEnd(MODULE, PROCESS, AGGREGATE, null, LONG_AGO),
        "an end before the row was written is the one of an earlier workflow");
    assertNull(rowOf(AGGREGATE).taskClosedAt());

  }

  @Test
  @DisplayName("Where the aggregate keeps the row, the BPMS is asked once and the aggregate decides from then on")
  public void theAggregateStillExists() {

    started(ADAPTER, AGGREGATE, WORKFLOW, LONG_AGO);

    assertEquals(0, cleanUp(row -> false));
    assertEquals(0, cleanUp(row -> false));
    assertEquals(1, bpms.askedAbout.size());

    started(ADAPTER, "ended", "b", LONG_AGO);
    store.recordWorkflowEnd(MODULE, PROCESS, "ended", "b", LONG_AGO);
    assertEquals(0, cleanUp(row -> null));
    assertEquals("b", rowOf("ended").workflowId());
    assertEquals(1, cleanUp(row -> true));
    assertEquals(1, bpms.askedAbout.size());

  }

  @Test
  @DisplayName("A period of zero keeps every row and asks nobody")
  public void aPeriodOfZero() {

    started(ADAPTER, AGGREGATE, WORKFLOW, LONG_AGO);

    assertEquals(0, new ExpiredWorkflowStarts(() -> router, null).cleanUp(store, Duration.ZERO));
    assertEquals(0, new ExpiredWorkflowStarts(() -> router, null).cleanUp(store, null));
    assertEquals(List.of(), bpms.askedAbout);

  }

  /** The report of an adapter that the workflow ended. */
  private WorkflowEndedContext theEnd(
      final String workflowId,
      final boolean embedded,
      final Instant endedAt) {

    return new WorkflowEndedContext() {

      @Override
      public String getWorkflowAggregateId() {
        return AGGREGATE;
      }

      @Override
      public WorkflowEnd.Kind getKind() {
        return WorkflowEnd.Kind.COMPLETED;
      }

      @Override
      public Instant getEndTime() {
        return endedAt;
      }

      @Override
      public String getAdapterId() {
        return ADAPTER;
      }

      @Override
      public String getWorkflowId() {
        return workflowId;
      }

      @Override
      public boolean runInCurrentTransaction() {
        return embedded;
      }

    };

  }

  private WorkflowTaskRegistry registry() {

    final var registry = new WorkflowTaskRegistry(new NoTransaction());
    registry
        .registerWorkflowService(
            MODULE, PROCESS, AWorkflowService.class, AWorkflowService::new, type -> null, processService);
    return registry;

  }

  @Test
  @DisplayName("An end the adapter reports is written down, and the BPMS is never asked about that workflow")
  public void anEndTheAdapterReports() {

    for (final var embedded : List.of(true, false)) {
      started(ADAPTER, AGGREGATE, WORKFLOW, LONG_AGO);
      final var endedAt = Instant.now().minus(Duration.ofDays(1)).truncatedTo(ChronoUnit.MILLIS);

      // no @WorkflowEnded method and no release of records: nobody but this row wants the end
      registry().workflowEnded(MODULE, PROCESS, theEnd(embedded ? null : WORKFLOW, embedded, endedAt));

      assertEquals(endedAt, rowOf(AGGREGATE).taskClosedAt());
      assertEquals(LONG_AGO, rowOf(AGGREGATE).recordedAt(), "the start of the workflow stays what it was");
      assertEquals(0, cleanUp(), "the period counts from the end, which was yesterday");
      assertEquals(1, store.deleteEndedWorkflowStarts(Instant.now()));
    }
    assertEquals(List.of(), bpms.askedAbout);

  }

  @Test
  @DisplayName("An end an extension reports counts the same, and one about an unknown process is ignored")
  public void anEndAnExtensionReports() {

    started(ADAPTER, AGGREGATE, WORKFLOW, LONG_AGO);
    final var election = new ExtensionWorkflowElection(router);

    election.reportWorkflowEnd(MODULE, "NobodyServesThis", AGGREGATE, WORKFLOW, Instant.now());
    assertNull(rowOf(AGGREGATE).taskClosedAt());

    election.reportWorkflowEnd(MODULE, PROCESS, AGGREGATE, WORKFLOW, LONG_AGO.plusSeconds(1));
    assertEquals(1, cleanUp());
    assertEquals(List.of(), bpms.askedAbout);

  }

  @Test
  @DisplayName("A workflow which ends while its start is dispatched gets its end into the row written afterwards")
  public void aWorkflowWhichEndsWhileItIsStarted() {

    // an engine in the same process runs a short workflow to its end inside the call. It names no
    // workflow, and there is no row yet
    bpms.whileStarting = () -> registry().workflowEnded(MODULE, PROCESS, theEnd(null, true, Instant.now()));

    router
        .dispatch(
            PhaseTwoCall
                .of(PhaseOperation.START_WORKFLOW, MODULE, PROCESS, AGGREGATE, ADAPTER, Map.of()));

    assertEquals(WORKFLOW, rowOf(AGGREGATE).workflowId());
    assertTrue(rowOf(AGGREGATE).taskClosedAt() != null, "the end was lost, so the BPMS would be asked");

  }

  @Test
  @DisplayName("The end of a workflow whose start failed does not reach the next attempt")
  public void anEndOfAFailedStartIsForgotten() {

    bpms.whileStarting = () -> {
      registry().workflowEnded(MODULE, PROCESS, theEnd(null, true, Instant.now()));
      throw new IllegalStateException("the transaction rolls back");
    };
    final var call = PhaseTwoCall
        .of(PhaseOperation.START_WORKFLOW, MODULE, PROCESS, AGGREGATE, ADAPTER, Map.of());
    org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class, () -> router.dispatch(call));

    bpms.whileStarting = () -> {
    };
    router.dispatch(call);

    assertNull(rowOf(AGGREGATE).taskClosedAt());

  }

  @Test
  @SuppressWarnings("unchecked")
  @DisplayName("A row which cannot take the end does not fail the report of the end")
  public void aFailingStoreDoesNotFailTheReport() {

    final var failing = Mockito.mock(TaskDeliveryLog.class);
    Mockito
        .when(failing
            .recordWorkflowEnd(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
        .thenThrow(new IllegalStateException("the database is gone"));
    final var service = MigrationProcessService
        .forBpmnProcess(MODULE, PROCESS, AnAggregate.class)
        .properties(new MigrationAdapterProperties())
        .aggregatePersistence(Mockito.mock(AggregatePersistenceAware.class))
        .processServices(List.of(bpms))
        .taskDeliveryLogResolver(new TaskDeliveryLogResolver() {

          @Override
          public TaskDeliveryLog resolveFor(
              final Class<?> workflowAggregateClass) {
            return failing;
          }

          @Override
          public String remediesDescription() {
            return "";
          }

        })
        .build();

    service.writeDownTheWorkflowEnd(AGGREGATE, WORKFLOW, Instant.now());

    Mockito
        .verify(failing)
        .recordWorkflowEnd(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());

  }

}
