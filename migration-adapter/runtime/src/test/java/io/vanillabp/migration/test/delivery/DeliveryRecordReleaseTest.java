package io.vanillabp.migration.test.delivery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import io.vanillabp.integration.adapter.migration.config.AdapterConfigProperties;
import io.vanillabp.integration.adapter.migration.config.DeliveryProperties;
import io.vanillabp.integration.adapter.migration.config.MigrationAdapterProperties;
import io.vanillabp.integration.adapter.migration.config.WorkflowModuleAdapterProperties;
import io.vanillabp.integration.adapter.migration.processservice.MigrationProcessService;
import io.vanillabp.integration.adapter.migration.workflowtask.WorkflowTaskRegistry;
import io.vanillabp.integration.adapter.spi.MigratableProcessService;
import io.vanillabp.integration.adapter.spi.workflowend.WorkflowEndedContext;
import io.vanillabp.integration.adapter.spi.workflowtask.TaskInvocationContext;
import io.vanillabp.integration.extension.spi.resolver.TaskDeliveryLogResolver;
import io.vanillabp.integration.spi.AggregatePersistenceAware;
import io.vanillabp.integration.spi.TaskDelivery;
import io.vanillabp.integration.spi.TaskDeliveryLog;
import io.vanillabp.integration.spi.TransactionRunner;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.integration.test.utils.startup.StartupFindingsReader;
import io.vanillabp.integration.test.utils.startup.StartupFindingsReader.StartupFinding;
import io.vanillabp.spi.service.WorkflowEnd;
import io.vanillabp.spi.service.WorkflowEnded;
import io.vanillabp.spi.service.WorkflowTask;
import lombok.Getter;

/**
 * A workflow which ended releases the records of its processed task deliveries. So the
 * workflow closes the deduplication window, not the clock. This pins the part of the CORE:
 * <ul>
 * <li>The deletion runs when a workflow ends. It is bounded by workflow module, BPMN
 * process, aggregate, and the moment of the notification. The records of another workflow,
 * another process, another module, and of a SECOND workflow on the same aggregate stay
 * untouched.</li>
 * <li>It also runs without a <code>&#64;WorkflowEnded</code> method. That is why the core
 * asks the adapters to attach their listener where the release is switched on.</li>
 * <li>With the option off, nothing is released and no listener is wanted.</li>
 * <li>A store which does not implement the release, together with the option on, is
 * reported at startup. The report names the store and the property.</li>
 * </ul>
 * The platform integrations cover the stores themselves (JDBC, MongoDB) in their tests,
 * per platform, as the coverage rules require.
 */
@ExtendWith(SuppressOutputExtension.class)
public class DeliveryRecordReleaseTest {

  private static final String MODULE = "test-module";

  private static final String PROCESS = "TestProcess";

  private static final String ADAPTER = "test-adapter";

  public static class Aggregate {

    @Getter
    String id;

    String status;

  }

  static class InMemoryPersistence implements AggregatePersistenceAware<Aggregate> {

    final Map<Object, Aggregate> aggregates = new HashMap<>();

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
      aggregates.put(aggregate.id, aggregate);
      return aggregate;
    }

    @Override
    public Aggregate loadById(
        final Object aggregateId) {
      return aggregates.get(aggregateId);
    }

  }

  /**
   * A delivery log in memory which really filters. The release has to be bounded the way a
   * store would bound its DELETE. Otherwise this test would pin nothing.
   */
  static class InMemoryDeliveryLog implements TaskDeliveryLog {

    final Map<String, TaskDelivery> records = new LinkedHashMap<>();

    final Map<String, Instant> recordedAt = new HashMap<>();

    @Override
    public Optional<TaskDelivery> recordedDelivery(
        final String deliveryKey) {
      return Optional.ofNullable(records.get(deliveryKey));
    }

    @Override
    public boolean record(
        final TaskDelivery delivery) {
      recordedAt.put(delivery.deliveryKey(), Instant.now());
      return records.putIfAbsent(delivery.deliveryKey(), delivery) == null;
    }

    @Override
    public int releaseRecordsOf(
        final String workflowModuleId,
        final String bpmnProcessId,
        final String workflowAggregateId,
        final Instant recordedBefore) {

      final var released = new LinkedList<String>();
      records
          .forEach((
              key,
              delivery) -> {
            if (!delivery.workflowModuleId().equals(workflowModuleId)) {
              return;
            }
            if (!delivery.bpmnProcessId().equals(bpmnProcessId)) {
              return;
            }
            if (!delivery.workflowAggregateId().equals(workflowAggregateId)) {
              return;
            }
            if (!recordedAt.get(key).isBefore(recordedBefore)) {
              return;
            }
            released.add(key);
          });
      released.forEach(records::remove);
      released.forEach(recordedAt::remove);
      return released.size();

    }

    /**
     * Writes a record as a processed delivery would have, at a moment this test decides.
     * The bound of the release is a timestamp, so the test has to control it.
     */
    void given(
        final String key,
        final String workflowModuleId,
        final String bpmnProcessId,
        final String aggregateId,
        final Instant when) {

      records
          .put(
              key,
              new TaskDelivery(key, "adapter", workflowModuleId, bpmnProcessId, aggregateId, null, "task", null, null, "COMPLETED", null, null, when, null));
      recordedAt.put(key, when);

    }

  }

  /**
   * A store written before the release existed. It inherits the default of the SPI, which
   * does nothing.
   */
  static class LegacyDeliveryLog implements TaskDeliveryLog {

    @Override
    public Optional<TaskDelivery> recordedDelivery(
        final String deliveryKey) {
      return Optional.empty();
    }

    @Override
    public boolean record(
        final TaskDelivery delivery) {
      return true;
    }

  }

  static class TransactionRunnerStub implements TransactionRunner {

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

  /**
   * A workflow service which does NOT want to know about the end of its workflows. The
   * release has to work in this case, and this case makes the listener necessary.
   */
  public static class SilentService {

  }

  public static class NoticingService {

    static int calls;

    @WorkflowEnded
    public void ended(
        final Aggregate aggregate) {

      calls++;
      aggregate.status = "ended";

    }

  }

  public static class WorkingService {

    static int calls;

    @WorkflowTask(taskDefinition = "task")
    public void task(
        final Aggregate aggregate) {

      calls++;

    }

  }

  private final InMemoryPersistence persistence = new InMemoryPersistence();

  private final InMemoryDeliveryLog deliveryLog = new InMemoryDeliveryLog();

  /**
   * The properties of an application which configures the release globally, per workflow
   * module, or not at all (<code>null</code> = nothing configured at that level).
   */
  private MigrationAdapterProperties properties(
      final Boolean global,
      final Boolean module) {

    final var moduleProperties = WorkflowModuleAdapterProperties.builder();
    if (module != null) {
      final var moduleDelivery = new DeliveryProperties();
      moduleDelivery.setReleaseOnWorkflowEnd(module);
      moduleProperties.delivery(moduleDelivery);
    }

    final var globalDelivery = new DeliveryProperties();
    globalDelivery.setReleaseOnWorkflowEnd(global);

    final var properties = MigrationAdapterProperties
        .builder()
        .adapters(Map.of(ADAPTER, AdapterConfigProperties.ofType("dummy")))
        .prioritizedAdapters(List.of(ADAPTER))
        .workflowModules(Map.of(MODULE, moduleProperties.build()))
        .delivery(globalDelivery)
        .build();
    properties.validateAndLink();
    return properties;

  }

  private MigrationProcessService<Aggregate> processService(
      final MigrationAdapterProperties properties,
      final TaskDeliveryLog log) {

    @SuppressWarnings("unchecked")
    final MigratableProcessService<Aggregate> adapter = mock(MigratableProcessService.class);
    lenient().when(adapter.getAdapterId()).thenReturn(ADAPTER);
    lenient().when(adapter.deliversTasksAtLeastOnce()).thenReturn(true);

    final TaskDeliveryLogResolver resolver = new TaskDeliveryLogResolver() {

      @Override
      public TaskDeliveryLog resolveFor(
          final Class<?> workflowAggregateClass) {
        return log;
      }

      @Override
      public String remediesDescription() {
        return "- add a store, or";
      }

    };

    return MigrationProcessService
        .forBpmnProcess(MODULE, PROCESS, Aggregate.class)
        .properties(properties)
        .aggregatePersistence(persistence)
        .processServices(List.of(adapter))
        .taskDeliveryLogResolver(resolver)
        .build();

  }

  private WorkflowTaskRegistry registry(
      final MigrationAdapterProperties properties,
      final Class<?> workflowServiceClass,
      final Supplier<Object> bean) {

    final var registry = new WorkflowTaskRegistry(
        new TransactionRunnerStub(), null, List.of(), properties);
    registry
        .registerWorkflowService(
            MODULE,
            PROCESS,
            workflowServiceClass,
            bean,
            type -> null,
            processService(properties, deliveryLog));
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
      final String aggregateId) {

    return context(aggregateId, false);

  }

  private WorkflowEndedContext context(
      final String aggregateId,
      final boolean mayStillBeRolledBack) {

    return new WorkflowEndedContext() {

      @Override
      public String getWorkflowAggregateId() {
        return aggregateId;
      }

      @Override
      public WorkflowEnd.Kind getKind() {
        return WorkflowEnd.Kind.COMPLETED;
      }

      @Override
      public Instant getEndTime() {
        return Instant.now();
      }

      @Override
      public String getEndEventId() {
        return "Event_Done";
      }

      @Override
      public boolean runInCurrentTransaction() {
        return false;
      }

      @Override
      public boolean mayStillBeRolledBack() {
        return mayStillBeRolledBack;
      }

    };

  }

  private TaskInvocationContext delivery(
      final String aggregateId,
      final String deliveryId) {

    return new TaskInvocationContext() {

      @Override
      public String getAdapterId() {
        return ADAPTER;
      }

      @Override
      public String getTaskDefinition() {
        return "task";
      }

      @Override
      public String getWorkflowAggregateId() {
        return aggregateId;
      }

      @Override
      public String getDeliveryId() {
        return deliveryId;
      }

    };

  }

  /**
   * What the checks reported while the work ran. A check of the start leaves its finding in
   * the collection of the configuration.
   */
  private List<String> warningsOf(
      final MigrationAdapterProperties properties,
      final Runnable work) {

    work.run();
    return StartupFindingsReader.findingsOf(properties.startupFindings()).stream().map(StartupFinding::entry).toList();

  }

  @Test
  @DisplayName("An ended workflow releases its records - and only its own")
  public void theEndOfAWorkflowReleasesItsRecords() {

    final var testee = registry(properties(true, null), SilentService.class, SilentService::new);
    storeAggregate("4711");

    final var past = Instant.now().minus(1, ChronoUnit.MINUTES);
    deliveryLog.given("of-the-workflow-1", MODULE, PROCESS, "4711", past);
    deliveryLog.given("of-the-workflow-2", MODULE, PROCESS, "4711", past);
    deliveryLog.given("of-another-aggregate", MODULE, PROCESS, "4712", past);
    deliveryLog.given("of-another-process", MODULE, "OtherProcess", "4711", past);
    deliveryLog.given("of-another-module", "other-module", PROCESS, "4711", past);
    // the second workflow on the same aggregate. Its record is written AFTER the end of the
    // first one. The time bound protects exactly that
    deliveryLog
        .given("of-the-second-workflow", MODULE, PROCESS, "4711", Instant.now().plus(1, ChronoUnit.MINUTES));

    testee.workflowEnded(MODULE, PROCESS, context("4711"));

    assertEquals(
        List.of("of-another-aggregate", "of-another-process", "of-another-module", "of-the-second-workflow"),
        List.copyOf(deliveryLog.records.keySet()),
        "only the records of the ended workflow, written before its end, may be released");

  }

  @Test
  @DisplayName("An end which may still be rolled back releases nothing, so a task delivered again is recognised")
  public void anEndWhichMayStillBeRolledBackReleasesNothing() {

    WorkingService.calls = 0;
    final var testee = registry(properties(true, null), WorkingService.class, WorkingService::new);
    storeAggregate("4711");
    testee.invokeWorkflowTask(MODULE, PROCESS, delivery("4711", "job-1"));

    testee.workflowEnded(MODULE, PROCESS, context("4711", true));
    assertEquals(1, deliveryLog.records.size(), "the retention deletes this record, not the end");

    // the engine rolled its step back and hands out the job again
    testee.invokeWorkflowTask(MODULE, PROCESS, delivery("4711", "job-1"));
    assertEquals(1, WorkingService.calls, "the method ran a second time");

    // an end which stays releases the record
    testee.workflowEnded(MODULE, PROCESS, context("4711", false));
    assertTrue(deliveryLog.records.isEmpty());

  }

  @Test
  @DisplayName("Where the release is switched on the end has to be reported, even without a @WorkflowEnded method")
  public void theListenerIsWantedWhereTheReleaseIsSwitchedOn() {

    final var withRelease = registry(properties(true, null), SilentService.class, SilentService::new);

    assertTrue(
        withRelease.workflowEndedHandlerExists(MODULE, PROCESS),
        "the release needs the end notification, so the adapter has to attach its listener");

  }

  @Test
  @DisplayName("With the option off nothing is released and no listener is wanted")
  public void withoutTheOptionTheRecordsStay() {

    final var testee = registry(properties(false, null), SilentService.class, SilentService::new);
    storeAggregate("4711");
    deliveryLog.given("of-the-workflow", MODULE, PROCESS, "4711", Instant.now().minus(1, ChronoUnit.MINUTES));

    assertFalse(
        testee.workflowEndedHandlerExists(MODULE, PROCESS),
        "a model must not pay for a listener nobody uses");

    testee.workflowEnded(MODULE, PROCESS, context("4711"));

    assertEquals(
        List.of("of-the-workflow"),
        List.copyOf(deliveryLog.records.keySet()),
        "without the option the retention is what cleans up");

  }

  @Test
  @DisplayName("The workflow module's setting wins over the global one")
  public void theModulesSettingWins() {

    final var testee = registry(properties(false, true), SilentService.class, SilentService::new);
    storeAggregate("4711");
    deliveryLog.given("of-the-workflow", MODULE, PROCESS, "4711", Instant.now().minus(1, ChronoUnit.MINUTES));

    testee.workflowEnded(MODULE, PROCESS, context("4711"));

    assertTrue(deliveryLog.records.isEmpty(), "the module releases although the application does not");

  }

  @Test
  @DisplayName("The application's @WorkflowEnded method runs and the records are released in the same notification")
  public void theHandlerRunsAndTheRecordsAreReleased() {

    NoticingService.calls = 0;
    final var testee = registry(properties(true, null), NoticingService.class, NoticingService::new);
    final var aggregate = storeAggregate("4711");
    deliveryLog.given("of-the-workflow", MODULE, PROCESS, "4711", Instant.now().minus(1, ChronoUnit.MINUTES));

    testee.workflowEnded(MODULE, PROCESS, context("4711"));

    assertEquals(1, NoticingService.calls);
    assertEquals("ended", persistence.aggregates.get(aggregate.id).status);
    assertTrue(deliveryLog.records.isEmpty());

  }

  @Test
  @DisplayName("A store which cannot release plus the option on is reported at startup")
  public void aStoreWithoutTheReleaseIsReported() {

    final var properties = properties(true, null);
    final var processService = processService(properties, new LegacyDeliveryLog());

    final var messages = warningsOf(
        properties,
        processService::validateTaskDeliveryLogAtStartup);

    final var message = messages
        .stream()
        .filter(candidate -> candidate.contains("releaseRecordsOf"))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no warning about the missing release, logged: "
            + messages));
    assertTrue(message.contains(LegacyDeliveryLog.class.getName()), message);
    assertTrue(message.contains("vanillabp.workflow-modules.test-module.delivery.release-on-workflow-end"), message);

  }

  @Test
  @DisplayName("With the option off a store which cannot release is not reported")
  public void aStoreWithoutTheReleaseIsSilentWhereNobodyAskedForIt() {

    final var properties = properties(false, null);
    final var processService = processService(properties, new LegacyDeliveryLog());

    final var messages = warningsOf(
        properties,
        processService::validateTaskDeliveryLogAtStartup);

    assertTrue(
        messages.stream().noneMatch(message -> message.contains("releaseRecordsOf")),
        "an application which did not ask for the release must not be told about it, logged: "
            + messages);

  }

}
