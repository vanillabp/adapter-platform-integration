package io.vanillabp.migration.test.observability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.vanillabp.integration.spi.PhaseOperation;
import io.vanillabp.integration.spi.PhaseTwoCall;
import io.vanillabp.integration.spi.observability.DebugTrail;
import io.vanillabp.integration.spi.observability.LogContext;
import io.vanillabp.integration.spi.observability.OutboxTrail;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * The lines which every store of an outbox writes about an entry. They name the workflow by
 * themselves, because a store works outside the call and outside the dispatch.
 */
@ExtendWith(SuppressOutputExtension.class)
public class OutboxTrailTest {

  private static final Instant DUE_AT = Instant.parse("2026-09-01T10:15:30Z");

  private final Logger trail = (Logger) LoggerFactory.getLogger(DebugTrail.LOGGER_NAME);

  private final ListAppender<ILoggingEvent> lines = new ListAppender<>();

  private Level levelBefore;

  @BeforeEach
  public void readTheTrail() {

    levelBefore = trail.getLevel();
    trail.setLevel(Level.DEBUG);
    lines.start();
    trail.addAppender(lines);

  }

  @AfterEach
  public void leaveNothingBehind() {

    trail.detachAppender(lines);
    trail.setLevel(levelBefore);
    MDC.clear();

  }

  private List<String> written() {

    return lines.list
        .stream()
        .map(ILoggingEvent::getFormattedMessage)
        .toList();

  }

  private static OutboxTrail completionOfATask() {

    return OutboxTrail
        .of(
            PhaseTwoCall
                .of(
                    PhaseOperation.COMPLETE_TASK,
                    "module",
                    "Process",
                    "4711",
                    "c8",
                    Map.of(PhaseTwoCall.ARG_TASK_ID, "task-1", PhaseTwoCall.ARG_ACTIVATION_ID, "activation-1")),
            "entry-1");

  }

  @Test
  @DisplayName("Each line names the entry, the operation and the workflow, and leaves no key behind")
  public void eachLineNamesTheWorkflow() {

    final var outbox = completionOfATask();
    outbox.planned();
    outbox.replaced();
    outbox.discarded();
    outbox.keptForTheFirstPoll();

    final var context = " [action=COMPLETE_TASK, adapter=c8, workflow.module=module, bpmn.process=Process, "
        + "workflow.aggregate.id=4711, task.id=task-1]";
    assertEquals(
        List.of(
            "PLANNED_IN_OUTBOX: completing task 'task-1', as outbox entry 'entry-1', planned by activation 'activation-1'"
                + context,
            "REPLACED_IN_OUTBOX: completing task 'task-1', instead of the older call which was waiting in outbox entry "
                + "'entry-1', planned by activation 'activation-1'"
                + context,
            "DISCARDED_BY_OUTBOX: completing task 'task-1', because the same operation still waits for its dispatch, "
                + "planned by activation 'activation-1'"
                + context,
            "KEPT_FOR_THE_FIRST_POLL: outbox entry 'entry-1' waits for the first poll, because nothing is dispatched at "
                + "the moment"
                + context),
        written());
    LogContext.KEYS.forEach(key -> assertNull(MDC.get(key)));

  }

  @Test
  @DisplayName("After a failure the line names the class of the failure and the moment, never the message")
  public void aFailureIsNamedByItsClass() {

    final var outbox = completionOfATask();
    final var failure = new IllegalStateException("personal data of Jane Doe");
    outbox.plannedAgain(DUE_AT, failure, 1, 10, null);
    outbox.plannedAgain(DUE_AT, failure, 1, 10, DUE_AT.plusSeconds(60));
    outbox.blocked(failure, 10, 10);

    final var written = written();
    assertTrue(
        written
            .get(0)
            .startsWith(
                "PLANNED_AGAIN_IN_OUTBOX: outbox entry 'entry-1' is due again at 2026-09-01T10:15:30Z after "
                    + "java.lang.IllegalStateException (1 of 10 attempts used) ["),
        written.get(0));
    assertTrue(
        written.get(1).contains("(1 of 10 attempts used), and it waits until 2026-09-01T10:16:30Z at most ["),
        written.get(1));
    assertTrue(
        written
            .get(2)
            .startsWith(
                "BLOCKED_IN_OUTBOX: outbox entry 'entry-1' is not dispatched any more after "
                    + "java.lang.IllegalStateException (10 of 10 attempts used) ["),
        written.get(2));
    written.forEach(line -> assertTrue(!line.contains("Jane Doe"), line));

  }

  @Test
  @DisplayName("An operation of an extension is named, and its arguments are not printed")
  public void theArgumentsOfAnExtensionStayOut() {

    new OutboxTrail(
        "entry-2", "my-extension:NOTIFY", "module", "Process", "4711", null, Map.of("event", "Jane Doe called"))
        .planned();

    assertEquals(
        List.of(
            "PLANNED_IN_OUTBOX: operation 'my-extension:NOTIFY', as outbox entry 'entry-2' "
                + "[action=my-extension:NOTIFY, workflow.module=module, bpmn.process=Process, workflow.aggregate.id=4711]"),
        written());

  }

  @Test
  @DisplayName("Inside a call about the same workflow the line keeps what is known about it")
  public void theContextOfTheSameWorkflowIsKept() {

    try (var ignored = LogContext
        .open("TASK_DELIVERY", "module", "Process", "4711")
        .with(LogContext.WORKFLOW_ID, "instance-1")) {
      completionOfATask().planned();
    }

    assertTrue(written().getFirst().contains("workflow.id=instance-1"), written().getFirst());
    assertTrue(written().getFirst().contains("action=COMPLETE_TASK"), written().getFirst());

  }

  @Test
  @DisplayName("A damaged entry is written without a failure, and a trail nobody reads costs nothing")
  public void nothingBreaksTheStore() {

    new OutboxTrail("entry-3", null, null, null, null, null, null).blocked(new RuntimeException(), 1, 1);
    assertTrue(written().getFirst().contains("outbox entry 'entry-3'"), written().getFirst());

    trail.setLevel(Level.INFO);
    completionOfATask().planned();
    assertEquals(1, written().size());

  }

}
