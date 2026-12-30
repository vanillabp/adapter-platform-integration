package io.vanillabp.integration.spi.observability;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.helpers.MessageFormatter;

/**
 * Writes the trail of an action: one DEBUG line for each step which VanillaBP takes between
 * user code and the BPMS, in both directions. The core, every BPMS adapter and every extension
 * write into the same trail, so the lines of one action read like one story.
 * <p>
 * A line looks like this:
 *
 * <pre>
 * CALLING_BPMS: start of the workflow [action=START_WORKFLOW, adapter=c8, workflow.module=loan, ...]
 * </pre>
 *
 * It starts with the name of the step and ends with the values of the {@link LogContext}. So it
 * names its workflow also where the log pattern does not print the MDC (mapped diagnostic
 * context, the logging context).
 * <p>
 * All lines go to the logger {@value #LOGGER_NAME}. It is below <code>io.vanillabp</code>, so
 * DEBUG for <code>io.vanillabp</code> switches the trail on together with everything else. DEBUG
 * for this logger alone gives the trail and nothing else.
 * <p>
 * <b>Only ids and names belong into a line.</b> A value of the workflow aggregate or of a
 * process variable may be personal data. The message of an exception may hold such a value as
 * well, so a line about a failure names the class of the exception.
 * <p>
 * The correlation id of a message is the one exception. Without it, nobody can search for a
 * message which did not arrive. The application chooses that value, and it should never choose one
 * which needs protection.
 */
public final class DebugTrail {

  /**
   * The name of the logger which carries the trail.
   */
  public static final String LOGGER_NAME = "io.vanillabp.trail";

  private static final Logger LOG = LoggerFactory.getLogger(LOGGER_NAME);

  private DebugTrail() {
  }

  /**
   * Whether anybody reads the trail. Ask this before you compute something only for a line.
   *
   * @return Whether DEBUG is on for {@value #LOGGER_NAME}
   */
  public static boolean isOn() {

    return LOG.isDebugEnabled();

  }

  /**
   * Writes one step. It costs nothing where nobody reads the trail.
   *
   * @param step The step which was taken
   * @param what What happened, with <code>{}</code> for each argument. Name ids and names only
   * @param arguments The arguments
   */
  public static void step(
      final TrailStep step,
      final String what,
      final Object... arguments) {

    if (!LOG.isDebugEnabled()) {
      return;
    }
    LOG
        .debug(
            "{}: {} [{}]",
            step.name(),
            MessageFormatter.arrayFormat(what, arguments).getMessage(),
            LogContext.describe());

  }

}
