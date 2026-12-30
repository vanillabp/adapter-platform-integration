package io.vanillabp.integration.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;
import io.vanillabp.integration.spi.observability.LogContext;
import io.vanillabp.integration.test.Aggregate;
import io.vanillabp.integration.test.AggregatePersistence;
import io.vanillabp.integration.test.NamesTheWorkflow;
import io.vanillabp.integration.test.RecordingPhaseTwoListener;
import io.vanillabp.integration.test.WorkflowService;
import io.vanillabp.integration.test.utils.Await;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import jakarta.inject.Inject;
import jakarta.transaction.UserTransaction;

/**
 * With DEBUG on, a reader follows one call of the <code>ProcessService</code> step by step to
 * the BPMS, on Quarkus. And nothing on the way is said at INFO.
 * <p>
 * The call crosses a commit and a thread on the way. So the test uses the real outbox.
 */
@ExtendWith(SuppressOutputExtension.class)
public class TheTrailToTheBpmsTest {

  @RegisterExtension
  static final QuarkusExtensionTest extensionTest = new QuarkusExtensionTest()
      .withApplicationRoot(jar -> jar
          .addAsResource("application.yaml")
          .addClass(Aggregate.class)
          .addClass(AggregatePersistence.class)
          .addClass(WorkflowService.class)
          .addClass(RecordingPhaseTwoListener.class)
          .addClass(NamesTheWorkflow.class)
          .addAsResource("workflow-module-descriptor/workflow-module", "META-INF/workflow-module"))
      .overrideRuntimeConfigKey("quarkus.datasource.jdbc.url", "jdbc:h2:mem:trail-outbox;DB_CLOSE_DELAY=-1")
      .overrideRuntimeConfigKey("quarkus.log.category.\"io.vanillabp\".level", "DEBUG");

  @Inject
  WorkflowService workflowService;

  @Inject
  RecordingPhaseTwoListener listener;

  @Inject
  UserTransaction userTransaction;

  /**
   * Keeps what VanillaBP logged. A line may come from the thread of the outbox.
   */
  private static class WhatWasLogged extends Handler {

    private final List<LogRecord> records = new CopyOnWriteArrayList<>();

    @Override
    public void publish(
        final LogRecord record) {

      records.add(record);

    }

    @Override
    public void flush() {
      // nothing is buffered
    }

    @Override
    public void close() {
      // nothing is open
    }

  }

  private final WhatWasLogged logged = new WhatWasLogged();

  private final Logger vanillaBp = Logger.getLogger("io.vanillabp");

  @BeforeEach
  public void readTheLog() {

    // one instance of this class runs all of its tests
    logged.records.clear();
    logged.setLevel(Level.ALL);
    vanillaBp.addHandler(logged);

  }

  @AfterEach
  public void leaveTheLogAsItWas() {

    vanillaBp.removeHandler(logged);

  }

  private List<String> trail() {

    return logged.records
        .stream()
        .filter(record -> record.getLoggerName().equals("io.vanillabp.trail"))
        .map(LogRecord::getMessage)
        .toList();

  }

  private List<String> steps() {

    return trail()
        .stream()
        .map(line -> line.substring(0, line.indexOf(':')))
        .toList();

  }

  /**
   * The lines a user sees who switched nothing on. The double is a test tool whose lines are
   * read by tests, so it keeps them at INFO and does not count.
   */
  private List<String> louderThanDebug() {

    return logged.records
        .stream()
        .filter(record -> record.getLevel().intValue() >= Level.INFO.intValue())
        .filter(record -> !record.getLoggerName().startsWith("io.vanillabp.bpmsdouble"))
        .map(LogRecord::getMessage)
        .toList();

  }

  private void awaitTheEndOfTheDispatch() {

    Await
        .until(
            () -> steps().contains("ADAPTER_RETURNED"),
            Duration.ofSeconds(30),
            "the adapter to return");

  }

  @Test
  @DisplayName("The start of a workflow is followed from the ProcessService to the BPMS")
  public void theStartOfAWorkflow() throws Exception {

    listener.reset();
    userTransaction.begin();
    final var aggregateId = workflowService.startWorkflow("personal data of Jane Doe").getId();
    LogContext.KEYS
        .forEach(key -> assertNull(org.slf4j.MDC.get(key), "the call left the key '%s' behind".formatted(key)));
    userTransaction.commit();
    awaitTheEndOfTheDispatch();

    assertEquals(
        List.of(
            "CALLED_BY_APPLICATION",
            "AGGREGATE_SAVED",
            "BPMS_ELECTED",
            "CHECKED_BY_ADAPTER",
            "PLANNED_IN_OUTBOX",
            "DISPATCHED_FROM_OUTBOX",
            "HANDED_TO_ADAPTER",
            "CALLING_BPMS",
            "BPMS_ANSWERED",
            "ADAPTER_RETURNED"),
        steps());

    final var trail = trail();
    trail.forEach(line -> {
      assertTrue(line.contains("action=START_WORKFLOW"), line);
      assertTrue(line.contains("workflow.module=test-module"), line);
      assertFalse(line.contains("Jane Doe"), "a value of the aggregate is in the log: "
          + line);
    });
    trail
        .subList(1, trail.size())
        .forEach(line -> assertTrue(line.contains("workflow.aggregate.id=%s".formatted(aggregateId)), line));
    trail
        .subList(2, trail.size())
        .forEach(line -> assertTrue(line.contains("adapter=test"), line));
    // the adapter told the id which the BPMS gave the workflow
    trail
        .subList(8, trail.size())
        .forEach(line -> assertTrue(line.contains("workflow.id=instance-%s".formatted(aggregateId)), line));

    assertEquals(List.of(), louderThanDebug());

  }

  @Test
  @DisplayName("A call which is refused says so, and its last line still names the workflow")
  public void aCallWhichIsRefused() throws Exception {

    listener.reset();
    final var aggregate = new Aggregate();
    aggregate.setContent("unknown to the BPMS");
    userTransaction.begin();
    try {
      assertThrows(RuntimeException.class, () -> workflowService.correlateMessage(aggregate, "PaymentReceived"));
    } finally {
      userTransaction.rollback();
    }

    assertEquals("CALL_FAILED", steps().getLast());
    assertTrue(trail().getLast().contains("action=CORRELATE_MESSAGE"), trail().getLast());
    assertTrue(trail().getLast().contains("workflow.aggregate.id="), trail().getLast());

  }

  @Test
  @DisplayName("A dispatch which fails says so, and the next attempt follows in the trail")
  public void aDispatchWhichFails() throws Exception {

    listener.reset();
    listener.failNextDispatches(1);
    userTransaction.begin();
    workflowService.startWorkflow("fails once");
    userTransaction.commit();
    awaitTheEndOfTheDispatch();

    final var steps = steps();
    assertEquals(
        List.of(
            "DISPATCHED_FROM_OUTBOX",
            "HANDED_TO_ADAPTER",
            "CALLING_BPMS",
            "BPMS_REFUSED",
            "DISPATCH_FAILED",
            "PLANNED_AGAIN_IN_OUTBOX",
            "DISPATCHED_FROM_OUTBOX",
            "HANDED_TO_ADAPTER",
            "CALLING_BPMS",
            "BPMS_ANSWERED",
            "ADAPTER_RETURNED"),
        steps.subList(steps.indexOf("DISPATCHED_FROM_OUTBOX"), steps.size()));

  }

}
