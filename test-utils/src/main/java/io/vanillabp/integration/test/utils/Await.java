package io.vanillabp.integration.test.utils;

import java.time.Duration;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Waits in a test until a condition holds, and fails with a message which says what the test
 * waited for.
 * <p>
 * Much of what a VanillaBP test checks happens on another thread: a job worker, a poller, the
 * second phase of a call. So the state the test wants to see often arrives a little after the
 * event the test waited for. A test which reads that state at once is green on a quiet machine
 * and red on a busy build server. Waiting first is the cure, and this class is the place in
 * the platform which does it.
 * <p>
 * A wait is a guard, never the assertion itself. The timeout is generous on purpose. A slow
 * machine then makes a test slower, not red. To wait for a sentence in the captured output, use
 * {@link CapturedOutput#awaitInAll(String)} or {@link CapturedOutput#awaitInAllOfThisTest(String)}.
 * <p>
 * A wait checks its condition every 100 milliseconds unless the caller names an interval. That
 * suits a condition which reads memory or a local database. A condition which asks a BPMS
 * cluster should name a longer interval. Ten questions a second put load on the cluster and on
 * its exporter, and the export is often the very thing the test waits for.
 */
public final class Await {

  /**
   * How long a wait lasts when the caller names no timeout. A minute is far more than any wait
   * in the VanillaBP tests needs on a quiet machine. It still ends a test which waits for
   * something that never comes.
   */
  public static final Duration DEFAULT_TIMEOUT = Duration.ofMinutes(1);

  /**
   * How long a wait sleeps between two checks of its condition when the caller names no
   * interval. Short enough that a test does not wait much longer than needed, and long enough
   * that the check does not keep a CPU busy.
   */
  public static final Duration DEFAULT_INTERVAL = Duration.ofMillis(100);

  private Await() {
  }

  /**
   * Waits up to {@link #DEFAULT_TIMEOUT} until the condition is true.
   *
   * @param condition What the test waits for. It is checked at once and then again every 100
   *        milliseconds.
   * @param whatIsAwaited What the condition means, in words. The failure message starts with it,
   *        for example {@code "the task to be completed"}.
   * @throws AssertionError if the condition is still false after the timeout, or if the thread
   *         is interrupted while it waits
   */
  public static void until(
      final BooleanSupplier condition,
      final String whatIsAwaited) {

    until(condition, DEFAULT_TIMEOUT, whatIsAwaited, null);

  }

  /**
   * Waits up to the given timeout until the condition is true.
   *
   * @param condition What the test waits for. It is checked at once and then again every 100
   *        milliseconds.
   * @param timeout How long to wait at most
   * @param whatIsAwaited What the condition means, in words. The failure message starts with it.
   * @throws AssertionError if the condition is still false after the timeout, or if the thread
   *         is interrupted while it waits
   */
  public static void until(
      final BooleanSupplier condition,
      final Duration timeout,
      final String whatIsAwaited) {

    until(condition, timeout, whatIsAwaited, null);

  }

  /**
   * Waits up to the given timeout until the condition is true. If it never becomes true, the
   * failure message also says what the test saw at the end.
   * <p>
   * A message which only repeats what the test waited for leaves every explanation open, and
   * the run on the build server is gone by the time somebody reads it. So a wait which can go
   * red where nobody watches should hand over {@code whatWasSeen}. It is asked once, when the
   * time is up, for example for the state of a row or the number of calls so far.
   *
   * @param condition What the test waits for. It is checked at once and then again every 100
   *        milliseconds.
   * @param timeout How long to wait at most
   * @param whatIsAwaited What the condition means, in words. The failure message starts with it.
   * @param whatWasSeen The state at the end of the wait, in words, or {@code null} to report
   *        none
   * @throws AssertionError if the condition is still false after the timeout, or if the thread
   *         is interrupted while it waits
   */
  public static void until(
      final BooleanSupplier condition,
      final Duration timeout,
      final String whatIsAwaited,
      final Supplier<String> whatWasSeen) {

    until(condition, timeout, DEFAULT_INTERVAL, whatIsAwaited, whatWasSeen);

  }

  /**
   * Waits up to the given timeout until the condition is true, and checks it no more often than
   * the given interval.
   * <p>
   * Name an interval when each check costs something, for example when it asks a BPMS cluster.
   *
   * @param condition What the test waits for. It is checked at once and then again after each
   *        interval.
   * @param timeout How long to wait at most
   * @param interval How long to sleep between two checks. It has to be longer than zero. The
   *        last sleep is cut short, so the condition is checked once more when the time is up.
   * @param whatIsAwaited What the condition means, in words. The failure message starts with it.
   * @throws AssertionError if the condition is still false after the timeout, or if the thread
   *         is interrupted while it waits
   * @throws IllegalArgumentException if the interval is zero or negative
   */
  public static void until(
      final BooleanSupplier condition,
      final Duration timeout,
      final Duration interval,
      final String whatIsAwaited) {

    until(condition, timeout, interval, whatIsAwaited, null);

  }

  /**
   * Waits up to the given timeout until the condition is true, and checks it no more often than
   * the given interval. If it never becomes true, the failure message also says what the test
   * saw at the end.
   * <p>
   * Name an interval when each check costs something, for example when it asks a BPMS cluster.
   * See {@link #until(BooleanSupplier, Duration, String, Supplier)} for why a wait which can go
   * red where nobody watches should hand over {@code whatWasSeen}.
   *
   * @param condition What the test waits for. It is checked at once and then again after each
   *        interval.
   * @param timeout How long to wait at most
   * @param interval How long to sleep between two checks. It has to be longer than zero. The
   *        last sleep is cut short, so the condition is checked once more when the time is up.
   * @param whatIsAwaited What the condition means, in words. The failure message starts with it.
   * @param whatWasSeen The state at the end of the wait, in words, or {@code null} to report
   *        none
   * @throws AssertionError if the condition is still false after the timeout, or if the thread
   *         is interrupted while it waits
   * @throws IllegalArgumentException if the interval is zero or negative
   */
  public static void until(
      final BooleanSupplier condition,
      final Duration timeout,
      final Duration interval,
      final String whatIsAwaited,
      final Supplier<String> whatWasSeen) {

    if (interval.isZero() || interval.isNegative()) {
      // A wait without a pause would keep a CPU busy and, for a condition which asks a
      // cluster, flood the cluster. Both are worse than a test which fails at once.
      throw new IllegalArgumentException("The interval of a wait has to be longer than zero, but it is "
          + interval);
    }
    final var deadline = System.nanoTime() + timeout.toNanos();
    while (!condition.getAsBoolean()) {
      if (System.nanoTime() - deadline >= 0) {
        throw new AssertionError("Waited "
            + inWords(timeout)
            + " for "
            + whatIsAwaited
            + ", but it did not happen."
            + (whatWasSeen == null ? "" : " What was seen at the end: "
                + whatWasSeen.get()));
      }
      try {
        // Never sleep past the deadline. Otherwise a long interval stretches the wait beyond
        // its timeout, and the condition is not checked once more at the end.
        final var untilTheDeadline = Duration.ofNanos(Math.max(0, deadline - System.nanoTime()));
        Thread.sleep(untilTheDeadline.compareTo(interval) < 0 ? untilTheDeadline : interval);
      } catch (InterruptedException e) {
        // Somebody wants the test to stop, a JUnit timeout for example. The flag stays set,
        // so the code above this wait sees the interrupt as well.
        Thread.currentThread().interrupt();
        throw new AssertionError("Interrupted while waiting for "
            + whatIsAwaited, e);
      }
    }

  }

  private static String inWords(
      final Duration timeout) {

    return timeout.toMillis() % 1000 == 0
        ? count(timeout.toSeconds(), "second")
        : count(timeout.toMillis(), "millisecond");

  }

  private static String count(
      final long number,
      final String unit) {

    return number
        + " "
        + unit
        + (number == 1 ? "" : "s");

  }

}
