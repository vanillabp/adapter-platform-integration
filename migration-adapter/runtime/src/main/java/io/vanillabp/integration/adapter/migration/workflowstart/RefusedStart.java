package io.vanillabp.integration.adapter.migration.workflowstart;

import java.util.Collections;
import java.util.IdentityHashMap;

/**
 * The core refuses the start of a workflow because of how the model or the application is
 * wired. Trying the same start again gives the same answer, until somebody changes the one or
 * the other.
 * <p>
 * A start which the application asked for runs in phase two, from the outbox. On an embedded
 * engine, a called process may start inside that very call, so its refusal ends the operation.
 * The core looks for this exception among the causes before it asks the adapter whether a
 * repetition may help. So the outbox entry is blocked after one attempt, and no adapter has to
 * know the refusals of the core.
 * <p>
 * The mark is on the exception and not on the operation, because most failures of the same
 * operation are worth repeating. Code of the application which fails while it builds an
 * aggregate is not marked. It may work on the next attempt.
 */
public class RefusedStart extends IllegalStateException {

  private static final long serialVersionUID = 1L;

  /**
   * Built where the core refuses a start.
   *
   * @param message What is wrong, and what to change
   */
  public RefusedStart(
      final String message) {

    super(message);

  }

  /**
   * Whether a refused start is what a failure goes back to. An engine wraps the exceptions of
   * its listeners, so every cause is looked at.
   *
   * @param failure What an operation threw
   * @return Whether the core refused a start in it
   */
  public static boolean isTheCauseOf(
      final Throwable failure) {

    // a chain of causes may lead back to itself
    final var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
    for (var cause = failure; (cause != null) && seen.add(cause); cause = cause.getCause()) {
      if (cause instanceof RefusedStart) {
        return true;
      }
    }
    return false;

  }

}
