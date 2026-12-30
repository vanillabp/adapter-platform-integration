package io.vanillabp.integration.spi.observability;

/**
 * One step on the way of an action through VanillaBP, as {@link DebugTrail} writes it.
 * <p>
 * An enum implements this interface and has nothing to write for it. The core has an enum
 * with its own steps. The steps which every BPMS adapter has are in {@link BpmsStep}. An
 * adapter or an extension which does more on the way brings an enum of its own.
 * <p>
 * The name of a step is what a person searches for in the log. So choose a name which says
 * what happened, and do not rename it without a reason.
 */
public interface TrailStep {

  /**
   * The name of the step, as it stands at the start of the line.
   *
   * @return The name, for example <code>CALLING_BPMS</code>
   */
  String name();

}
