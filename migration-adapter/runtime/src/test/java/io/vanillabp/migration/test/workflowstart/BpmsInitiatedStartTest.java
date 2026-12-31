package io.vanillabp.migration.test.workflowstart;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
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
import io.vanillabp.integration.adapter.spi.WorkflowAwareness;
import io.vanillabp.integration.adapter.spi.workflowstart.BpmsInitiatedStartContext;
import io.vanillabp.integration.adapter.spi.workflowstart.BpmsInitiatedStartSpec;
import io.vanillabp.integration.adapter.spi.workflowstart.CallingWorkflow;
import io.vanillabp.integration.spi.AggregatePersistenceAware;
import io.vanillabp.integration.spi.IdempotentCalls;
import io.vanillabp.integration.spi.TransactionRunner;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.spi.service.BpmsStartTrigger;
import io.vanillabp.spi.service.TaskParam;
import io.vanillabp.spi.service.WorkflowStartedByBpms;

/**
 * Unit tests of what a workflow needs which the BPMS starts itself. The application builds
 * the workflow aggregate and hands it over, and VanillaBP saves it. A process which the BPMS
 * can start without such a method does not let the application boot.
 */
@ExtendWith(SuppressOutputExtension.class)
public class BpmsInitiatedStartTest {

  private static final String MODULE = "test-module";

  private static final String PROCESS = "TestProcess";

  private static final String TIMER_EVENT = "DailyTimer";

  private static final String NONE_EVENT = "StartEvent_1";

  public static class Aggregate {

    String id;

    String region;

    int amount;

    public String getId() {
      return id;
    }

    public void setId(
        final String id) {
      this.id = id;
    }

    public String getRegion() {
      return region;
    }

    public void setRegion(
        final String region) {
      this.region = region;
    }

    public int getAmount() {
      return amount;
    }

    public void setAmount(
        final int amount) {
      this.amount = amount;
    }

  }

  /** An aggregate whose ID the persistence layer assigns while saving. */
  public static class GeneratedIdAggregate {

    Long id;

    public Long getId() {
      return id;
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

  static class InMemoryPersistence<A> implements AggregatePersistenceAware<A> {

    final Map<Object, A> aggregates = new HashMap<>();

    private final Class<A> aggregateClass;

    private final Class<?> idType;

    private final java.util.function.Function<A, Object> idOf;

    private final java.util.function.BiConsumer<A, Object> assignId;

    private final AtomicLong sequence = new AtomicLong();

    InMemoryPersistence(
        final Class<A> aggregateClass,
        final Class<?> idType,
        final java.util.function.Function<A, Object> idOf,
        final java.util.function.BiConsumer<A, Object> assignId) {
      this.aggregateClass = aggregateClass;
      this.idType = idType;
      this.idOf = idOf;
      this.assignId = assignId;
    }

    @Override
    public Class<A> getAggregateClass() {
      return aggregateClass;
    }

    @Override
    public String getAggregateIdName() {
      return "id";
    }

    @Override
    public Class<?> getAggregateIdType() {
      return idType;
    }

    @Override
    public Object getAggregateId(
        final A aggregate) {
      return idOf.apply(aggregate);
    }

    @Override
    public A save(
        final A aggregate) {
      if (idOf.apply(aggregate) == null) {
        assignId.accept(aggregate, sequence.incrementAndGet());
      }
      aggregates.put(idOf.apply(aggregate), aggregate);
      return aggregate;
    }

    @Override
    public A loadById(
        final Object aggregateId) {
      return aggregates.get(aggregateId);
    }

  }

  /** A workflow service without any method for a start the BPMS fires itself. */
  static class SimpleService {

  }

  static class BuildingService {

    @WorkflowStartedByBpms(id = TIMER_EVENT)
    public Aggregate build(
        final BpmsStartTrigger trigger) {

      final var aggregate = new Aggregate();
      // an id which the application chooses itself, stable across a repeated delivery
      aggregate.setId("settlement-"
          + trigger.startEventId());
      aggregate.setRegion("built by "
          + trigger.kind());
      return aggregate;

    }

  }

  /**
   * Builds keys, and nothing else. That needs no store.
   */
  private static final IdempotentCalls CALLS = new StoredIdempotentCalls(null, new IdempotencyProperties(), false, () -> null);

  static class KeyNamingService {

    @WorkflowStartedByBpms(id = TIMER_EVENT)
    public Aggregate build() {

      CALLS.keyOf("mail");
      return new Aggregate();

    }

  }

  /** Builds from the trigger and from what the model set, as a real one does. */
  static class SignalService {

    BpmsStartTrigger seenTrigger;

    @WorkflowStartedByBpms
    public Aggregate build(
        final BpmsStartTrigger trigger,
        @TaskParam("region") final String region) {

      seenTrigger = trigger;
      final var aggregate = new Aggregate();
      aggregate.setId("signal-"
          + region);
      aggregate.setRegion(region.toUpperCase());
      return aggregate;

    }

  }

  /** Leaves the id to the persistence layer. A generated id looks like this. */
  static class GeneratedIdService {

    @WorkflowStartedByBpms
    public GeneratedIdAggregate build() {

      return new GeneratedIdAggregate();

    }

  }

  static class FailingService {

    @WorkflowStartedByBpms
    public Aggregate fail() {

      throw new IllegalStateException("no aggregate today");

    }

  }

  static class CheckedExceptionService {

    @WorkflowStartedByBpms
    public Aggregate fail() throws Exception {

      throw new Exception("a checked one");

    }

  }

  static class NullReturningService {

    @WorkflowStartedByBpms
    public Aggregate build() {

      return null;

    }

  }

  static class OldStartEventService {

    @WorkflowStartedByBpms(id = "OldStart")
    public Aggregate keptForTheOldModel() {

      return new Aggregate();

    }

  }

  static class OldStartEventOfAVersionNobodyHoldsService {

    @WorkflowStartedByBpms(id = "OldStart", version = "99")
    public Aggregate keptForNothing() {

      return new Aggregate();

    }

    /**
     * Serves whatever the deployed model brings. So the check about a start event without
     * a method stays quiet, and the test reads the one about the kept method. It leaves out
     * version 99, because a method without an id next to one with an id must not serve the
     * same version.
     */
    @WorkflowStartedByBpms(version = "<99")
    public Aggregate buildsWhateverStarts() {

      return new Aggregate();

    }

  }

  static class TwoMethodsForOneStartEventService {

    @WorkflowStartedByBpms(id = TIMER_EVENT)
    public Aggregate first() {

      return new Aggregate();

    }

    @WorkflowStartedByBpms(id = TIMER_EVENT)
    public Aggregate second() {

      return new Aggregate();

    }

  }

  /**
   * One method names the timer, the other serves every start event. Both match the timer,
   * and nothing says which of the two should build the aggregate.
   */
  static class NamedAndGeneralMethodService {

    @WorkflowStartedByBpms(id = TIMER_EVENT)
    public Aggregate forTheTimer() {

      return new Aggregate();

    }

    @WorkflowStartedByBpms
    public Aggregate forEveryStartEvent() {

      return new Aggregate();

    }

  }

  /**
   * The same pair, but each method serves its own versions of the process. A start of any
   * version then finds exactly one method.
   */
  static class NamedAndGeneralMethodOfOtherVersionsService {

    @WorkflowStartedByBpms(id = TIMER_EVENT, version = "1")
    public Aggregate forTheTimerOfVersionOne() {

      return new Aggregate();

    }

    @WorkflowStartedByBpms(version = ">1")
    public Aggregate forEveryStartEventOfLaterVersions() {

      return new Aggregate();

    }

  }

  static class VoidService {

    @WorkflowStartedByBpms
    public void build(
        final BpmsStartTrigger trigger) {

    }

  }

  static class WrongReturnTypeService {

    @WorkflowStartedByBpms
    public String build() {

      return "nope";

    }

  }

  static class UnbindableParameterService {

    @WorkflowStartedByBpms
    public Aggregate build(
        final StringBuilder somethingElse) {

      return new Aggregate();

    }

  }

  private <A> MigrationProcessService<A> processService(
      final AggregatePersistenceAware<A> persistence,
      final Class<A> aggregateClass) {

    final var properties = MigrationAdapterProperties
        .builder()
        .adapters(Map.of("test-adapter", AdapterConfigProperties.ofType("dummy")))
        .prioritizedAdapters(List.of("test-adapter"))
        .build();
    properties.validateAndLink();
    final var adapterProcessService = new MigratableProcessService<A>() {

      @Override
      public String getAdapterId() {
        return "test-adapter";
      }

      @Override
      public java.util.Map<io.vanillabp.integration.spi.PhaseOperation, io.vanillabp.integration.adapter.spi.PhaseOperationHandler<A>> phaseOperations() {
        return io.vanillabp.migration.test.TestPhaseOperations.doingNothing();
      }

      @Override
      public WorkflowAwareness awarenessOfTask(
          final io.vanillabp.integration.adapter.spi.WorkflowScope scope,
          final Object workflowAggregateId,
          final String taskId) {
        return WorkflowAwareness.UNKNOWN_TO_BPMS;
      }

      @Override
      public WorkflowAwareness awarenessOfWorkflow(
          final io.vanillabp.integration.adapter.spi.WorkflowScope scope,
          final io.vanillabp.integration.spi.AggregatePersistenceAware<A> aggregatePersistence,
          final Object workflowAggregateId) {
        return WorkflowAwareness.UNKNOWN_TO_BPMS;
      }

      @Override
      public WorkflowAwareness awarenessOfUserTask(
          final io.vanillabp.integration.adapter.spi.WorkflowScope scope,
          final Object workflowAggregateId,
          final String taskId) {
        return WorkflowAwareness.UNKNOWN_TO_BPMS;
      }

    };
    return MigrationProcessService
        .forBpmnProcess(MODULE, PROCESS, aggregateClass)
        .properties(properties)
        .aggregatePersistence(persistence)
        .processServices(List.of(adapterProcessService))
        .build();

  }

  private InMemoryPersistence<Aggregate> stringIdPersistence() {

    return new InMemoryPersistence<>(
        Aggregate.class, String.class, aggregate -> aggregate.id, (
            aggregate,
            id) -> aggregate.id = String.valueOf(id));

  }

  private InMemoryPersistence<GeneratedIdAggregate> generatedIdPersistence() {

    return new InMemoryPersistence<>(
        GeneratedIdAggregate.class, Long.class, aggregate -> aggregate.id, (
            aggregate,
            id) -> aggregate.id = Long.valueOf(String.valueOf(id)));

  }

  private WorkflowTaskRegistry registry(
      final TransactionRunner transactionRunner) {

    return new WorkflowTaskRegistry(transactionRunner);

  }

  private BpmsInitiatedStartContext context(
      final BpmsStartTrigger.Kind kind,
      final String startEventId,
      final Map<String, Object> variables) {

    return context(kind, startEventId, variables, null);

  }

  /**
   * A notification of a BPMS which keeps a business key, as Camunda 7 reports one. The key
   * is the name by which that workflow already goes.
   */
  private BpmsInitiatedStartContext context(
      final BpmsStartTrigger.Kind kind,
      final String startEventId,
      final Map<String, Object> variables,
      final String businessKey) {

    return new BpmsInitiatedStartContext() {

      @Override
      public String getBusinessKey() {
        return businessKey;
      }

      @Override
      public String getNativeInstanceId() {
        return "instance-1";
      }

      @Override
      public String getStartEventId() {
        return startEventId;
      }

      @Override
      public BpmsStartTrigger.Kind getKind() {
        return kind;
      }

      @Override
      public String getSignalName() {
        return kind == BpmsStartTrigger.Kind.SIGNAL
            ? "OrderReceived"
            : null;
      }

      @Override
      public Map<String, Object> getVariables() {
        return variables;
      }

    };

  }

  @Test
  @DisplayName("The aggregate the application returns is what the workflow gets")
  public void theApplicationsAggregateIsSaved() {

    final var persistence = stringIdPersistence();
    final var transactionRunner = new TransactionRunnerStub();
    final var testee = registry(transactionRunner);
    testee
        .registerWorkflowService(
            MODULE, PROCESS, BuildingService.class, BuildingService::new, type -> null, processService(
                persistence, Aggregate.class));
    testee
        .validateBpmsInitiatedStarts(
            MODULE,
            PROCESS,
            List.of(BpmsInitiatedStartSpec.of(TIMER_EVENT, BpmsStartTrigger.Kind.TIMER)));

    final var result = testee
        .startWorkflowByBpms(
            MODULE, PROCESS, context(BpmsStartTrigger.Kind.TIMER, TIMER_EVENT, Map.of()));

    assertTrue(result.created());
    assertEquals("settlement-"
        + TIMER_EVENT, result.workflowAggregateId());
    assertEquals("id", result.workflowAggregateIdName());
    // a remote BPMS needs the ID variable to address the workflow later
    assertEquals(result.workflowAggregateId(), result.variables().get("id"));
    assertEquals("built by TIMER", persistence.aggregates.get(result.workflowAggregateId()).getRegion());
    // a new transaction, because the notification did not ask to join one
    assertTrue(transactionRunner.requireNewUsed);

  }

  @Test
  @DisplayName("The method sees the trigger and the variables the model set")
  public void theMethodSeesTriggerAndVariables() {

    final var persistence = stringIdPersistence();
    final var service = new SignalService();
    final var testee = registry(new TransactionRunnerStub());
    testee
        .registerWorkflowService(
            MODULE, PROCESS, SignalService.class, () -> service, type -> null, processService(
                persistence, Aggregate.class));

    final var result = testee
        .startWorkflowByBpms(
            MODULE,
            PROCESS,
            context(BpmsStartTrigger.Kind.SIGNAL, "SignalStart", Map.of("region", "north")));

    assertEquals("signal-north", result.workflowAggregateId());
    assertEquals("NORTH", persistence.aggregates.get(result.workflowAggregateId()).getRegion());
    assertEquals(BpmsStartTrigger.Kind.SIGNAL, service.seenTrigger.kind());
    assertEquals("OrderReceived", service.seenTrigger.signalName());
    assertEquals("SignalStart", service.seenTrigger.startEventId());

  }

  @Test
  @DisplayName("An id the application chooses itself makes a repeated notification harmless")
  public void repeatedNotificationCreatesNothingTwice() {

    final var persistence = stringIdPersistence();
    final var testee = registry(new TransactionRunnerStub());
    testee
        .registerWorkflowService(
            MODULE, PROCESS, BuildingService.class, BuildingService::new, type -> null, processService(
                persistence, Aggregate.class));

    final var first = testee
        .startWorkflowByBpms(
            MODULE, PROCESS, context(BpmsStartTrigger.Kind.TIMER, TIMER_EVENT, Map.of()));
    // business data written after the start must survive a repeated notification
    persistence.aggregates.get(first.workflowAggregateId()).setRegion("changed meanwhile");

    final var second = testee
        .startWorkflowByBpms(
            MODULE, PROCESS, context(BpmsStartTrigger.Kind.TIMER, TIMER_EVENT, Map.of()));

    assertFalse(second.created());
    assertEquals(first.workflowAggregateId(), second.workflowAggregateId());
    assertEquals(1, persistence.aggregates.size());
    assertEquals("changed meanwhile", persistence.aggregates.get(second.workflowAggregateId()).getRegion());

  }

  @Test
  @DisplayName("An aggregate without an id gets the one the persistence layer assigns")
  public void generatedIdIsTakenFromThePersistence() {

    final var persistence = generatedIdPersistence();
    final var testee = registry(new TransactionRunnerStub());
    testee
        .registerWorkflowService(
            MODULE, PROCESS, GeneratedIdService.class, GeneratedIdService::new, type -> null, processService(
                persistence, GeneratedIdAggregate.class));

    final var result = testee
        .startWorkflowByBpms(
            MODULE, PROCESS, context(BpmsStartTrigger.Kind.SIGNAL, "SignalStart", Map.of()));

    assertTrue(result.created());
    assertEquals("1", result.workflowAggregateId());
    assertEquals(1, persistence.aggregates.size());

  }

  @Test
  @DisplayName("A process the BPMS can start without such a method does not let the application boot")
  public void aStartEventWithoutAMethodFailsTheBoot() {

    final var testee = registry(new TransactionRunnerStub());
    testee
        .registerWorkflowService(
            MODULE, PROCESS, SimpleService.class, SimpleService::new, type -> null, processService(
                stringIdPersistence(), Aggregate.class));

    final var exception = assertThrows(
        IllegalStateException.class,
        () -> testee
            .validateBpmsInitiatedStarts(
                MODULE,
                PROCESS,
                List.of(BpmsInitiatedStartSpec.of(TIMER_EVENT, BpmsStartTrigger.Kind.TIMER))));

    final var message = exception.getMessage();
    assertTrue(message.contains(PROCESS), message);
    assertTrue(message.contains(MODULE), message);
    assertTrue(message.contains(TIMER_EVENT), message);
    // the message hands out the method to write, so it can be copied out of the log
    assertTrue(message.contains("@WorkflowStartedByBpms(id = \"%s\")".formatted(TIMER_EVENT)), message);
    assertTrue(message.contains("BpmsStartTrigger"), message);

  }

  @Test
  @DisplayName("One start event of two without a method is enough to end the boot")
  public void oneUnservedStartEventIsEnough() {

    final var testee = registry(new TransactionRunnerStub());
    testee
        .registerWorkflowService(
            MODULE, PROCESS, BuildingService.class, BuildingService::new, type -> null, processService(
                stringIdPersistence(), Aggregate.class));

    final var exception = assertThrows(
        IllegalStateException.class,
        () -> testee
            .validateBpmsInitiatedStarts(
                MODULE,
                PROCESS,
                List.of(
                    BpmsInitiatedStartSpec.of(TIMER_EVENT, BpmsStartTrigger.Kind.TIMER),
                    new BpmsInitiatedStartSpec(
                        "SignalStart", BpmsStartTrigger.Kind.SIGNAL, "OrderReceived"))));

    final var message = exception.getMessage();
    assertTrue(message.contains("SignalStart"), message);
    assertTrue(message.contains("OrderReceived"), message);

  }

  @Test
  @DisplayName("A method serving every start event covers all of them")
  public void aMethodWithoutAnIdCoversEveryStartEvent() {

    final var testee = registry(new TransactionRunnerStub());
    testee
        .registerWorkflowService(
            MODULE, PROCESS, SignalService.class, SignalService::new, type -> null, processService(
                stringIdPersistence(), Aggregate.class));

    assertDoesNotThrow(
        () -> testee
            .validateBpmsInitiatedStarts(
                MODULE,
                PROCESS,
                List.of(
                    BpmsInitiatedStartSpec.of(TIMER_EVENT, BpmsStartTrigger.Kind.TIMER),
                    BpmsInitiatedStartSpec.of("SignalStart", BpmsStartTrigger.Kind.SIGNAL))));

  }

  @Test
  @DisplayName("A method kept for a declared-only id is judged by the versions the BPMS holds")
  public void aMethodKeptForADeclaredOnlyIdIsExempt() {

    final var testee = registry(new TransactionRunnerStub());
    // registered, but validateTaskWiring never runs for this id. Nothing was deployed under
    // it. From in here, declaring the old id of a renamed process looks like that
    testee
        .registerWorkflowService(
            MODULE, PROCESS, OldStartEventService.class, OldStartEventService::new, type -> null, processService(
                stringIdPersistence(), Aggregate.class));
    testee.registerProcessVersions("test-adapter", MODULE, PROCESS, catalogHolding("1"));

    // the deployed model (in the shape of some other generation) does not carry the start
    // event of the method. It must not be what the method is judged by, because the BPMS
    // holds a version which does
    assertDoesNotThrow(
        () -> testee
            .validateBpmsInitiatedStarts(
                MODULE,
                PROCESS,
                List.of(BpmsInitiatedStartSpec.of("OldStart", BpmsStartTrigger.Kind.TIMER))));

  }

  @Test
  @DisplayName("A method of a declared-only id serving NO held version is still reported")
  public void aMethodServingNoHeldVersionOfADeclaredOnlyIdIsReported() {

    final var testee = registry(new TransactionRunnerStub());
    testee
        .registerWorkflowService(
            MODULE,
            PROCESS,
            OldStartEventOfAVersionNobodyHoldsService.class,
            OldStartEventOfAVersionNobodyHoldsService::new,
            type -> null,
            processService(stringIdPersistence(), Aggregate.class));
    testee.registerProcessVersions("test-adapter", MODULE, PROCESS, catalogHolding("1"));

    final var failure = assertThrows(
        IllegalStateException.class,
        () -> testee
            .validateBpmsInitiatedStarts(
                MODULE,
                PROCESS,
                List.of(BpmsInitiatedStartSpec.of("SomeOtherStart", BpmsStartTrigger.Kind.TIMER))));
    assertTrue(failure.getMessage().contains("OldStart"), failure.getMessage());

  }

  /**
   * A catalog which answers that the BPMS holds exactly the given versions.
   */
  private static io.vanillabp.integration.adapter.spi.version.ProcessVersionCatalog catalogHolding(
      final String... versions) {

    return new io.vanillabp.integration.adapter.spi.version.ProcessVersionCatalog() {

      @Override
      public List<io.vanillabp.integration.adapter.spi.version.DeployedProcessVersion> deployedVersionsOf(
          final String workflowModuleId,
          final String bpmnProcessId) {

        return java.util.Arrays
            .stream(versions)
            .map(version -> io.vanillabp.integration.adapter.spi.version.DeployedProcessVersion.of(version, null))
            .toList();

      }

      @Override
      public io.vanillabp.integration.adapter.spi.version.DeployedProcessVersion resolveVersion(
          final String workflowModuleId,
          final String bpmnProcessId,
          final String versionOrVersionTag) {

        return deployedVersionsOf(workflowModuleId, bpmnProcessId)
            .stream()
            .filter(version -> version.version().equals(versionOrVersionTag))
            .findFirst()
            .orElse(null);

      }

    };

  }

  @Test
  @DisplayName("A failing method fails the start - the BPMS retries, no aggregate is left behind")
  public void failingMethodFailsTheStart() {

    final var persistence = stringIdPersistence();
    final var testee = registry(new TransactionRunnerStub());
    testee
        .registerWorkflowService(
            MODULE, PROCESS, FailingService.class, FailingService::new, type -> null, processService(
                persistence, Aggregate.class));

    final var exception = assertThrows(
        IllegalStateException.class,
        () -> testee
            .startWorkflowByBpms(
                MODULE, PROCESS, context(BpmsStartTrigger.Kind.TIMER, TIMER_EVENT, Map.of())));

    assertEquals("no aggregate today", exception.getMessage());
    // the transaction stub passes the failure on instead of committing, so nothing was
    // saved
    assertTrue(persistence.aggregates.isEmpty());

  }

  @Test
  @DisplayName("A checked exception of the application is reported naming the method which threw it")
  public void aCheckedExceptionIsReportedNamingTheMethod() {

    final var persistence = stringIdPersistence();
    final var testee = registry(new TransactionRunnerStub());
    testee
        .registerWorkflowService(
            MODULE, PROCESS, CheckedExceptionService.class, CheckedExceptionService::new, type -> null,
            processService(persistence, Aggregate.class));

    final var exception = assertThrows(
        IllegalStateException.class,
        () -> testee
            .startWorkflowByBpms(
                MODULE, PROCESS, context(BpmsStartTrigger.Kind.TIMER, TIMER_EVENT, Map.of())));

    // reflection hands a checked exception over wrapped, and the wrapper says nothing about
    // where it came from. The developer needs the name of the method
    assertTrue(exception.getMessage().contains(CheckedExceptionService.class.getName()), exception.getMessage());
    assertTrue(exception.getMessage().contains("checked exception"), exception.getMessage());
    assertEquals("a checked one", exception.getCause().getMessage());
    assertTrue(persistence.aggregates.isEmpty());

  }

  @Test
  @DisplayName("A method for a process no adapter reported a start event of fails the boot")
  public void methodWithoutSuchStartEventFailsTheBoot() {

    final var testee = registry(new TransactionRunnerStub());
    testee
        .registerWorkflowService(
            MODULE, PROCESS, SignalService.class, SignalService::new, type -> null, processService(
                stringIdPersistence(), Aggregate.class));

    final var exception = assertThrows(
        IllegalStateException.class,
        () -> testee.validateBpmsInitiatedStarts(MODULE, PROCESS, List.of()));

    assertTrue(exception.getMessage().contains(SignalService.class.getName()));
    assertTrue(exception.getMessage().contains(PROCESS));
    assertTrue(exception.getMessage().contains("no adapter reported a start event"), exception.getMessage());
    assertTrue(exception.getMessage().contains("event subprocess"), exception.getMessage());

  }

  @Test
  @DisplayName("A method naming a start event the process does not have fails the boot")
  public void methodNamingAnUnknownStartEventFailsTheBoot() {

    final var testee = registry(new TransactionRunnerStub());
    testee
        .registerWorkflowService(
            MODULE, PROCESS, BuildingService.class, BuildingService::new, type -> null, processService(
                stringIdPersistence(), Aggregate.class));

    final var exception = assertThrows(
        IllegalStateException.class,
        () -> testee
            .validateBpmsInitiatedStarts(
                MODULE,
                PROCESS,
                List.of(BpmsInitiatedStartSpec.of("AnotherTimer", BpmsStartTrigger.Kind.TIMER))));

    assertTrue(exception.getMessage().contains("AnotherTimer"), exception.getMessage());

  }

  @Test
  @DisplayName("A method returning null fails naming the workflow it left without an aggregate")
  public void nullReturningMethodFailsGuiding() {

    final var persistence = stringIdPersistence();
    final var testee = registry(new TransactionRunnerStub());
    testee
        .registerWorkflowService(
            MODULE, PROCESS, NullReturningService.class, NullReturningService::new, type -> null, processService(
                persistence, Aggregate.class));

    final var exception = assertThrows(
        IllegalStateException.class,
        () -> testee
            .startWorkflowByBpms(
                MODULE, PROCESS, context(BpmsStartTrigger.Kind.TIMER, TIMER_EVENT, Map.of())));

    assertTrue(exception.getMessage().contains(NullReturningService.class.getName()));
    assertTrue(exception.getMessage().contains(PROCESS));
    assertTrue(persistence.aggregates.isEmpty());

  }

  @Test
  @DisplayName("Two methods serving the same start event are ambiguous and fail at startup")
  public void twoMethodsForOneStartEventFail() {

    final var testee = registry(new TransactionRunnerStub());

    final var exception = assertThrows(
        IllegalStateException.class,
        () -> testee
            .registerWorkflowService(
                MODULE,
                PROCESS,
                TwoMethodsForOneStartEventService.class,
                TwoMethodsForOneStartEventService::new,
                type -> null,
                processService(stringIdPersistence(), Aggregate.class)));

    assertTrue(exception.getMessage().contains(TIMER_EVENT));
    assertTrue(exception.getMessage().contains(TwoMethodsForOneStartEventService.class.getName()));

  }

  @Test
  @DisplayName("A method naming a start event next to one serving every start event fails at startup")
  public void aNamedAndAGeneralMethodFail() {

    final var testee = registry(new TransactionRunnerStub());

    final var exception = assertThrows(
        IllegalStateException.class,
        () -> testee
            .registerWorkflowService(
                MODULE,
                PROCESS,
                NamedAndGeneralMethodService.class,
                NamedAndGeneralMethodService::new,
                type -> null,
                processService(stringIdPersistence(), Aggregate.class)));

    // the message names both methods, the start event and the ways out
    final var message = exception.getMessage();
    assertTrue(message.contains(NamedAndGeneralMethodService.class.getName()
        + "#forTheTimer"), message);
    assertTrue(message.contains(NamedAndGeneralMethodService.class.getName()
        + "#forEveryStartEvent"), message);
    assertTrue(message.contains("start event '%s'".formatted(TIMER_EVENT)), message);
    assertTrue(message.contains("@WorkflowStartedByBpms(id = ...)"), message);

  }

  @Test
  @DisplayName("A named and a general method of versions which do not overlap are fine")
  public void aNamedAndAGeneralMethodOfOtherVersionsAreFine() {

    final var testee = registry(new TransactionRunnerStub());

    assertDoesNotThrow(() -> testee
        .registerWorkflowService(
            MODULE,
            PROCESS,
            NamedAndGeneralMethodOfOtherVersionsService.class,
            NamedAndGeneralMethodOfOtherVersionsService::new,
            type -> null,
            processService(stringIdPersistence(), Aggregate.class)));

  }

  @Test
  @DisplayName("A void method fails at startup, because nothing would build the aggregate")
  public void aVoidMethodFailsAtStartup() {

    final var testee = registry(new TransactionRunnerStub());

    final var exception = assertThrows(
        IllegalStateException.class,
        () -> testee
            .registerWorkflowService(
                MODULE,
                PROCESS,
                VoidService.class,
                VoidService::new,
                type -> null,
                processService(stringIdPersistence(), Aggregate.class)));

    assertTrue(exception.getMessage().contains(Aggregate.class.getName()), exception.getMessage());
    assertTrue(exception.getMessage().contains("has to return it"), exception.getMessage());

  }

  @Test
  @DisplayName("A method returning something else than the aggregate fails at startup")
  public void wrongReturnTypeFailsAtStartup() {

    final var testee = registry(new TransactionRunnerStub());

    final var exception = assertThrows(
        IllegalStateException.class,
        () -> testee
            .registerWorkflowService(
                MODULE,
                PROCESS,
                WrongReturnTypeService.class,
                WrongReturnTypeService::new,
                type -> null,
                processService(stringIdPersistence(), Aggregate.class)));

    assertTrue(exception.getMessage().contains(Aggregate.class.getName()));
    assertTrue(exception.getMessage().contains("java.lang.String"));

  }

  @Test
  @DisplayName("A parameter which is neither the trigger nor a variable fails at startup")
  public void unbindableParameterFailsAtStartup() {

    final var testee = registry(new TransactionRunnerStub());

    final var exception = assertThrows(
        IllegalStateException.class,
        () -> testee
            .registerWorkflowService(
                MODULE,
                PROCESS,
                UnbindableParameterService.class,
                UnbindableParameterService::new,
                type -> null,
                processService(stringIdPersistence(), Aggregate.class)));

    assertTrue(exception.getMessage().contains("@TaskParam"));
    assertTrue(exception.getMessage().contains(BpmsStartTrigger.class.getName()));

  }


  // --- what a start means is read from the state of the workflow, see decision 69 in the
  // repository's DECISIONS.md

  @Test
  @DisplayName("A workflow the BPMS already names and which has its aggregate is left alone")
  public void aWorkflowTheBpmsAlreadyNamesIsLeftAlone() {

    final var persistence = stringIdPersistence();
    final var started = new Aggregate();
    started.setId("named-by-the-application");
    started.setRegion("set while starting");
    persistence.save(started);

    final var service = new SignalService();
    final var testee = registry(new TransactionRunnerStub());
    testee
        .registerWorkflowService(
            MODULE, PROCESS, SignalService.class, () -> service, type -> null, processService(
                persistence, Aggregate.class));

    final var result = testee
        .startWorkflowByBpms(
            MODULE,
            PROCESS,
            context(BpmsStartTrigger.Kind.NONE, NONE_EVENT, Map.of(), "named-by-the-application"));

    assertFalse(result.created());
    assertEquals("named-by-the-application", result.workflowAggregateId());
    // the method never ran, because the application started this workflow
    assertNull(service.seenTrigger);
    assertEquals("set while starting", persistence.aggregates.get("named-by-the-application").getRegion());
    assertEquals(1, persistence.aggregates.size());

  }

  @Test
  @DisplayName("A name the BPMS holds which no workflow aggregate carries is refused")
  public void aNameNoWorkflowAggregateCarriesIsRefused() {

    final var persistence = stringIdPersistence();
    final var testee = registry(new TransactionRunnerStub());
    testee
        .registerWorkflowService(
            MODULE, PROCESS, SignalService.class, SignalService::new, type -> null, processService(
                persistence, Aggregate.class));

    final var exception = assertThrows(
        IllegalStateException.class,
        () -> testee
            .startWorkflowByBpms(
                MODULE,
                PROCESS,
                context(BpmsStartTrigger.Kind.NONE, NONE_EVENT, Map.of(), "somebody-elses-key")));

    assertEquals(
        "The start of BPMN process 'TestProcess' of workflow module 'test-module' at start event "
            + "'StartEvent_1' is refused: the BPMS knows this workflow as 'somebody-elses-key' (its "
            + "business key) and no workflow aggregate of class '"
            + Aggregate.class.getName()
            + "' carries that id (workflow 'instance-1' in the BPMS). VanillaBP names a workflow and "
            + "nobody else: the id of a workflow is the id of its workflow aggregate, and the "
            + "application gives it in a @WorkflowStartedByBpms method. Either start this workflow "
            + "through ProcessService, which writes that id into the BPMS, or start it without a name "
            + "of your own and let that method name it. Refusing is all VanillaBP does here - what "
            + "follows is what this BPMS does with any failing handler.",
        exception.getMessage());
    assertTrue(persistence.aggregates.isEmpty());

  }

  @Test
  @DisplayName("Where the BPMS keeps no business key, the id variable is the name it holds")
  public void theIdVariableIsTheNameWhereThereIsNoBusinessKey() {

    final var persistence = stringIdPersistence();
    final var started = new Aggregate();
    started.setId("carried-in-a-variable");
    persistence.save(started);

    final var service = new SignalService();
    final var testee = registry(new TransactionRunnerStub());
    testee
        .registerWorkflowService(
            MODULE, PROCESS, SignalService.class, () -> service, type -> null, processService(
                persistence, Aggregate.class));

    final var result = testee
        .startWorkflowByBpms(
            MODULE,
            PROCESS,
            context(
                BpmsStartTrigger.Kind.NONE, NONE_EVENT, Map.of("id", "carried-in-a-variable")));

    assertFalse(result.created());
    assertEquals("carried-in-a-variable", result.workflowAggregateId());
    assertNull(service.seenTrigger);

  }

  @Test
  @DisplayName("A name held in the id variable which nothing carries is refused naming that variable")
  public void aNameInTheIdVariableWhichNothingCarriesIsRefused() {

    final var testee = registry(new TransactionRunnerStub());
    testee
        .registerWorkflowService(
            MODULE, PROCESS, SignalService.class, SignalService::new, type -> null, processService(
                stringIdPersistence(), Aggregate.class));

    final var exception = assertThrows(
        IllegalStateException.class,
        () -> testee
            .startWorkflowByBpms(
                MODULE,
                PROCESS,
                context(BpmsStartTrigger.Kind.NONE, NONE_EVENT, Map.of("id", "nothing-carries-this"))));

    assertTrue(
        exception.getMessage().contains("as 'nothing-carries-this' (the process variable 'id')"),
        exception.getMessage());

  }

  /** The caller's process, which works on another workflow aggregate. */
  private static final String CALLER_PROCESS = "CallerProcess";

  /** The start of the called process, with the caller's id handed over as a variable. */
  private BpmsInitiatedStartContext calledWithTheIdOfItsCaller(
      final String idOfTheCaller,
      final CallingWorkflow caller) {

    final var plain = context(BpmsStartTrigger.Kind.NONE, NONE_EVENT, Map.of("id", idOfTheCaller, "region", "north"));
    return new BpmsInitiatedStartContext() {

      @Override
      public String getStartEventId() {
        return plain.getStartEventId();
      }

      @Override
      public BpmsStartTrigger.Kind getKind() {
        return plain.getKind();
      }

      @Override
      public Map<String, Object> getVariables() {
        return plain.getVariables();
      }

      @Override
      public CallingWorkflow getCallingWorkflow() {
        return caller;
      }

    };

  }

  /**
   * The called process builds its aggregate with {@link SignalService}, and the caller has a
   * workflow service of its own with numbers as ids.
   */
  private WorkflowTaskRegistry aCallerAndACalledProcess(
      final InMemoryPersistence<Aggregate> ofTheCalled,
      final InMemoryPersistence<GeneratedIdAggregate> ofTheCaller) {

    final var testee = registry(new TransactionRunnerStub());
    testee
        .registerWorkflowService(
            MODULE, PROCESS, SignalService.class, SignalService::new, type -> null, processService(
                ofTheCalled, Aggregate.class));
    testee
        .registerWorkflowService(
            MODULE, CALLER_PROCESS, SimpleService.class, SimpleService::new, type -> null, processService(
                ofTheCaller, GeneratedIdAggregate.class));
    return testee;

  }

  @Test
  @DisplayName("The id of a caller with another aggregate is ignored, also if the adapter does not name the caller")
  public void theIdOfTheCallerIsIgnored() {

    final var ofTheCalled = stringIdPersistence();
    final var ofTheCaller = generatedIdPersistence();
    final var idOfTheCaller = String.valueOf(ofTheCaller.save(new GeneratedIdAggregate()).getId());

    final var result = aCallerAndACalledProcess(ofTheCalled, ofTheCaller)
        .startWorkflowByBpms(MODULE, PROCESS, calledWithTheIdOfItsCaller(idOfTheCaller, null));

    assertTrue(result.created());
    assertEquals("signal-north", result.workflowAggregateId());
    // the adapter writes this back, so the inherited id is gone from the called workflow
    assertEquals("signal-north", result.variables().get("id"));

  }

  @Test
  @DisplayName("An id taken for the one of a caller nobody named is a guess, so a warning says what was made of it")
  public void theGuessIsSaidAloud() {

    final var ofTheCaller = generatedIdPersistence();
    final var idOfTheCaller = String.valueOf(ofTheCaller.save(new GeneratedIdAggregate()).getId());
    final var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory
        .getLogger(
            io.vanillabp.integration.adapter.migration.workflowstart.BpmsInitiatedStartExecution.class);
    final var lines = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
    lines.start();
    logger.addAppender(lines);
    try {
      aCallerAndACalledProcess(stringIdPersistence(), ofTheCaller)
          .startWorkflowByBpms(MODULE, PROCESS, calledWithTheIdOfItsCaller(idOfTheCaller, null));
    } finally {
      logger.detachAppender(lines);
    }

    final var warnings = lines.list
        .stream()
        .filter(line -> line.getLevel() == ch.qos.logback.classic.Level.WARN)
        .map(ch.qos.logback.classic.spi.ILoggingEvent::getFormattedMessage)
        .toList();
    assertEquals(1, warnings.size(), warnings.toString());
    assertTrue(
        warnings.getFirst().contains("started with the id '%s' (the process variable 'id')".formatted(idOfTheCaller)),
        warnings.getFirst());

  }

  @Test
  @DisplayName("A caller VanillaBP does not run may hand on the id of the workflow which called it, and it is ignored")
  public void theIdComesThroughAProcessWithoutAnAggregate() {

    final var ofTheCaller = generatedIdPersistence();
    final var idOfTheFirstWorkflow = String.valueOf(ofTheCaller.save(new GeneratedIdAggregate()).getId());

    final var result = aCallerAndACalledProcess(stringIdPersistence(), ofTheCaller)
        .startWorkflowByBpms(
            MODULE,
            PROCESS,
            calledWithTheIdOfItsCaller(idOfTheFirstWorkflow, new CallingWorkflow("ForeignProcess", null)));

    assertTrue(result.created());
    assertEquals("signal-north", result.workflowAggregateId());

  }

  @Test
  @DisplayName("Where the adapter names a caller with another id, an id nothing in the called process has is refused")
  public void anIdOfNeitherTheCallerNorTheCalledIsRefused() {

    final var ofTheCaller = generatedIdPersistence();
    final var idOfAnotherWorkflow = String.valueOf(ofTheCaller.save(new GeneratedIdAggregate()).getId());
    final var testee = aCallerAndACalledProcess(stringIdPersistence(), ofTheCaller);

    final var exception = assertThrows(
        IllegalStateException.class,
        () -> testee
            .startWorkflowByBpms(
                MODULE,
                PROCESS,
                calledWithTheIdOfItsCaller(idOfAnotherWorkflow, new CallingWorkflow(CALLER_PROCESS, "another"))));

    assertTrue(exception.getMessage().contains("as '%s'".formatted(idOfAnotherWorkflow)), exception.getMessage());

  }

  @Test
  @DisplayName("Where the adapter names the caller, its id is ignored even if an aggregate of the called process has it")
  public void theIdOfTheCallerIsIgnoredAlthoughAnAggregateHasIt() {

    final var ofTheCalled = stringIdPersistence();
    final var ofTheCaller = generatedIdPersistence();
    final var idOfTheCaller = String.valueOf(ofTheCaller.save(new GeneratedIdAggregate()).getId());
    final var unrelated = new Aggregate();
    unrelated.setId(idOfTheCaller);
    ofTheCalled.save(unrelated);

    final var result = aCallerAndACalledProcess(ofTheCalled, ofTheCaller)
        .startWorkflowByBpms(
            MODULE,
            PROCESS,
            calledWithTheIdOfItsCaller(idOfTheCaller, new CallingWorkflow(CALLER_PROCESS, idOfTheCaller)));

    assertTrue(result.created());
    assertEquals("signal-north", result.workflowAggregateId());

  }

  @Test
  @DisplayName("An id the call activity chose is no inherited id, so it names the called workflow")
  public void anIdTheCallActivityChoseCounts() {

    final var ofTheCalled = stringIdPersistence();
    final var prepared = new Aggregate();
    prepared.setId("prepared-by-the-caller");
    ofTheCalled.save(prepared);

    final var result = aCallerAndACalledProcess(ofTheCalled, generatedIdPersistence())
        .startWorkflowByBpms(
            MODULE,
            PROCESS,
            calledWithTheIdOfItsCaller("prepared-by-the-caller", new CallingWorkflow(CALLER_PROCESS, "1")));

    assertFalse(result.created());
    assertEquals("prepared-by-the-caller", result.workflowAggregateId());

  }

  @Test
  @DisplayName("A caller of another workflow module is another business case, although its process has the same id")
  public void aCallerOfAnotherModuleWithTheSameProcessId() {

    final var ofTheCalled = stringIdPersistence();
    final var unrelated = new Aggregate();
    unrelated.setId("7");
    ofTheCalled.save(unrelated);

    // the called process belongs to a module which has a process of the caller's id as well, and
    // that one shares the aggregate with the called process
    final var result = aCallerAndACalledProcess(ofTheCalled, generatedIdPersistence())
        .startWorkflowByBpms(
            MODULE,
            PROCESS,
            calledWithTheIdOfItsCaller("7", new CallingWorkflow("another-module", PROCESS, "7")));

    assertTrue(result.created(), "the id of the caller was taken for the id of the called workflow");
    assertEquals("signal-north", result.workflowAggregateId());

  }

  @Test
  @DisplayName("A caller of the same workflow module on the same aggregate shares its id, also where the module is named")
  public void aCallerOfTheSameModuleIsNamedWithItsModule() {

    final var ofTheCalled = stringIdPersistence();
    final var shared = new Aggregate();
    shared.setId("shared");
    ofTheCalled.save(shared);

    final var result = aCallerAndACalledProcess(ofTheCalled, generatedIdPersistence())
        .startWorkflowByBpms(
            MODULE,
            PROCESS,
            calledWithTheIdOfItsCaller("shared", new CallingWorkflow(MODULE, PROCESS, "shared")));

    assertFalse(result.created());
    assertEquals("shared", result.workflowAggregateId());

  }

  @Test
  @DisplayName("A caller on the same aggregate shares its id with the called process")
  public void aCallerOnTheSameAggregateSharesItsId() {

    final var ofTheCalled = stringIdPersistence();
    final var shared = new Aggregate();
    shared.setId("shared");
    ofTheCalled.save(shared);

    final var result = aCallerAndACalledProcess(ofTheCalled, generatedIdPersistence())
        .startWorkflowByBpms(
            MODULE,
            PROCESS,
            calledWithTheIdOfItsCaller("shared", new CallingWorkflow(PROCESS, "shared")));

    assertFalse(result.created());
    assertEquals("shared", result.workflowAggregateId());

  }

  @Test
  @DisplayName("A persistence which cannot say whether it has the id leaves the refusal as it was")
  public void aPersistenceWhichCannotAnswer() {

    final var ofTheCaller = new InMemoryPersistence<>(
        GeneratedIdAggregate.class, Long.class, GeneratedIdAggregate::getId, (
            aggregate,
            id) -> {
        }) {

      @Override
      public GeneratedIdAggregate loadById(
          final Object aggregateId) {

        throw new IllegalStateException("the database is away");

      }

    };

    final var refusal = assertThrows(
        IllegalStateException.class,
        () -> aCallerAndACalledProcess(stringIdPersistence(), ofTheCaller)
            .startWorkflowByBpms(MODULE, PROCESS, calledWithTheIdOfItsCaller("1", null)));
    assertTrue(refusal.getMessage().contains("as '1' (the process variable 'id')"), refusal.getMessage());

  }

  @Test
  @DisplayName("A second delivery of the same listener job builds no second aggregate")
  public void aSecondDeliveryBuildsNoSecondAggregate() {

    final var persistence = stringIdPersistence();
    final var testee = registry(new TransactionRunnerStub());
    testee
        .registerWorkflowService(
            MODULE, PROCESS, BuildingService.class, BuildingService::new, type -> null, processService(
                persistence, Aggregate.class));

    // the first delivery finds no name, so the application builds and names the workflow
    final var first = testee
        .startWorkflowByBpms(
            MODULE, PROCESS, context(BpmsStartTrigger.Kind.TIMER, TIMER_EVENT, Map.of()));
    assertTrue(first.created());
    persistence.aggregates.get(first.workflowAggregateId()).setRegion("changed meanwhile");

    // the adapter wrote that name into the BPMS before the job was handed out again
    final var second = testee
        .startWorkflowByBpms(
            MODULE,
            PROCESS,
            context(
                BpmsStartTrigger.Kind.TIMER,
                TIMER_EVENT,
                Map.of("id", first.workflowAggregateId())));

    assertFalse(second.created());
    assertEquals(first.workflowAggregateId(), second.workflowAggregateId());
    assertEquals(1, persistence.aggregates.size());
    assertEquals("changed meanwhile", persistence.aggregates.get(second.workflowAggregateId()).getRegion());

  }

  @Test
  @DisplayName("A start nobody builds is refused with the method to write")
  public void aStartNobodyBuildsIsRefusedWithTheMethodToWrite() {

    final var persistence = stringIdPersistence();
    final var testee = registry(new TransactionRunnerStub());
    testee
        .registerWorkflowService(
            MODULE, PROCESS, SimpleService.class, SimpleService::new, type -> null, processService(
                persistence, Aggregate.class));

    final var exception = assertThrows(
        IllegalStateException.class,
        () -> testee
            .startWorkflowByBpms(
                MODULE, PROCESS, context(BpmsStartTrigger.Kind.NONE, NONE_EVENT, Map.of())));

    assertEquals(
        ("The start of BPMN process 'TestProcess' of workflow module 'test-module' at start event "
            + "'StartEvent_1' is refused: this workflow reached the application without VanillaBP "
            + "starting it, and no @WorkflowStartedByBpms method builds a workflow aggregate for it. "
            + "Either start this workflow through ProcessService, or, where it is meant to be started "
            + "past VanillaBP, write the method in the @WorkflowService class of this process:%n%n"
            + "  @WorkflowStartedByBpms(id = \"StartEvent_1\")%n"
            + "  public Aggregate buildAggregate(final BpmsStartTrigger trigger) {%n"
            + "    return new Aggregate(...);%n"
            + "  }%n%n"
            + "The id may be left out where one method serves every start event of the process, and "
            + "the aggregate it returns carries the id the workflow goes by. Refusing is all VanillaBP "
            + "does here - what follows is what this BPMS does with any failing handler.").formatted(),
        exception.getMessage());
    assertTrue(persistence.aggregates.isEmpty());

  }

  @Test
  @DisplayName("A none start event needs no method as long as nobody starts the process past VanillaBP")
  public void aNoneStartEventNeedsNoMethodAtBoot() {

    final var testee = registry(new TransactionRunnerStub());
    testee
        .registerWorkflowService(
            MODULE, PROCESS, SimpleService.class, SimpleService::new, type -> null, processService(
                stringIdPersistence(), Aggregate.class));

    assertDoesNotThrow(
        () -> testee
            .validateBpmsInitiatedStarts(
                MODULE,
                PROCESS,
                List.of(
                    BpmsInitiatedStartSpec.of(NONE_EVENT, BpmsStartTrigger.Kind.NONE),
                    BpmsInitiatedStartSpec.of("MessageStart", BpmsStartTrigger.Kind.MESSAGE))));

  }

  @Test
  @DisplayName("The method has no key for a call, and hears why")
  public void theMethodHasNoKey() {

    final var testee = registry(new TransactionRunnerStub());
    testee
        .registerWorkflowService(
            MODULE, PROCESS, KeyNamingService.class, KeyNamingService::new, type -> null, processService(
                stringIdPersistence(), Aggregate.class));

    final var message = assertThrows(
        IllegalStateException.class,
        () -> testee
            .startWorkflowByBpms(
                MODULE, PROCESS, context(BpmsStartTrigger.Kind.TIMER, TIMER_EVENT, Map.of())))
        .getMessage();

    assertTrue(message.contains("This is a @WorkflowStartedByBpms method"), message);
    assertTrue(message.contains("#onceForKey"), message);

  }

}
