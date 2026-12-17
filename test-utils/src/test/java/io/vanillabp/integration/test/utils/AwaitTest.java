package io.vanillabp.integration.test.utils;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * The two promises of a wait: it ends as soon as what it waits for is there, and it fails with
 * a message which names what it waited for when it never comes.
 * <p>
 * The cases where something arrives let another thread bring it about, because that is the
 * case the waits exist for. The timeouts of the cases which have to time out are short, so this
 * class stays fast. The timeouts of the cases which have to succeed stay at the default, so a
 * slow machine cannot turn them red.
 */
@ExtendWith(SuppressOutputExtension.class)
public class AwaitTest {

  @Test
  @DisplayName("A wait ends once another thread makes the condition true")
  public void aWaitEndsOnceTheConditionIsTrue() throws Exception {

    final var done = new AtomicBoolean();
    final var worker = startDelayed(() -> done.set(true));

    Await.until(done::get, "the worker to set the flag");

    assertTrue(done.get(), "the wait returned before the condition was true");
    worker.join();

  }

  @Test
  @DisplayName("A wait checks the condition at once and does not sleep first")
  public void aWaitChecksAtOnce() {

    final var checks = new AtomicInteger();

    Await.until(() -> checks.incrementAndGet() > 0, Duration.ZERO, "a condition which is true");

    assertTrue(
        checks.get() == 1,
        () -> "a condition which is true at once needs one check, but it was checked "
            + checks.get()
            + " times");

  }

  @Test
  @DisplayName("A wait which times out names what it waited for and how long")
  public void aWaitWhichTimesOutNamesWhatItWaitedFor() {

    final var error = assertThrows(
        AssertionError.class,
        () -> Await.until(() -> false, Duration.ofMillis(300), "the flag which nobody sets"));

    assertTrue(
        error.getMessage().contains("the flag which nobody sets"),
        () -> "the message has to say what the test waited for, but it is: "
            + error.getMessage());
    assertTrue(
        error.getMessage().contains("300 milliseconds"),
        () -> "the message has to say how long the test waited, but it is: "
            + error.getMessage());

  }

  @Test
  @DisplayName("A wait which times out after one unit names it in the singular")
  public void aWaitOfOneUnitUsesTheSingular() {

    final var afterOneMillisecond = assertThrows(
        AssertionError.class,
        () -> Await.until(() -> false, Duration.ofMillis(1), "the flag which nobody sets"));
    final var afterOneSecond = assertThrows(
        AssertionError.class,
        () -> Await.until(() -> false, Duration.ofSeconds(1), "the flag which nobody sets"));

    assertTrue(
        afterOneMillisecond.getMessage().startsWith("Waited 1 millisecond for "),
        () -> "the message has to say '1 millisecond', but it is: "
            + afterOneMillisecond.getMessage());
    assertTrue(
        afterOneSecond.getMessage().startsWith("Waited 1 second for "),
        () -> "the message has to say '1 second', but it is: "
            + afterOneSecond.getMessage());

  }

  @Test
  @DisplayName("A wait which times out reports what it saw at the end")
  public void aWaitWhichTimesOutReportsWhatItSaw() {

    final var error = assertThrows(
        AssertionError.class,
        () -> Await.until(
            () -> false,
            Duration.ofMillis(200),
            "the row to be completed",
            () -> "the row is still open"));

    assertTrue(
        error.getMessage().contains("the row is still open"),
        () -> "the message has to say what the test saw, but it is: "
            + error.getMessage());

  }

  @Test
  @DisplayName("A wait with an interval ends once another thread makes the condition true")
  public void aWaitWithAnIntervalEndsOnceTheConditionIsTrue() throws Exception {

    final var done = new AtomicBoolean();
    final var worker = startDelayed(() -> done.set(true));

    Await.until(done::get, Await.DEFAULT_TIMEOUT, Duration.ofMillis(250), "the worker to set the flag");

    assertTrue(done.get(), "the wait returned before the condition was true");
    worker.join();

  }

  @Test
  @DisplayName("A wait with an interval checks no more often than the interval")
  public void aWaitWithAnIntervalChecksNoMoreOftenThanTheInterval() {

    final var checks = new AtomicInteger();

    assertThrows(
        AssertionError.class,
        () -> Await.until(
            () -> checks.incrementAndGet() < 0,
            Duration.ofMillis(1000),
            Duration.ofMillis(300),
            "a condition which stays false"));

    // At once, after 300, 600 and 900 milliseconds, and once more at the deadline. A busy
    // machine sleeps longer and checks less often, so only the upper bound is safe to test.
    // With the default interval of 100 milliseconds there would be about ten checks.
    assertTrue(
        checks.get() <= 5,
        () -> "a wait of one second which checks every 300 milliseconds checks at most five times, but it checked "
            + checks.get()
            + " times");

  }

  @Test
  @DisplayName("A wait does not sleep past its timeout when the interval is longer")
  public void aWaitDoesNotSleepPastItsTimeout() {

    final var checks = new AtomicInteger();
    final var startedAt = System.nanoTime();

    final var error = assertThrows(
        AssertionError.class,
        () -> Await.until(
            () -> checks.incrementAndGet() < 0,
            Duration.ofMillis(200),
            Duration.ofSeconds(30),
            "a condition which stays false"));

    final var waited = Duration.ofNanos(System.nanoTime() - startedAt);
    assertTrue(
        waited.compareTo(Duration.ofSeconds(10)) < 0,
        () -> "a wait of 200 milliseconds must not sleep the whole interval of 30 seconds, but it took "
            + waited);
    assertTrue(
        checks.get() == 2,
        () -> "the condition has to be checked at once and once more when the time is up, but it was checked "
            + checks.get()
            + " times");
    assertTrue(
        error.getMessage().startsWith("Waited 200 milliseconds for "),
        () -> "the message has to name the timeout and not the interval, but it is: "
            + error.getMessage());

  }

  @Test
  @DisplayName("A wait with an interval which times out reports what it saw at the end")
  public void aWaitWithAnIntervalReportsWhatItSaw() {

    final var error = assertThrows(
        AssertionError.class,
        () -> Await.until(
            () -> false,
            Duration.ofMillis(200),
            Duration.ofMillis(50),
            "the row to be completed",
            () -> "the row is still open"));

    assertTrue(
        error.getMessage().contains("the row is still open"),
        () -> "the message has to say what the test saw, but it is: "
            + error.getMessage());

  }

  @Test
  @DisplayName("A wait refuses an interval of zero or less")
  public void aWaitRefusesAnIntervalOfZeroOrLess() {

    final var checks = new AtomicInteger();

    final var zero = assertThrows(
        IllegalArgumentException.class,
        () -> Await.until(() -> checks.incrementAndGet() > 0, Duration.ofSeconds(1), Duration.ZERO, "anything"));
    assertThrows(
        IllegalArgumentException.class,
        () -> Await.until(
            () -> checks.incrementAndGet() > 0,
            Duration.ofSeconds(1),
            Duration.ofMillis(-1),
            "anything"));

    assertTrue(
        zero.getMessage().contains("PT0S"),
        () -> "the message has to name the interval it got, but it is: "
            + zero.getMessage());
    assertTrue(
        checks.get() == 0,
        "a wait with a wrong interval has to fail before it checks the condition");

  }

  @Test
  @DisplayName("An interrupted wait fails and keeps the interrupt")
  public void anInterruptedWaitFailsAndKeepsTheInterrupt() {

    Thread.currentThread().interrupt();
    try {
      final var error = assertThrows(
          AssertionError.class,
          () -> Await.until(() -> false, "something which never comes"));
      assertTrue(
          Thread.currentThread().isInterrupted(),
          "the code around the wait has to see the interrupt as well");
      assertTrue(
          error.getMessage().contains("something which never comes"),
          () -> "the message has to say what the test waited for, but it is: "
              + error.getMessage());
    } finally {
      Thread.interrupted();
    }

  }

  @Test
  @DisplayName("A wait for a sentence ends once another thread prints it")
  public void aWaitForASentenceEndsOnceItIsPrinted(
      final CapturedOutput output) throws Exception {

    final var worker = startDelayed(() -> System.out.println("phase two ran"));

    output.awaitInAllOfThisTest("phase two ran");

    assertTrue(output.getAllOfThisTest().contains("phase two ran"));
    worker.join();

  }

  @Test
  @DisplayName("A wait for a sentence in the whole class sees the output of this test too")
  public void aWaitInTheWholeClassSeesThisTest(
      final CapturedOutput output) throws Exception {

    final var worker = startDelayed(() -> System.err.println("printed on stderr"));

    output.awaitInAll("printed on stderr");

    assertTrue(output.getAll().contains("printed on stderr"));
    worker.join();

  }

  @Test
  @DisplayName("A wait for a sentence which never comes names the sentence")
  public void aWaitForAMissingSentenceNamesIt(
      final CapturedOutput output) {

    final var ofThisTest = assertThrows(
        AssertionError.class,
        () -> output.awaitInAllOfThisTest("a sentence nobody prints", Duration.ofMillis(200)));
    final var ofTheClass = assertThrows(
        AssertionError.class,
        () -> output.awaitInAll("a sentence nobody prints", Duration.ofMillis(200)));

    assertTrue(
        ofThisTest.getMessage().contains("\"a sentence nobody prints\""),
        () -> "the message has to name the sentence, but it is: "
            + ofThisTest.getMessage());
    assertTrue(
        ofTheClass.getMessage().contains("\"a sentence nobody prints\""),
        () -> "the message has to name the sentence, but it is: "
            + ofTheClass.getMessage());

  }

  /**
   * Runs the action on a thread of its own, a little later. So the wait has to look more than
   * once before it sees the result.
   */
  private static Thread startDelayed(
      final Runnable action) {

    final var worker = new Thread(() -> {
      try {
        Thread.sleep(300);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      }
      action.run();
    }, "await-test-worker");
    worker.start();
    return worker;

  }

}
