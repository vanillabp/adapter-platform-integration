package io.vanillabp.integration.adapter.migration.delivery;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

import io.vanillabp.integration.adapter.migration.processservice.PhaseTwoRouter;
import io.vanillabp.integration.adapter.spi.WorkflowAwareness;
import io.vanillabp.integration.spi.TaskDelivery;
import io.vanillabp.integration.spi.WorkflowStartSieve;
import lombok.extern.slf4j.Slf4j;

/**
 * Decides which rows about started workflows may go. Their period
 * (<code>vanillabp.delivery.workflow-start-retention</code>) counts from the END of the
 * workflow.
 * <p>
 * Where VanillaBP was told the end, the row carries it. The period passed, the row goes, and the
 * BPMS is never asked. VanillaBP is not told every end. So a row without an end is looked at
 * once its period passed:
 * <ul>
 * <li>The log holds an open task of the workflow. Then the workflow runs, and nobody is
 * asked.</li>
 * <li>Otherwise the adapter named by the row is asked. A workflow which runs keeps its row for
 * another period. One which ended gets this moment as its end, so the row goes one period later
 * without another question. The row of a workflow the BPMS does not know is deleted.</li>
 * <li>The BPMS does not respond right now. Then the row stays, and the question comes again after
 * {@link #ASK_AGAIN_AFTER}.</li>
 * <li>Nobody can ever answer: the adapter cannot find workflows at all, or the adapter or the BPMN
 * process is not part of the application any more. Then the row goes. Its period passed since the
 * start of the workflow, and that is all anybody will ever know. Otherwise such rows would pile up
 * without end.</li>
 * </ul>
 * Before a row goes, the workflow aggregate has its say where the application asked for that
 * (<code>vanillabp.delivery.keep-workflow-start-while-aggregate-exists</code>). An aggregate which
 * exists keeps the row, and it is asked again after {@link #ASK_THE_AGGREGATE_AGAIN_AFTER}.
 * <p>
 * <strong>Only while the application is up.</strong> While it starts or stops, an adapter or a
 * process may be missing which belongs to it, and a missing one must not look like one which is
 * gone. So no row without an end is looked at then, and the next run finds it as it was.
 * <p>
 * <strong>Several nodes.</strong> The cleanup runs on every node. Before a node asks about a row,
 * it moves the moment the row was last seen, and only one node can do that. So one node asks. If
 * it stops before it has the answer, the question comes again later.
 * <p>
 * <strong>A BPMS which does not answer.</strong> After {@link #FAILURES_WHICH_END_THE_QUESTIONS}
 * failures in a row, its adapter is not asked any more in this run, and the other rows of the
 * adapter are put off without a question. So they do not hold up the rows of the others. One row
 * whose question always fails ends nothing. It comes after the rows which were put off with it.
 * <p>
 * See {@code DECISIONS.pending/the-row-of-a-started-workflow-is-kept-from-its-end.md}.
 */
@Slf4j
public class ExpiredWorkflowStarts {

  /**
   * How long a row waits whose BPMS did not respond. It is a day, or the period where
   * that is shorter. An hour would ask a BPMS which is down for long twenty-four times a day,
   * and a period of a month would keep the row of an ended workflow for a second month.
   */
  static final Duration ASK_AGAIN_AFTER = Duration.ofDays(1);

  /**
   * How long a row waits which its workflow aggregate keeps, or the period where that is shorter.
   * Each look costs a read of the application's own database, and an aggregate which exists today
   * mostly exists tomorrow. A day would ask seven times as often for nothing. A whole period would
   * keep the row for another month after the aggregate is gone.
   */
  static final Duration ASK_THE_AGGREGATE_AGAIN_AFTER = Duration.ofDays(7);

  /**
   * After how many failures in a row an adapter is not asked any more in a run. One failure may
   * be about one workflow only. A BPMS which is down costs this many requests per run.
   */
  static final int FAILURES_WHICH_END_THE_QUESTIONS = 3;

  /**
   * How many rows of each kind one run looks at. A row may cost a request to the BPMS or a read
   * of the application's own database. Every row a run looked at is deleted or due later than
   * before. So the next run goes on where this one stopped, and no row can hold up the ones after
   * it.
   */
  static final int ROWS_PER_RUN = 1000;

  private final Supplier<PhaseTwoRouter> router;

  private final WorkflowStartSieve sieve;

  private final int rowsPerRun;

  /**
   * Built by the platform integration, once per store.
   *
   * @param router Where the process services are collected. It is resolved when a row is judged,
   *          not now, because the router is built from beans which need the store. It may answer
   *          <code>null</code>
   * @param sieve The question whether the workflow aggregate still exists, <code>null</code>
   *          where the application did not ask for it
   */
  public ExpiredWorkflowStarts(
      final Supplier<PhaseTwoRouter> router,
      final WorkflowStartSieve sieve) {

    this(router, sieve, ROWS_PER_RUN);

  }

  /**
   * The same with a limit of its own. A test hands in a small one, so it does not have to write a
   * thousand rows.
   *
   * @param router Where the process services are collected
   * @param sieve The question whether the workflow aggregate still exists, or <code>null</code>
   * @param rowsPerRun How many rows of each kind one run looks at
   */
  public ExpiredWorkflowStarts(
      final Supplier<PhaseTwoRouter> router,
      final WorkflowStartSieve sieve,
      final int rowsPerRun) {

    this.router = router;
    this.sieve = sieve;
    this.rowsPerRun = rowsPerRun;

  }

  /**
   * One run over one store.
   *
   * @param rows The store
   * @param period How long a row is kept after the end of its workflow. Zero and
   *          <code>null</code> keep every row
   * @return The number of rows deleted
   */
  public int cleanUp(
      final WorkflowStartRows rows,
      final Duration period) {

    if ((period == null) || period.isZero()) {
      return 0;
    }
    var deleted = cleanUpEnded(rows, period);
    if (applicationWhichIsUp() == null) {
      return deleted;
    }
    final var seenBefore = Instant.now().minus(period);
    final var failures = new HashMap<String, Integer>();
    for (final var row : rows.expiredWorkflowStarts(seenBefore, false, rowsPerRun)) {
      deleted += judge(rows, row, period, seenBefore, failures);
    }
    return deleted;

  }

  /**
   * The part of a run which needs no BPMS: the rows of workflows whose end is known. An
   * application which is still starting runs only this part. Its adapters are not ready yet, and
   * a question nobody can answer would put the row off for a day at every start.
   *
   * @param rows The store
   * @param period How long a row is kept after the end of its workflow. Zero and
   *          <code>null</code> keep every row
   * @return The number of rows deleted
   */
  public int cleanUpEnded(
      final WorkflowStartRows rows,
      final Duration period) {

    if ((period == null) || period.isZero()) {
      return 0;
    }
    final var seenBefore = Instant.now().minus(period);
    return sieve == null
        ? rows.deleteEndedWorkflowStarts(seenBefore)
        : deleteWhatTheSieveLetsGo(rows, period, seenBefore);

  }

  private int deleteWhatTheSieveLetsGo(
      final WorkflowStartRows rows,
      final Duration period,
      final Instant seenBefore) {

    var deleted = 0;
    for (final var row : rows.expiredWorkflowStarts(seenBefore, true, rowsPerRun)) {
      deleted += deleteUnlessTheAggregateKeepsIt(rows, row, period, seenBefore);
    }
    return deleted;

  }

  /**
   * Deletes a row, or puts it off where the workflow aggregate keeps it. The row stays as it is
   * apart from that, the end of its workflow included.
   *
   * @return The number of rows deleted
   */
  private int deleteUnlessTheAggregateKeepsIt(
      final WorkflowStartRows rows,
      final TaskDelivery row,
      final Duration period,
      final Instant seenBefore) {

    if (theAggregateLetsItGo(row)) {
      return rows.deleteWorkflowStart(row);
    }
    dueAgain(rows, row, seenBefore.plus(theShorterOf(ASK_THE_AGGREGATE_AGAIN_AFTER, period)));
    return 0;

  }

  private static Duration theShorterOf(
      final Duration wait,
      final Duration period) {

    return wait.compareTo(period) < 0
        ? wait
        : period;

  }

  /**
   * Moves a row to another moment, whatever moment it has now.
   *
   * @param seenAt The row is due one period after this moment
   */
  private static void dueAgain(
      final WorkflowStartRows rows,
      final TaskDelivery row,
      final Instant seenAt) {

    rows.workflowStartSeen(row, Instant.now().plusSeconds(1), seenAt);

  }

  /**
   * Decides about one row whose period passed and which knows of no end.
   *
   * @param failures How often each adapter failed to answer in a row, in this run
   * @return The number of rows deleted
   */
  private int judge(
      final WorkflowStartRows rows,
      final TaskDelivery row,
      final Duration period,
      final Instant seenBefore,
      final Map<String, Integer> failures) {

    if (holdsAnOpenTask(rows, row)) {
      rows.workflowStartSeen(row, seenBefore, Instant.now());
      return 0;
    }
    // from here on this row is due again only after a while, whatever happens to the question
    final var askAgainAfter = theShorterOf(ASK_AGAIN_AFTER, period);
    if (!rows.workflowStartSeen(row, seenBefore, seenBefore.plus(askAgainAfter))) {
      // another node looks at it, or the row changed meanwhile
      return 0;
    }
    return switch (answerAbout(row, failures)) {
      case RUNS -> {
        dueAgain(rows, row, Instant.now());
        yield 0;
      }
      case ENDED -> {
        ended(rows, row);
        yield 0;
      }
      case UNKNOWN -> {
        if (theAggregateLetsItGo(row)) {
          yield rows.deleteWorkflowStart(row);
        }
        // the aggregate keeps the row. The BPMS has answered, so it is not asked again
        ended(rows, row);
        yield 0;
      }
      // the row was last seen a period ago, so its workflow started at least that long ago
      case NOBODY_CAN_EVER_ANSWER -> deleteUnlessTheAggregateKeepsIt(rows, row, period, seenBefore);
      case NO_ANSWER_NOW -> {
        // a little later than the rows nobody was asked about in this run. All of them wait for the
        // same day. If this one fails again, it must not come first again and hold them up
        dueAgain(rows, row, seenBefore.plus(askAgainAfter).plus(askAgainAfter.dividedBy(24)));
        yield 0;
      }
      case NOT_ASKED -> 0;
    };

  }

  private static void ended(
      final WorkflowStartRows rows,
      final TaskDelivery row) {

    rows
        .recordWorkflowEnd(
            row.workflowModuleId(),
            row.bpmnProcessId(),
            row.workflowAggregateId(),
            row.workflowId(),
            Instant.now());

  }

  private static boolean holdsAnOpenTask(
      final WorkflowStartRows rows,
      final TaskDelivery row) {

    return rows
        .openTasksOfWorkflow(row.workflowModuleId(), row.workflowId())
        .stream()
        // two BPMS may use the same id for two workflows
        .filter(task -> java.util.Objects.equals(task.adapterId(), row.adapterId()))
        .anyMatch(task -> java.util.Objects.equals(task.workflowAggregateId(), row.workflowAggregateId()));

  }

  private boolean theAggregateLetsItGo(
      final TaskDelivery row) {

    return (sieve == null) || Boolean.TRUE.equals(sieve.mayBeDeleted(row));

  }

  /**
   * What is known about the workflow of a row.
   */
  private enum Answer {

    RUNS,

    ENDED,

    /** The BPMS answered, and it does not know the workflow. */
    UNKNOWN,

    /** The BPMS was asked and did not respond. It may do so later. */
    NO_ANSWER_NOW,

    /** The adapter failed too often in this run, or the application is not up. */
    NOT_ASKED,

    /** There is nobody to ask, today or on any other day. */
    NOBODY_CAN_EVER_ANSWER

  }

  /**
   * Where the process services of the application are collected, but only while the application is
   * up and the collection is complete.
   *
   * @return The router or <code>null</code>
   */
  private PhaseTwoRouter applicationWhichIsUp() {

    final var registry = router == null
        ? null
        : router.get();
    return (registry != null) && registry.isApplicationRunning()
        ? registry
        : null;

  }

  private Answer answerAbout(
      final TaskDelivery row,
      final Map<String, Integer> failures) {

    final var application = applicationWhichIsUp();
    if ((application == null) || (failures
        .getOrDefault(row.adapterId(), 0) >= FAILURES_WHICH_END_THE_QUESTIONS)) {
      return Answer.NOT_ASKED;
    }
    final var processService = application.processServiceOf(row.workflowModuleId(), row.bpmnProcessId());
    if (processService == null) {
      return Answer.NOBODY_CAN_EVER_ANSWER;
    }
    try {
      final var awareness = processService.awarenessOfRecordedWorkflow(row);
      if (awareness == null) {
        return Answer.NOBODY_CAN_EVER_ANSWER;
      }
      if (awareness != WorkflowAwareness.BPMS_UNAVAILABLE) {
        failures.remove(row.adapterId());
      }
      return switch (awareness) {
        case ACTIVE -> Answer.RUNS;
        case COMPLETED -> Answer.ENDED;
        case UNKNOWN_TO_BPMS -> Answer.UNKNOWN;
        case BPMS_UNAVAILABLE -> noAnswer(row, failures, null);
      };
    } catch (final RuntimeException e) {
      return noAnswer(row, failures, e);
    }

  }

  private static Answer noAnswer(
      final TaskDelivery row,
      final Map<String, Integer> failures,
      final RuntimeException failure) {

    failures.merge(row.adapterId(), 1, Integer::sum);
    // nobody has to act on it. The row stays, and an unreachable BPMS is reported by everything
    // else which needs it
    log
        .debug(
            "Adapter '{}' could not say whether workflow '{}' of aggregate '{}' (BPMN process '{}' of workflow "
                + "module '{}') still runs - the row about its start stays, and it is asked again later",
            row.adapterId(),
            row.workflowId(),
            row.workflowAggregateId(),
            row.bpmnProcessId(),
            row.workflowModuleId(),
            failure);
    return Answer.NO_ANSWER_NOW;

  }

}
