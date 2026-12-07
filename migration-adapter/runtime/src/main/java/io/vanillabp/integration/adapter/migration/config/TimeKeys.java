package io.vanillabp.integration.adapter.migration.config;

import java.util.Map;
import java.util.Optional;

/**
 * The keys of the platform which hold a time, and what each of them accepts at its lower end.
 * Both platforms read these keys as text and let {@link IsoDuration} check them before their
 * own conversion of a duration sees them (see decision 156 in the repository's DECISIONS.md).
 * <p>
 * A key is known by its last step, because each name stands for one kind of time wherever it is
 * written: <code>message-time-to-live</code> at every level, <code>retention</code> in the
 * outbox and in a delivery section, and so on. A new key of the platform which holds a time
 * belongs into {@link #LOWEST}, or the platforms let any form through.
 */
public final class TimeKeys {

  /**
   * The last step of every key of the platform which holds a time, and what it accepts at its
   * lower end. Zero switches something off where it is allowed. Where it is not, the consumer
   * cannot work with it: a poller cannot sleep for zero, and a cache entry which expires at
   * once turns every election into a walk over all adapters.
   */
  private static final Map<String, IsoDuration.Lowest> LOWEST = Map
      .ofEntries(
          // at every level. An adapter decides what zero means for its BPMS
          Map.entry("message-time-to-live", IsoDuration.Lowest.ZERO),
          // vanillabp.outbox
          Map.entry("poll-interval", IsoDuration.Lowest.ONE_MILLISECOND),
          Map.entry("attempt-frequency", IsoDuration.Lowest.ONE_MILLISECOND),
          Map.entry("max-attempt-frequency", IsoDuration.Lowest.ONE_MILLISECOND),
          Map.entry("wait-for-visibility-at-most", IsoDuration.Lowest.ONE_MILLISECOND),
          // vanillabp.outbox and every delivery section. Zero keeps the delivery records for good
          Map.entry("retention", IsoDuration.Lowest.ZERO),
          // every delivery section. Zero switches the check off, respectively keeps for good
          Map.entry("max-task-age", IsoDuration.Lowest.ZERO),
          Map.entry("workflow-start-retention", IsoDuration.Lowest.ZERO),
          // vanillabp.workflow-adapter-cache
          Map.entry("time-to-live", IsoDuration.Lowest.ONE_MILLISECOND),
          Map.entry("ended-time-to-live", IsoDuration.Lowest.ONE_MILLISECOND),
          // vanillabp.metrics. Zero measures on every collection
          Map.entry("gauge-cache", IsoDuration.Lowest.ZERO));

  private TimeKeys() {
    // static helper
  }

  /**
   * What a key of the platform which holds a time accepts at its lower end.
   *
   * @param lastStep The last step of the key in its dashed form, such as
   *          <code>poll-interval</code>
   * @return The lowest value, empty if no key of the platform which holds a time ends this way
   */
  public static Optional<IsoDuration.Lowest> lowestOf(
      final String lastStep) {

    return Optional.ofNullable(LOWEST.get(lastStep));

  }

  /**
   * Checks the value of a key of the platform which holds a time.
   *
   * @param key The full name of the key, as the developer writes it
   * @param lastStep The last step of the key in its dashed form
   * @param text The value as it was written, before any conversion
   * @return What is wrong, empty if the value is fine or the key holds no time
   */
  public static Optional<String> whatIsWrongWith(
      final String key,
      final String lastStep,
      final String text) {

    return lowestOf(lastStep).flatMap(lowest -> IsoDuration.whatIsWrongWith(key, text, lowest));

  }

}
