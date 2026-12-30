package io.vanillabp.integration.spi.observability;

import java.time.Instant;
import java.util.Map;

import io.vanillabp.integration.spi.PhaseOperation;
import io.vanillabp.integration.spi.PhaseTwoCall;

/**
 * Writes what the store of an outbox does with one entry into the trail ({@link DebugTrail}). Every
 * store uses it, so a reader finds the same words whichever store the application has.
 * <p>
 * A store works outside the call and outside the dispatch most of the time. So each line opens
 * the logging context it needs by itself. Inside a call about the same workflow it keeps what is
 * known there already.
 * <p>
 * Nothing here throws because of a damaged entry. Every value may be <code>null</code>.
 *
 * @param entryId The id of the entry in its store, or <code>null</code> where there is no entry
 * @param operation The name of the operation
 * @param workflowModuleId The workflow module
 * @param bpmnProcessId The BPMN process
 * @param workflowAggregateId The id of the workflow aggregate, or <code>null</code> where the
 *          operation is about no single workflow
 * @param adapterId The adapter which the entry names, or <code>null</code> where it is elected
 *          when the entry is dispatched
 * @param args The arguments of the operation. The trail reads the ones which VanillaBP itself
 *          defines, and never prints an argument of an extension
 */
public record OutboxTrail(
                          String entryId,
                          String operation,
                          String workflowModuleId,
                          String bpmnProcessId,
                          String workflowAggregateId,
                          String adapterId,
                          Map<String, String> args) {

  /**
   * Takes <code>null</code> as "no arguments".
   */
  public OutboxTrail {
    args = args == null ? Map.of() : args;
  }

  /**
   * The trail of an entry which a call becomes.
   *
   * @param call The call which is planned
   * @param entryId The id of the entry, or <code>null</code> where the call gets none
   * @return The trail to write to
   */
  public static OutboxTrail of(
      final PhaseTwoCall call,
      final String entryId) {

    return new OutboxTrail(
        entryId, call.operation(), call.workflowModuleId(), call.bpmnProcessId(), call
            .workflowAggregateId(), call.adapterId(), call.args());

  }

  /**
   * The operation has an entry of its own now.
   */
  public void planned() {

    write(
        OutboxStep.PLANNED_IN_OUTBOX,
        "{}, as outbox entry '{}'{}",
        description(),
        entryId,
        activation());

  }

  /**
   * The operation took the place of an older one which was still waiting in this entry. A store
   * which writes a new entry for it calls {@link #planned()} as well, on the trail of the new
   * entry.
   */
  public void replaced() {

    write(
        OutboxStep.REPLACED_IN_OUTBOX,
        "{}, instead of the older call which was waiting in outbox entry '{}'{}",
        description(),
        entryId,
        activation());

  }

  /**
   * The operation got no entry, because the same one still waits for its dispatch.
   */
  public void discarded() {

    write(
        OutboxStep.DISCARDED_BY_OUTBOX,
        "{}, because the same operation still waits for its dispatch{}",
        description(),
        activation());

  }

  /**
   * The entry is committed, and nothing is dispatched at the moment.
   */
  public void keptForTheFirstPoll() {

    write(
        OutboxStep.KEPT_FOR_THE_FIRST_POLL,
        "outbox entry '{}' waits for the first poll, because nothing is dispatched at the moment",
        entryId);

  }

  /**
   * An attempt failed, and the store wrote down when the next one is due.
   *
   * @param dueAt When the entry is due again
   * @param failure What the attempt threw. The line names its class and not its message, which may
   *          hold a value of the application
   * @param attemptsUsed How many attempts of the entry are used up now
   * @param blockAfterAttempts How many attempts the entry has
   * @param waitsUntil The moment at which the entry gives up waiting, or <code>null</code> where
   *          only the attempts end it
   */
  public void plannedAgain(
      final Instant dueAt,
      final Throwable failure,
      final int attemptsUsed,
      final int blockAfterAttempts,
      final Instant waitsUntil) {

    write(
        OutboxStep.PLANNED_AGAIN_IN_OUTBOX,
        "outbox entry '{}' is due again at {} after {} ({} of {} attempts used){}",
        entryId,
        dueAt,
        failure.getClass().getName(),
        attemptsUsed,
        blockAfterAttempts,
        waitsUntil == null
            ? ""
            : ", and it waits until %s at most".formatted(waitsUntil));

  }

  /**
   * An attempt failed, and the store wrote down that there is no next one.
   *
   * @param failure What the attempt threw. The line names its class and not its message
   * @param attemptsUsed How many attempts of the entry are used up now
   * @param blockAfterAttempts How many attempts the entry had
   */
  public void blocked(
      final Throwable failure,
      final int attemptsUsed,
      final int blockAfterAttempts) {

    write(
        OutboxStep.BLOCKED_IN_OUTBOX,
        "outbox entry '{}' is not dispatched any more after {} ({} of {} attempts used)",
        entryId,
        failure.getClass().getName(),
        attemptsUsed,
        blockAfterAttempts);

  }

  /**
   * What the operation does. An operation of an extension is named and not described, because
   * only its registration knows the words.
   */
  private String description() {

    return PhaseOperation
        .coreOperation(operation)
        .map(known -> known.describe(args))
        .orElseGet(() -> "operation '%s'".formatted(operation));

  }

  private String activation() {

    final var activationId = args.get(PhaseTwoCall.ARG_ACTIVATION_ID);
    return activationId == null
        ? ""
        : ", planned by activation '%s'".formatted(activationId);

  }

  private void write(
      final OutboxStep step,
      final String what,
      final Object... arguments) {

    if (!DebugTrail.isOn()) {
      return;
    }
    try (var ignored = LogContext
        .openInside(operation, workflowModuleId, bpmnProcessId, workflowAggregateId)
        .with(LogContext.ADAPTER, adapterId)
        .with(LogContext.TASK_ID, args.get(PhaseTwoCall.ARG_TASK_ID))) {
      DebugTrail.step(step, what, arguments);
    }

  }

}
