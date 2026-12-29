package io.vanillabp.integration.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;
import io.vanillabp.integration.adapter.spi.workflowstart.BpmsInitiatedStartContext;
import io.vanillabp.integration.adapter.spi.workflowstart.BpmsInitiatedStartInvoker;
import io.vanillabp.integration.spi.PhaseTwoOutbox;
import io.vanillabp.integration.test.Aggregate;
import io.vanillabp.integration.test.AggregatePersistence;
import io.vanillabp.integration.test.RecordingPhaseTwoListener;
import io.vanillabp.integration.test.WorkflowService;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.integration.test.utils.outbox.PhaseTwoOutboxReader;
import io.vanillabp.integration.test.utils.outbox.PhaseTwoOutboxReader.Entry;
import io.vanillabp.spi.service.BpmsStartTrigger;
import jakarta.inject.Inject;
import jakarta.transaction.UserTransaction;

/**
 * The outbox repeats a failed dispatch. That is why losing a concurrency conflict does no
 * harm. A failure which the BPMS answers the same way every time gains nothing from that.
 * So an adapter may say that repeating cannot help
 * ({@code MigratableProcessService#isPhaseTwoFailureRepeatable}). Then the entry is blocked
 * after the first attempt, not after the configured number of attempts.
 * <p>
 * The test runs on a database of its own. It blocks an entry on purpose, and a blocked
 * entry stays in the store for operations staff to find.
 */
@ExtendWith(SuppressOutputExtension.class)
public class PermanentPhaseTwoFailureTest {

  /**
   * How long a test waits before it says that nothing more happened. The application
   * dispatches every <code>vanillabp.outbox.attempt-frequency</code>, which these tests
   * set to half a second. So this is three of those windows.
   * <p>
   * It is a guard, not a measurement of speed. A machine which gives this JVM no turn only
   * makes the wait longer. Afterwards the test asserts a count which did not grow.
   */
  private static final long UNTIL_NOTHING_MORE_CAN_COME = 1500;

  @RegisterExtension
  static final QuarkusExtensionTest extensionTest = new QuarkusExtensionTest()
      .withApplicationRoot(jar -> jar
          .addAsResource("application.yaml")
          .addClass(Aggregate.class)
          .addClass(AggregatePersistence.class)
          .addClass(WorkflowService.class)
          .addClass(RecordingPhaseTwoListener.class)
          .addClass(TestMeterRegistryProducer.class)
          .addAsResource("workflow-module-descriptor/workflow-module", "META-INF/workflow-module"))
      .overrideRuntimeConfigKey("quarkus.datasource.jdbc.url", "jdbc:h2:mem:outbox-permanent-it;DB_CLOSE_DELAY=-1");

  private static final String MODULE = "test-module";

  private static final String PROCESS = "WorkflowService";

  @Inject
  BpmsInitiatedStartInvoker starts;

  @Inject
  WorkflowService workflowService;

  @Inject
  RecordingPhaseTwoListener listener;

  @Inject
  UserTransaction userTransaction;

  @Inject
  DataSource dataSource;

  @Inject
  io.micrometer.core.instrument.simple.SimpleMeterRegistry meterRegistry;

  @BeforeEach
  public void resetListener() {

    listener.reset();

  }

  /**
   * The entries of ONE aggregate. An entry of a sibling test would already satisfy a count
   * over the whole table.
   *
   * @param aggregateId The aggregate asked about
   * @return Its entries
   */
  private List<Entry> entriesOf(
      final Object aggregateId) {

    return PhaseTwoOutboxReader
        .ofTheVanillaBpOutbox(dataSource)
        .entries()
        .stream()
        .filter(entry -> aggregateId.toString().equals(entry.aggregateId()))
        .toList();

  }

  /**
   * @param aggregateId The aggregate asked about
   * @return How many of its entries were put aside
   */
  private long blockedEntriesOf(
      final Object aggregateId) {

    return entriesOf(aggregateId)
        .stream()
        .filter(Entry::isBlocked)
        .count();

  }

  /**
   * @param aggregateId The aggregate asked about
   * @return The highest number of attempts one of its entries carries
   */
  private long attemptsOf(
      final Object aggregateId) {

    return entriesOf(aggregateId)
        .stream()
        .mapToInt(Entry::attempts)
        .max()
        .orElse(0);

  }

  @Test
  @DisplayName("A failure repeating cannot fix blocks the entry after the first attempt")
  public void permanentFailureBlocksTheEntryImmediately() throws Exception {

    final var blockedEntriesCounted = blockedEntriesCounted();
    listener.failNextDispatchesPermanently(1);
    final var errors = new java.util.concurrent.CopyOnWriteArrayList<String>();
    final var errorWatcher = errorsInto(errors);
    final var dispatcherLog = java.util.logging.Logger
        .getLogger(io.vanillabp.integration.adapter.migration.outbox.JdbcPhaseTwoOutboxDispatcher.class.getName());
    dispatcherLog.addHandler(errorWatcher);

    final Object attachedAggregateId;
    try {
      userTransaction.begin();
      attachedAggregateId = workflowService
          .startWorkflow("permanent-failure-test")
          .getId();
      userTransaction.commit();
      blockedAfterOneAttempt(attachedAggregateId);
    } finally {
      dispatcherLog.removeHandler(errorWatcher);
    }

    // an operator starts with the ERROR. So it names the entry, and the page which says how
    // to find it, open it again or delete it
    final var blockedEntry = entriesOf(attachedAggregateId).get(0).id();
    assertTrue(
        errors
            .stream()
            .anyMatch(error -> error.contains(blockedEntry) && error.contains(
                PhaseTwoOutbox.BLOCKED_ENTRIES_GUIDE)),
        "the ERROR of a blocked entry does not say where the way back is described: "
            + errors);

    assertEquals(
        blockedEntriesCounted + 1.0,
        blockedEntriesCounted(),
        "a blocked entry is counted, because the gauge of waiting entries falls at that moment");

  }

  @Test
  @DisplayName("A start the core refuses inside the dispatch blocks the entry after one attempt")
  public void aStartTheCoreRefusesBlocksTheEntryImmediately() throws Exception {

    // the adapter of this test calls every failure repeatable, except its own kind. So the
    // answer has to come from the core
    listener.insideEachDispatch(() -> {
      try {
        // a called process starts inside the call, as on an embedded engine. It carries an id
        // which no workflow aggregate has
        starts.startWorkflowByBpms(MODULE, PROCESS, new BpmsInitiatedStartContext() {

          @Override
          public String getStartEventId() {

            return "StartEvent_Called";

          }

          @Override
          public BpmsStartTrigger.Kind getKind() {

            return BpmsStartTrigger.Kind.NONE;

          }

          @Override
          public String getBusinessKey() {

            return "nobody-has-this-id";

          }

        });
      } catch (final RuntimeException e) {
        // an engine wraps what its listener threw
        throw new IllegalStateException("the engine rolled back", e);
      }
    });

    userTransaction.begin();
    final var attachedAggregateId = workflowService
        .startWorkflow("refused-start-test")
        .getId();
    userTransaction.commit();
    blockedAfterOneAttempt(attachedAggregateId);

    final var reason = lastFailureOf(entriesOf(attachedAggregateId).getFirst().id());
    assertTrue(
        reason.contains("VanillaBP itself refused to start a workflow"),
        "the entry does not say that the core refused the start: "
            + reason);

  }

  /**
   * @param entryId The id of an entry
   * @return The reason which the entry keeps of its last failed attempt
   */
  private String lastFailureOf(
      final String entryId) throws java.sql.SQLException {

    try (var connection = dataSource.getConnection(); var query = connection
        .prepareStatement("SELECT LAST_FAILURE FROM VANILLABP_PHASE_TWO_OUTBOX WHERE ID = ?")) {
      query.setString(1, entryId);
      try (var row = query.executeQuery()) {
        assertTrue(row.next(), "the entry is gone");
        return row.getString(1);
      }
    }

  }

  /**
   * Collects what is logged at ERROR, the message together with its parameters. The log
   * manager of Quarkus hands the parameters over unformatted.
   *
   * @param errors Where the lines go
   * @return The handler to add to a logger
   */
  private static java.util.logging.Handler errorsInto(
      final java.util.List<String> errors) {

    return new java.util.logging.Handler() {

      @Override
      public void publish(
          final java.util.logging.LogRecord record) {

        if (record.getLevel().intValue() >= java.util.logging.Level.SEVERE.intValue()) {
          errors.add(record.getMessage()
              + " "
              + java.util.Arrays.toString(record.getParameters()));
        }

      }

      @Override
      public void flush() {
      }

      @Override
      public void close() {
      }

    };

  }

  /**
   * Waits until the entry of the workflow is blocked and checks that it was attempted
   * once and is not attempted again.
   *
   * @param attachedAggregateId The aggregate whose start fails
   */
  private void blockedAfterOneAttempt(
      final Object attachedAggregateId) throws Exception {

    listener.awaitInvocations(1, 30_000);

    final var deadline = System.currentTimeMillis() + 30_000;
    while (blockedEntriesOf(attachedAggregateId) == 0) {
      assertTrue(System.currentTimeMillis() < deadline, "the entry was not blocked");
      Thread.sleep(50);
    }

    // exactly one attempt, and nothing retries a blocked entry
    assertEquals(1, attemptsOf(attachedAggregateId));
    Thread.sleep(UNTIL_NOTHING_MORE_CAN_COME);
    assertEquals(1, attemptsOf(attachedAggregateId));
    assertEquals(
        1,
        listener
            .getInvocations()
            .stream()
            .filter(attachedAggregateId::equals)
            .count(),
        "the dispatch must not be repeated");

  }

  /**
   * The counter of blocked entries, or zero while nothing was blocked yet and the meter
   * does not exist. The test reads it as a difference. The sibling test below blocks an
   * entry too, and nobody promises the order of the two.
   *
   * @return How many entries of the JDBC store were blocked for a permanent failure
   */
  private double blockedEntriesCounted() {

    final var counter = meterRegistry
        .find(io.vanillabp.integration.adapter.migration.observability.VanillaBpMetrics.OUTBOX_BLOCKED)
        .tag(
            io.vanillabp.integration.adapter.migration.observability.VanillaBpMetrics.TAG_STORE,
            "JdbcPhaseTwoOutbox")
        .tag(
            io.vanillabp.integration.adapter.migration.observability.VanillaBpMetrics.TAG_OPERATION,
            io.vanillabp.integration.spi.PhaseOperation.START_WORKFLOW.name())
        .tag(
            io.vanillabp.integration.adapter.migration.observability.VanillaBpMetrics.TAG_PERMANENT,
            "true")
        .counter();
    return counter == null
        ? 0.0
        : counter.count();

  }

  /**
   * A blocked entry used to hold its deduplication key. The store refuses an identical key
   * for as long as an entry holds it. So the failed operation silenced its own repetition,
   * and the answer looked just like a correct deduplication. Now blocking releases the key,
   * exactly as a dispatch releases it.
   */
  @Test
  @DisplayName("A blocked entry does not swallow the next attempt of the same operation")
  public void aBlockedEntryReleasesItsDeduplicationKey() throws Exception {

    listener.failNextDispatchesPermanently(1);

    userTransaction.begin();
    final var attachedAggregate = workflowService.startWorkflow("blocked-releases-key");
    userTransaction.commit();

    listener.awaitInvocations(1, 30_000);
    final var deadline = System.currentTimeMillis() + 30_000;
    while (blockedEntriesOf(attachedAggregate.getId()) == 0) {
      assertTrue(System.currentTimeMillis() < deadline, "the entry was not blocked");
      Thread.sleep(50);
    }

    // the same operation, planned again while the blocked row still sits there
    userTransaction.begin();
    workflowService.startWorkflowAgain(attachedAggregate);
    userTransaction.commit();

    // it reaches the BPMS: a second entry was written and dispatched. The blocked one stays
    // where it is, for whoever repairs it
    assertEquals(
        2,
        listener
            .awaitInvocations(2, 30_000)
            .stream()
            .filter(attachedAggregate.getId()::equals)
            .count(),
        "the repetition of a blocked operation was discarded");
    assertEquals(1, blockedEntriesOf(attachedAggregate.getId()));
    assertEquals(2, entriesOf(attachedAggregate.getId()).size());

  }

  /**
   * The counter-check: a failure which the adapter reports as repeatable is still
   * repeated. So the blocking above is the adapter's answer, not a change in how the store
   * behaves.
   */
  @Test
  @DisplayName("A repeatable failure is still retried instead of being blocked")
  public void repeatableFailureIsRetried() throws Exception {

    listener.failNextDispatches(1);

    userTransaction.begin();
    final var attachedAggregate = workflowService.startWorkflow("repeatable-failure-test");
    userTransaction.commit();

    final var invocations = listener.awaitInvocations(2, 30_000);
    assertEquals(attachedAggregate.getId(), invocations.get(0));
    assertEquals(attachedAggregate.getId(), invocations.get(1));
    assertEquals(0, blockedEntriesOf(attachedAggregate.getId()));

  }

}
