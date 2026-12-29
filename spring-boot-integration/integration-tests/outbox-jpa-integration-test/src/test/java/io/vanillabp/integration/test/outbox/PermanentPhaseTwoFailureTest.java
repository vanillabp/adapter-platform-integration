package io.vanillabp.integration.test.outbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.support.TransactionTemplate;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.vanillabp.integration.adapter.migration.observability.MicrometerVanillaBpMetrics;
import io.vanillabp.integration.adapter.migration.observability.VanillaBpMetrics;
import io.vanillabp.integration.adapter.migration.outbox.JdbcPhaseTwoOutboxDispatcher;
import io.vanillabp.integration.adapter.spi.workflowstart.BpmsInitiatedStartContext;
import io.vanillabp.integration.adapter.spi.workflowstart.BpmsInitiatedStartInvoker;
import io.vanillabp.integration.spi.PhaseOperation;
import io.vanillabp.integration.spi.PhaseTwoOutbox;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.integration.test.utils.outbox.PhaseTwoOutboxReader;
import io.vanillabp.integration.test.utils.outbox.PhaseTwoOutboxReader.Entry;
import io.vanillabp.spi.process.ProcessService;
import io.vanillabp.spi.service.BpmsStartTrigger;

/**
 * The outbox repeats a failed dispatch. That is why losing a concurrency conflict does no
 * harm. But if the BPMS answers the same way every time, repeating does not help. So an
 * adapter may say that ({@code MigratableProcessService#isPhaseTwoFailureRepeatable}).
 * Then the entry is blocked after the first attempt.
 * <p>
 * The store here is the JDBC store, the default of a Spring Boot application on JPA. The
 * Quarkus side has the same test, against the same store.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
@SpringBootTest(classes = TestApplication.class)
public class PermanentPhaseTwoFailureTest {

  /**
   * How long a test waits before it says that nothing more happened. The application
   * dispatches every <code>vanillabp.outbox.attempt-frequency</code>. These tests set that
   * to half a second, so this is three of those windows.
   * <p>
   * It is a guard, not a measurement of speed. A machine which leaves this JVM without a
   * turn only makes the wait longer. Afterwards the test asserts a count which did not
   * grow.
   */
  private static final long UNTIL_NOTHING_MORE_CAN_COME = 1500;

  private static final String MODULE = "test-module";

  private static final String PROCESS = "SampleWorkflowService";

  @Autowired
  private BpmsInitiatedStartInvoker starts;

  @Autowired
  private ProcessService<Aggregate> processService;

  @Autowired
  private TransactionTemplate transactionTemplate;

  @Autowired
  private DataSource dataSource;

  @Autowired
  private RecordingPhaseTwoListener listener;

  @Autowired
  private MicrometerVanillaBpMetrics metrics;

  @BeforeEach
  public void resetListener() {

    listener.reset();

  }

  /**
   * The entries of ONE aggregate. A count over the whole table would already be satisfied
   * by an entry of another test.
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

  private Aggregate startWorkflow(
      final String content) {

    return transactionTemplate.execute(status -> {
      final var aggregate = new Aggregate();
      aggregate.setContent(content);
      return processService.startWorkflow(aggregate);
    });

  }

  @Test
  @DisplayName("A failure repeating cannot fix blocks the entry after the first attempt")
  public void permanentFailureBlocksTheEntryImmediately() throws Exception {

    final var registry = new SimpleMeterRegistry();
    metrics.bindTo(registry);
    listener.failNextDispatchesPermanently(1);
    final var errors = new ListAppender<ILoggingEvent>();
    errors.start();
    final var dispatcherLog = (Logger) LoggerFactory.getLogger(JdbcPhaseTwoOutboxDispatcher.class);
    dispatcherLog.addAppender(errors);

    final Aggregate attachedAggregate;
    try {
      attachedAggregate = startWorkflow("permanent-failure-test");
      blockedAfterOneAttempt(attachedAggregate);
    } finally {
      dispatcherLog.detachAppender(errors);
      errors.stop();
    }

    // an operator starts at the ERROR. So it names the entry, and the page which says how
    // to find it, open it again or delete it
    final var blockedEntry = entriesOf(attachedAggregate.getId()).get(0).id();
    assertTrue(
        errors.list
            .stream()
            .filter(event -> event.getLevel() == Level.ERROR)
            .map(ILoggingEvent::getFormattedMessage)
            .anyMatch(message -> message.contains(blockedEntry) && message
                .contains(PhaseTwoOutbox.BLOCKED_ENTRIES_GUIDE)),
        "the ERROR of a blocked entry does not say where the way back is described");

    assertEquals(
        1.0,
        registry
            .get(VanillaBpMetrics.OUTBOX_BLOCKED)
            .tag(VanillaBpMetrics.TAG_STORE, "JdbcPhaseTwoOutbox")
            .tag(VanillaBpMetrics.TAG_OPERATION, PhaseOperation.START_WORKFLOW.name())
            .tag(VanillaBpMetrics.TAG_PERMANENT, "true")
            .counter()
            .count(),
        "a blocked entry is counted, because the gauge of waiting entries falls at that moment");

  }

  /**
   * Waits until the entry of the workflow is blocked and checks that it was attempted
   * once and is not attempted again.
   *
   * @param attachedAggregate The aggregate whose start fails
   */
  private void blockedAfterOneAttempt(
      final Aggregate attachedAggregate) throws Exception {

    listener.awaitInvocations(1, 30_000);

    final var deadline = System.currentTimeMillis() + 30_000;
    while (blockedEntriesOf(attachedAggregate.getId()) == 0) {
      assertTrue(System.currentTimeMillis() < deadline, "the entry was not blocked");
      Thread.sleep(50);
    }

    // exactly one attempt, and nothing retries a blocked entry
    assertEquals(1, attemptsOf(attachedAggregate.getId()));
    Thread.sleep(UNTIL_NOTHING_MORE_CAN_COME);
    assertEquals(1, attemptsOf(attachedAggregate.getId()));
    assertEquals(
        1,
        listener
            .getInvocations()
            .stream()
            .filter(attachedAggregate.getId()::equals)
            .count(),
        "the dispatch must not be repeated");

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

    final var attachedAggregate = startWorkflow("refused-start-test");
    blockedAfterOneAttempt(attachedAggregate);

    final var reason = lastFailureOf(entriesOf(attachedAggregate.getId()).getFirst().id());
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
   * The counter-check: a failure the adapter reports as repeatable is still repeated. So
   * the blocking above comes from the answer of the adapter, not from a changed store.
   */
  @Test
  @DisplayName("A repeatable failure is still retried instead of being blocked")
  public void repeatableFailureIsRetried() throws Exception {

    listener.failNextDispatches(1);

    final var attachedAggregate = startWorkflow("repeatable-failure-test");

    final var invocations = listener.awaitInvocations(2, 30_000);
    assertEquals(attachedAggregate.getId(), invocations.get(0));
    assertEquals(attachedAggregate.getId(), invocations.get(1));
    assertEquals(0, blockedEntriesOf(attachedAggregate.getId()));

  }

}
