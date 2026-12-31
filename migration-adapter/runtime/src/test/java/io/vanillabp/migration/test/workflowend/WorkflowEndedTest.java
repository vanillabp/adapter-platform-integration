package io.vanillabp.migration.test.workflowend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import io.vanillabp.integration.adapter.migration.config.AdapterConfigProperties;
import io.vanillabp.integration.adapter.migration.config.IdempotencyProperties;
import io.vanillabp.integration.adapter.migration.config.MigrationAdapterProperties;
import io.vanillabp.integration.adapter.migration.idempotency.StoredIdempotentCalls;
import io.vanillabp.integration.adapter.migration.processservice.MigrationProcessService;
import io.vanillabp.integration.adapter.migration.workflowtask.WorkflowTaskRegistry;
import io.vanillabp.integration.adapter.spi.MigratableProcessService;
import io.vanillabp.integration.adapter.spi.observability.DeliveryLogContext;
import io.vanillabp.integration.adapter.spi.workflowend.WorkflowEndedContext;
import io.vanillabp.integration.spi.AggregatePersistenceAware;
import io.vanillabp.integration.spi.IdempotentCalls;
import io.vanillabp.integration.spi.TransactionRunner;
import io.vanillabp.integration.spi.observability.LogContext;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.spi.service.WorkflowEnd;
import io.vanillabp.spi.service.WorkflowEnded;
import lombok.Getter;
import lombok.Setter;

/**
 * Telling the application that a workflow ended. The aggregate is loaded, the method is
 * called, and the aggregate is saved. Everything about it is optional. So a process without
 * such a method reports nothing, and an aggregate which is already deleted is not an
 * error.
 */
@ExtendWith(SuppressOutputExtension.class)
public class WorkflowEndedTest {

  private static final String MODULE = "test-module";

  private static final String PROCESS = "TestProcess";

  private static final Instant END_TIME = Instant.parse("2026-08-13T09:15:00Z");

  @Setter
  public static class Aggregate {

    @Getter
    String id;

    String status;

    String endedAs;

  }

  static class InMemoryPersistence implements AggregatePersistenceAware<Aggregate> {

    final Map<Object, Aggregate> aggregates = new HashMap<>();

    boolean saved = false;

    @Override
    public Class<Aggregate> getAggregateClass() {
      return Aggregate.class;
    }

    @Override
    public String getAggregateIdName() {
      return "id";
    }

    @Override
    public Class<?> getAggregateIdType() {
      return String.class;
    }

    @Override
    public Object getAggregateId(
        final Aggregate aggregate) {
      return aggregate.id;
    }

    @Override
    public Aggregate save(
        final Aggregate aggregate) {
      saved = true;
      aggregates.put(aggregate.id, aggregate);
      return aggregate;
    }

    @Override
    public Aggregate loadById(
        final Object aggregateId) {
      return aggregates.get(aggregateId);
    }

  }

  static class TransactionRunnerStub implements TransactionRunner {

    boolean requireNewUsed = false;

    boolean inCurrentUsed = false;

    @Override
    public <T> T requireNew(
        final Supplier<T> work) {
      requireNewUsed = true;
      return work.get();
    }

    @Override
    public <T> T inCurrent(
        final Supplier<T> work) {
      inCurrentUsed = true;
      return work.get();
    }

    @Override
    public boolean isRollbackOnly() {
      return false;
    }

  }

  static class NoticingService {

    @WorkflowEnded
    public void ended(
        final Aggregate aggregate,
        final WorkflowEnd end) {

      aggregate.setStatus("ended");
      aggregate.setEndedAs("%s@%s/%s".formatted(end.kind(), end.time(), end.endEventId()));

    }

  }

  /**
   * Reads the logging context the way a log pattern does, while the end is reported to it.
   */
  static class ReadsTheLogContextService {

    private String workflowIdInTheLog;

    @WorkflowEnded
    public void ended(
        final Aggregate aggregate) {

      workflowIdInTheLog = org.slf4j.MDC.get(LogContext.WORKFLOW_ID);

    }

  }

  /**
   * Builds keys, and nothing else. That needs no store.
   */
  private static final IdempotentCalls CALLS = new StoredIdempotentCalls(null, new IdempotencyProperties(), false, () -> null);

  static class KeyNamingService {

    private String key;

    @WorkflowEnded
    public void ended(
        final Aggregate aggregate) {

      key = CALLS.keyOf("mail");

    }

  }

  static class SilentService {

    // no @WorkflowEnded method, because the application does not want to know

  }

  static class PerEndEventService {

    @WorkflowEnded(id = "Event_Approved")
    public void approved(
        final Aggregate aggregate) {

      aggregate.setStatus("approved");

    }

  }

  static class TwoMethodsForOneEndService {

    @WorkflowEnded
    public void first(
        final Aggregate aggregate) {
    }

    @WorkflowEnded
    public void second(
        final Aggregate aggregate) {
    }

  }

  /**
   * The own failure of the application while it reacts to the end. The notification runs in
   * the transaction which ends the workflow, so this must not be swallowed.
   */
  static class FailingService {

    @WorkflowEnded
    public void ended(
        final Aggregate aggregate) {

      throw new IllegalStateException("the application refused the end");

    }

  }

  static class CheckedExceptionService {

    @WorkflowEnded
    public void ended(
        final Aggregate aggregate) throws Exception {

      throw new Exception("a checked one");

    }

  }

  static class ReturningService {

    @WorkflowEnded
    public String ended(
        final Aggregate aggregate) {

      return "nope";

    }

  }

  static class UnbindableParameterService {

    @WorkflowEnded
    public void ended(
        final Aggregate aggregate,
        final StringBuilder somethingElse) {
    }

  }

  private final InMemoryPersistence persistence = new InMemoryPersistence();

  private MigrationProcessService<Aggregate> processService() {

    return processService(null);

  }

  private MigrationProcessService<Aggregate> processService(
      final io.vanillabp.integration.spi.WorkflowAdapterCache cache) {

    final var properties = MigrationAdapterProperties
        .builder()
        .adapters(Map.of("test-adapter", AdapterConfigProperties.ofType("dummy")))
        .prioritizedAdapters(List.of("test-adapter"))
        .build();
    properties.validateAndLink();

    @SuppressWarnings("unchecked")
    final MigratableProcessService<Aggregate> adapter = mock(MigratableProcessService.class);
    lenient().when(adapter.getAdapterId()).thenReturn("test-adapter");

    return MigrationProcessService
        .forBpmnProcess(MODULE, PROCESS, Aggregate.class)
        .properties(properties)
        .aggregatePersistence(persistence)
        .processServices(List.of(adapter))
        .workflowAdapterCache(cache)
        .build();

  }

  private WorkflowTaskRegistry registry(
      final Class<?> workflowServiceClass,
      final Supplier<Object> bean,
      final TransactionRunner transactionRunner) {

    final var registry = new WorkflowTaskRegistry(transactionRunner);
    registry
        .registerWorkflowService(MODULE, PROCESS, workflowServiceClass, bean, type -> null, processService());
    return registry;

  }

  private Aggregate storeAggregate(
      final String id) {

    final var aggregate = new Aggregate();
    aggregate.id = id;
    aggregate.status = "running";
    persistence.aggregates.put(id, aggregate);
    return aggregate;

  }

  private WorkflowEndedContext context(
      final String aggregateId,
      final WorkflowEnd.Kind kind,
      final String endEventId,
      final boolean joinTransaction) {

    return context(aggregateId, kind, endEventId, joinTransaction, null);

  }

  private WorkflowEndedContext context(
      final String aggregateId,
      final WorkflowEnd.Kind kind,
      final String endEventId,
      final boolean joinTransaction,
      final String adapterId) {

    return new WorkflowEndedContext() {

      @Override
      public String getAdapterId() {
        return adapterId;
      }

      @Override
      public String getWorkflowAggregateId() {
        return aggregateId;
      }

      @Override
      public WorkflowEnd.Kind getKind() {
        return kind;
      }

      @Override
      public Instant getEndTime() {
        return END_TIME;
      }

      @Override
      public String getEndEventId() {
        return endEventId;
      }

      @Override
      public boolean runInCurrentTransaction() {
        return joinTransaction;
      }

    };

  }

  @Test
  @DisplayName("The method is called with the aggregate and how the workflow ended, and the aggregate is saved")
  public void theApplicationIsToldTheEnd() {

    final var transactionRunner = new TransactionRunnerStub();
    final var testee = registry(NoticingService.class, NoticingService::new, transactionRunner);
    storeAggregate("4711");

    testee
        .workflowEnded(
            MODULE, PROCESS, context("4711", WorkflowEnd.Kind.COMPLETED, "Event_Done", false));

    final var aggregate = persistence.aggregates.get("4711");
    assertEquals("ended", aggregate.status);
    assertEquals("COMPLETED@%s/Event_Done".formatted(END_TIME), aggregate.endedAs);
    assertTrue(persistence.saved, "the aggregate has to be saved - that is what the method changed it for");
    assertTrue(transactionRunner.requireNewUsed);

  }

  @Test
  @DisplayName("The end marks the election hint instead of refreshing it")
  public void theEndMarksTheElectionHint() {

    final var cache = new io.vanillabp.integration.adapter.migration.processservice.InMemoryWorkflowAdapterCache();
    final var registry = new WorkflowTaskRegistry(new TransactionRunnerStub());
    registry
        .registerWorkflowService(
            MODULE, PROCESS, NoticingService.class, NoticingService::new, type -> null, processService(cache));
    storeAggregate("4713");
    cache.put(MODULE, PROCESS, "4713", "test-adapter");

    registry
        .workflowEnded(
            MODULE,
            PROCESS,
            context("4713", WorkflowEnd.Kind.COMPLETED, "Event_Done", false, "test-adapter"));

    assertEquals(
        "test-adapter",
        cache.get(MODULE, PROCESS, "4713").orElseThrow(),
        "an operation which crossed the end still finds the adapter which held the workflow");
    assertEquals(
        1,
        cache.endedSize(),
        "but the hint is not worth a full time-to-live any more");

  }

  @Test
  @DisplayName("An election cache which releases ended workflows makes the end worth reporting")
  public void theCacheReleaseAsksForTheEndNotification() {

    final var properties = MigrationAdapterProperties
        .builder()
        .adapters(Map.of("test-adapter", AdapterConfigProperties.ofType("dummy")))
        .prioritizedAdapters(List.of("test-adapter"))
        .workflowAdapterCache(
            io.vanillabp.integration.adapter.migration.config.WorkflowAdapterCacheProperties
                .builder()
                .releaseOnWorkflowEnd(true)
                .build())
        .build();
    properties.validateAndLink();

    final var registry = new WorkflowTaskRegistry(
        new TransactionRunnerStub(), null, List.of(), properties);
    registry
        .registerWorkflowService(
            MODULE, PROCESS, SilentService.class, SilentService::new, type -> null, processService(null));

    assertTrue(
        registry.workflowEndedHandlerExists(MODULE, PROCESS),
        "without the notification the cache never learns that a workflow is over");

  }

  @Test
  @DisplayName("A notification of an embedded BPMS joins the transaction which ended the workflow")
  public void embeddedBpmsJoinTheCallersTransaction() {

    final var transactionRunner = new TransactionRunnerStub();
    final var testee = registry(NoticingService.class, NoticingService::new, transactionRunner);
    storeAggregate("4712");

    testee
        .workflowEnded(
            MODULE, PROCESS, context("4712", WorkflowEnd.Kind.CANCELED, null, true));

    assertTrue(transactionRunner.inCurrentUsed);
    assertFalse(transactionRunner.requireNewUsed);

  }

  @Test
  @DisplayName("Without a method nothing is registered and nothing is reported")
  public void withoutAMethodNothingHappens() {

    final var testee = registry(SilentService.class, SilentService::new, new TransactionRunnerStub());
    storeAggregate("4713");

    assertFalse(testee.workflowEndedHandlerExists(MODULE, PROCESS));
    // an adapter which notifies anyway (a deployed model which outlives its workflow
    // service) must not fail
    testee
        .workflowEnded(MODULE, PROCESS, context("4713", WorkflowEnd.Kind.COMPLETED, null, false));
    assertFalse(persistence.saved);

  }

  @Test
  @DisplayName("An aggregate which does not exist any more is not an error")
  public void aDeletedAggregateIsNoError() {

    final var testee = registry(NoticingService.class, NoticingService::new, new TransactionRunnerStub());

    testee
        .workflowEnded(MODULE, PROCESS, context("gone", WorkflowEnd.Kind.COMPLETED, null, false));

    assertFalse(persistence.saved);

  }

  @Test
  @DisplayName("A method serving one end event ignores the ends of the others")
  public void endEventIdIsHonored() {

    final var testee = registry(PerEndEventService.class, PerEndEventService::new, new TransactionRunnerStub());
    storeAggregate("4714");

    testee
        .workflowEnded(
            MODULE, PROCESS, context("4714", WorkflowEnd.Kind.COMPLETED, "Event_Rejected", false));
    assertEquals("running", persistence.aggregates.get("4714").status);

    testee
        .workflowEnded(
            MODULE, PROCESS, context("4714", WorkflowEnd.Kind.COMPLETED, "Event_Approved", false));
    assertEquals("approved", persistence.aggregates.get("4714").status);

  }

  @Test
  @DisplayName("Two methods serving the same end are ambiguous and fail at startup")
  public void twoMethodsForOneEndFail() {

    final var exception = assertThrows(
        IllegalStateException.class,
        () -> registry(
            TwoMethodsForOneEndService.class,
            TwoMethodsForOneEndService::new,
            new TransactionRunnerStub()));

    assertTrue(exception.getMessage().contains(TwoMethodsForOneEndService.class.getName()));
    assertTrue(exception.getMessage().contains("every end of the workflow"));

  }

  @Test
  @DisplayName("A method returning something fails at startup - a workflow which ended cannot be influenced")
  public void returningMethodFails() {

    final var exception = assertThrows(
        IllegalStateException.class,
        () -> registry(ReturningService.class, ReturningService::new, new TransactionRunnerStub()));

    assertTrue(exception.getMessage().contains("void"));

  }

  @Test
  @DisplayName("A parameter which is neither the aggregate nor the end fails at startup")
  public void unbindableParameterFails() {

    final var exception = assertThrows(
        IllegalStateException.class,
        () -> registry(
            UnbindableParameterService.class,
            UnbindableParameterService::new,
            new TransactionRunnerStub()));

    assertTrue(exception.getMessage().contains(WorkflowEnd.class.getName()));
    assertTrue(exception.getMessage().contains(Aggregate.class.getName()));

  }

  @Test
  @DisplayName("A failure of the application propagates unchanged, so its transaction rolls back")
  public void aFailureOfTheApplicationPropagatesUnchanged() {

    final var testee = registry(FailingService.class, FailingService::new, new TransactionRunnerStub());
    storeAggregate("4716");

    final var exception = assertThrows(
        IllegalStateException.class,
        () -> testee
            .workflowEnded(MODULE, PROCESS, context("4716", WorkflowEnd.Kind.COMPLETED, null, false)));

    // wrapping it would hide the own message of the application. Worse, a caller could
    // treat it as a defect of VanillaBP
    assertEquals("the application refused the end", exception.getMessage());

  }

  @Test
  @DisplayName("A checked exception of the application is reported naming the method which threw it")
  public void aCheckedExceptionIsReportedNamingTheMethod() {

    final var testee = registry(
        CheckedExceptionService.class, CheckedExceptionService::new, new TransactionRunnerStub());
    storeAggregate("4717");

    final var exception = assertThrows(
        IllegalStateException.class,
        () -> testee
            .workflowEnded(MODULE, PROCESS, context("4717", WorkflowEnd.Kind.COMPLETED, null, false)));

    assertTrue(exception.getMessage().contains(CheckedExceptionService.class.getName()), exception.getMessage());
    assertTrue(exception.getMessage().contains("ended"), exception.getMessage());
    assertTrue(exception.getMessage().contains("checked exception"), exception.getMessage());
    assertEquals("a checked one", exception.getCause().getMessage());

  }

  @Test
  @DisplayName("A notification for a process without any workflow service fails guiding")
  public void unknownProcessFailsGuiding() {

    final var testee = registry(NoticingService.class, NoticingService::new, new TransactionRunnerStub());

    final var exception = assertThrows(
        IllegalStateException.class,
        () -> testee
            .workflowEnded(
                MODULE, "OtherProcess", context("4715", WorkflowEnd.Kind.COMPLETED, null, false)));

    assertTrue(exception.getMessage().contains("OtherProcess"));
    assertNull(persistence.aggregates.get("4715"));

  }

  @Test
  @DisplayName("The id of the workflow which only the adapter told the log is there while the end is reported")
  public void theLogKeepsTheIdWhichOnlyTheAdapterKnows() {

    final var service = new ReadsTheLogContextService();
    final var registry = registry(ReadsTheLogContextService.class, () -> service, new TransactionRunnerStub());
    storeAggregate("e-log");
    // the adapter names no workflow to the core on purpose, but it knows the id
    final var end = context("e-log", WorkflowEnd.Kind.COMPLETED, null, true, "test-adapter");
    assertNull(end.getWorkflowId());

    try (var ofTheAdapter = DeliveryLogContext
        .ofEnd(MODULE, PROCESS, end)
        .with(LogContext.WORKFLOW_ID, "instance-1")) {
      registry.workflowEnded(MODULE, PROCESS, end);
    }

    assertEquals("instance-1", service.workflowIdInTheLog);

  }

  @Test
  @DisplayName("The method can make a call once, and the key is about this end")
  public void theMethodHasAKey() {

    final var service = new KeyNamingService();
    storeAggregate("4711");

    registry(KeyNamingService.class, () -> service, new TransactionRunnerStub())
        .workflowEnded(MODULE, PROCESS, context("4711", WorkflowEnd.Kind.COMPLETED, "Event_Done", false));

    assertEquals("vanillabp|workflow-end|test-module|TestProcess|4711||mail", service.key);

  }

}
