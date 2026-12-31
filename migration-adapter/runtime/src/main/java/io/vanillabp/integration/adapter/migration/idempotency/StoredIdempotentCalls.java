package io.vanillabp.integration.adapter.migration.idempotency;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import io.vanillabp.integration.adapter.migration.config.IdempotencyProperties;
import io.vanillabp.integration.adapter.migration.delivery.TaskDeliveryRetentionCleanup;
import io.vanillabp.integration.spi.IdempotentCalls;
import io.vanillabp.integration.spi.StoredKey;
import lombok.extern.slf4j.Slf4j;

/**
 * The {@link IdempotentCalls} of both platforms. It decides which key is reserved and how. Where
 * the key goes is up to the {@link IdempotentCallStore}.
 * <p>
 * <strong>An application which never injects {@link IdempotentCalls} pays nothing.</strong> It
 * gets no table, no line in its log and no statement. So everything which costs something waits
 * for {@link #start()}. A platform calls it at the start of an application which injects the bean.
 * Where a platform learns too late that somebody wants the bean, the first call does it.
 */
@Slf4j
public class StoredIdempotentCalls implements IdempotentCalls {

  /**
   * How many characters a key may have before it is hashed. It is the width of the column. A key
   * which is not hashed has only ASCII characters, so it has as many bytes.
   */
  public static final int MAX_KEY_LENGTH = 512;

  /**
   * How many bytes of UTF-8 the description next to a key may have. It is the width of the column.
   */
  public static final int MAX_CONTEXT_LENGTH = 255;

  private final IdempotentCallStore store;

  private final Duration retention;

  private final Duration taskRetention;

  private final boolean createSchema;

  private final Supplier<TaskDeliveryRetentionCleanup> cleanupOfTheDeliveryLog;

  private final AtomicBoolean ready = new AtomicBoolean();

  private volatile Runnable aKeyWasReserved = () -> {
  };

  /**
   * Builds the object, and nothing more.
   *
   * @param store Where the reservations are kept
   * @param properties The section <code>vanillabp.idempotency</code>. It is asked for the two
   *          periods a key is kept
   * @param createSchema Whether VanillaBP creates what the store needs
   * @param cleanupOfTheDeliveryLog The cleanup of the delivery log next to this store. The
   *          reservations are deleted by its timer. It may answer <code>null</code> where that
   *          log does not run
   */
  public StoredIdempotentCalls(
      final IdempotentCallStore store,
      final IdempotencyProperties properties,
      final boolean createSchema,
      final Supplier<TaskDeliveryRetentionCleanup> cleanupOfTheDeliveryLog) {

    this.store = store;
    this.retention = properties.getRetention();
    this.taskRetention = properties.getTaskRetention();
    this.createSchema = createSchema;
    this.cleanupOfTheDeliveryLog = cleanupOfTheDeliveryLog;

  }

  /**
   * Makes the store ready, says where the reservations go, and joins the cleanup. The platform
   * calls it at the start of the application. A second call does nothing.
   */
  public void start() {

    if (getReady()) {
      log
          .info(
              "Calls of the application which come twice (IdempotentCalls) are recognised by their "
                  + "key in {}. A key of the application is kept {} ('{}'), and a key which VanillaBP "
                  + "built for a task {} ('{}')",
              store.describe(),
              describe(retention),
              IdempotencyProperties.RETENTION_PROPERTY,
              describe(taskRetention),
              IdempotencyProperties.TASK_RETENTION_PROPERTY);
    }

  }

  private static String describe(
      final Duration period) {

    return period.isZero()
        ? "for good"
        : "for %s".formatted(period);

  }

  private boolean getReady() {

    if (ready.get()) {
      return false;
    }
    synchronized (ready) {
      if (ready.get()) {
        return false;
      }
      store.prepare(createSchema);
      if (!retention.isZero() || !taskRetention.isZero()) {
        final var cleanup = cleanupOfTheDeliveryLog.get();
        if (cleanup != null) {
          aKeyWasReserved = cleanup.alsoCleanUp(store.describe(), this::deleteExpired);
        }
      }
      ready.set(true);
      return true;
    }

  }

  /**
   * Deletes the reservations whose period passed. The key says which of the two periods it has. The
   * timer of the delivery log calls it, and a test may.
   *
   * @return The number of reservations deleted
   */
  public long deleteExpired() {

    final var now = Instant.now();
    var deleted = 0L;
    if (!retention.isZero()) {
      deleted += store.deleteKeysOfTheApplication(now.minus(retention));
    }
    if (!taskRetention.isZero()) {
      deleted += store.deleteKeysOfVanillaBp(now.minus(taskRetention));
    }
    return deleted;

  }

  /**
   * The text which stands for a key in the store.
   * <p>
   * A database may take two different texts for equal: with and without an accent, or with and
   * without spaces at the end. A column in a code page may even turn two of them into the same row
   * of question marks. The work of the second call would then be skipped. So only a key of visible
   * ASCII characters without a space at its end is stored as it is. Every other key is hashed, and
   * so is one which does not fit the column. What is left is upper and lower case, and the column
   * takes care of that (see {@link JdbcIdempotentCallStore}).
   * <p>
   * The hash of a key which VanillaBP built keeps the prefix. A thread of the application may bring
   * such a key itself, and the prefix is what says how long it is kept.
   *
   * @param key The key as it was built or brought
   * @return The text to store. It is its own text again, so a key which was handed over still
   *         matches
   */
  static String stored(
      final String key) {

    if ((key.length() <= MAX_KEY_LENGTH) && !key.endsWith(" ") && key
        .chars()
        .allMatch(character -> (character >= ' ') && (character <= '~'))) {
      return key;
    }
    final var hash = StoredKey.of(key, 0);
    return key.startsWith(RunningCall.PREFIX)
        ? RunningCall.PREFIX + hash
        : hash;

  }

  @Override
  public String keyOf(
      final String name) {

    requireText(name, "name");
    return stored(RunningCall.keyOf(name));

  }

  /**
   * Unlike the default of the interface, a failure is noted. A method which catches it may then try
   * the same call again.
   */
  @Override
  public <T> T once(
      final String name,
      final Guarantee guarantee,
      final Supplier<T> work,
      final Supplier<T> whenRepeated) {

    final var first = firstTime(name, guarantee);
    try {
      return first
          ? doTheWork(stored(RunningCall.keyOf(name)), guarantee, work)
          : whenRepeated.get();
    } catch (final Throwable e) {
      RunningCall.failed(name);
      throw e;
    }

  }

  @Override
  public <T> T onceForKey(
      final String key,
      final Guarantee guarantee,
      final Supplier<T> work,
      final Supplier<T> whenRepeated) {

    return firstTimeForKey(key, guarantee)
        ? doTheWork(stored(key), guarantee, work)
        : whenRepeated.get();

  }

  /**
   * Does the work of a call which just reserved its key. Where the work fails, a key of the running
   * transaction goes again. Somebody may catch the failure and commit, and VanillaBP itself does so
   * with a BPMN error. The key would stay without its work, and every later call would be skipped.
   * <p>
   * A key which was reserved with {@link Guarantee#AT_MOST_ONCE} stays, because nobody knows how far
   * the work got.
   */
  private <T> T doTheWork(
      final String key,
      final Guarantee guarantee,
      final Supplier<T> work) {

    try {
      return work.get();
    } catch (final Throwable failure) {
      if (guarantee == Guarantee.AT_LEAST_ONCE) {
        try {
          store.takeBackInTheRunningTransaction(key);
        } catch (final RuntimeException e) {
          // the database ended the transaction, for example PostgreSQL after a failed statement. It
          // cannot commit any more, so the key goes with it
          failure.addSuppressed(e);
        }
      }
      throw failure;
    }

  }

  @Override
  public boolean firstTime(
      final String name,
      final Guarantee guarantee) {

    requireText(name, "name");
    final var key = RunningCall.keyOf(name);
    RunningCall.use(name);
    // a hashed key says nothing to a person, so what it was built from stands next to it
    final boolean first;
    try {
      first = reserve(stored(key), shortened(key), guarantee);
    } catch (final RuntimeException e) {
      RunningCall.failed(name);
      throw e;
    }
    if (!first && RunningCall.roundsLookAlike()) {
      warnThatItMayBeTheNextRound(name, key, guarantee);
    }
    return first;

  }

  @Override
  public boolean firstTimeForKey(
      final String key,
      final Guarantee guarantee) {

    requireText(key, "key");
    return reserve(stored(key), null, guarantee);

  }

  /**
   * Says that a call was skipped which may have been the next round of a loop.
   * <p>
   * With {@link Guarantee#AT_LEAST_ONCE} it is sure that the task ran before and that its work was
   * committed. Otherwise the reservation would have been rolled back with it. With
   * {@link Guarantee#AT_MOST_ONCE} the reservation outlives a rollback, so nobody can tell. A line
   * too many is better there than a card which is never charged, and nobody hears of it.
   */
  private static void warnThatItMayBeTheNextRound(
      final String name,
      final String key,
      final Guarantee guarantee) {

    log
        .warn(
            """
                The call '{}' was skipped, because its key is taken: {}. {} The BPMS adapter reports \
                nothing which tells a repeated task from the next round of a loop. If this task runs \
                more than once in a workflow, put into the name what is new in each round, for example \
                "{}-" + round. Otherwise the work of every later round is skipped.""",
            name,
            shortened(key),
            guarantee == Guarantee.AT_LEAST_ONCE
                ? "The task ran before and its work was committed, so this is most likely another round."
                : "This may be a retry of the same task, or another round.",
            name);

  }

  private boolean reserve(
      final String key,
      final String context,
      final Guarantee guarantee) {

    if (guarantee == null) {
      throw new IllegalArgumentException(
          """
              IdempotentCalls was called without a guarantee! Pass Guarantee.AT_MOST_ONCE for work \
              which must never happen twice, or Guarantee.AT_LEAST_ONCE for work which commits with \
              the running transaction.""");
    }
    getReady();
    final var now = Instant.now();
    final var first = guarantee == Guarantee.AT_MOST_ONCE
        ? store.reserveInATransactionOfItsOwn(key, context, now)
        : store.reserveInTheRunningTransaction(key, context, now);
    if (first) {
      aKeyWasReserved.run();
    } else {
      // a key of the application is not named. The caller of an API may have chosen it
      log
          .debug(
              "A call came again and its work is not repeated: {}",
              context == null
                  ? "a key of the application"
                  : context);
    }
    return first;

  }

  private static void requireText(
      final String text,
      final String what) {

    if ((text == null) || text.isBlank()) {
      throw new IllegalArgumentException(
          """
              IdempotentCalls was called with an empty %s! Every call with the same %s counts as a \
              repetition of the first one, so an empty one would stop them all. If a caller of your \
              application has to send it, refuse a request without it."""
              .formatted(what, what));
    }

  }

  /**
   * Cuts a text to what the column holds. It counts bytes, because Oracle and DB2 do, and it never
   * cuts inside a character.
   */
  static String shortened(
      final String text) {

    if (text.getBytes(StandardCharsets.UTF_8).length <= MAX_CONTEXT_LENGTH) {
      return text;
    }
    final var kept = new StringBuilder();
    var bytes = 0;
    for (final var codePoint : text.codePoints().toArray()) {
      final var character = Character.toString(codePoint);
      bytes += character.getBytes(StandardCharsets.UTF_8).length;
      if (bytes > MAX_CONTEXT_LENGTH) {
        break;
      }
      kept.append(character);
    }
    return kept.toString();

  }

}
