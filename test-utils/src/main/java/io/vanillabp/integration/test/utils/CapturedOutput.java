package io.vanillabp.integration.test.utils;

import java.io.ByteArrayOutputStream;
import java.time.Duration;

/**
 * The output captured by {@link SuppressOutputExtension}. A test method gets it as a
 * parameter when the class uses {@code @ExtendWith(SuppressOutputExtension.class)}.
 * <p>
 * There are two views on that output, and they answer two different questions.
 * {@link #getAll()} and its two halves show everything the test class has printed so far,
 * including the tests which already ran. {@link #getAllOfThisTest()} and its two halves
 * show only what the running test printed.
 * <p>
 * An assertion that a sentence IS there may use either view. A sentence printed anywhere
 * in the class still proves that the code under test writes it. An assertion that a
 * sentence is NOT there has to use the view of the running test. Over the whole class,
 * such an assertion also covers every other test of that class. So it only passes as
 * long as the test which prints the sentence happens to run later. Nothing guarantees
 * that order, and nothing fails when it changes.
 * <p>
 * An assertion that a sentence IS there has to wait when another thread prints the sentence
 * than the one which brought about the event the test waited for. A job worker, a poller
 * or the second phase of a call are such threads. The sentence can then come a few
 * milliseconds after that event, and a test which reads the output at once is red on a busy
 * build server. {@link #awaitInAll(String)} and {@link #awaitInAllOfThisTest(String)} wait
 * for the sentence. Each looks at the view its name says.
 */
public class CapturedOutput implements CharSequence {

  private final ByteArrayOutputStream classLevelAllBuffer;
  private final ByteArrayOutputStream allBuffer;
  private final ByteArrayOutputStream classLevelOutBuffer;
  private final ByteArrayOutputStream outBuffer;
  private final ByteArrayOutputStream classLevelErrBuffer;
  private final ByteArrayOutputStream errBuffer;

  CapturedOutput(
      final ByteArrayOutputStream classLevelAllBuffer,
      final ByteArrayOutputStream allBuffer,
      final ByteArrayOutputStream classLevelOutBuffer,
      final ByteArrayOutputStream outBuffer,
      final ByteArrayOutputStream classLevelErrBuffer,
      final ByteArrayOutputStream errBuffer) {

    this.classLevelAllBuffer = classLevelAllBuffer;
    this.allBuffer = allBuffer;
    this.classLevelOutBuffer = classLevelOutBuffer;
    this.outBuffer = outBuffer;
    this.classLevelErrBuffer = classLevelErrBuffer;
    this.errBuffer = errBuffer;

  }

  /**
   * Returns all output of this test class so far (stdout and stderr together). This
   * includes what the tests before this one printed.
   *
   * @return Everything printed since the class started, and an empty string where
   *         nothing was printed
   */
  public String getAll() {

    return combine(classLevelAllBuffer, allBuffer);

  }

  /**
   * Returns the stdout of this test class so far. This includes what the tests before
   * this one printed.
   *
   * @return The stdout half of {@link #getAll()}, and an empty string where nothing
   *         went there
   */
  public String getOut() {

    return combine(classLevelOutBuffer, outBuffer);

  }

  /**
   * Returns the stderr of this test class so far. This includes what the tests before
   * this one printed.
   *
   * @return The stderr half of {@link #getAll()}, and an empty string where nothing
   *         went there
   */
  public String getErr() {

    return combine(classLevelErrBuffer, errBuffer);

  }

  /**
   * Returns what the running test printed (stdout and stderr combined), and nothing of
   * what the tests before it printed. This is the view an assertion about an absent
   * sentence needs.
   *
   * @return What the running test printed, and an empty string before it prints
   *         anything
   */
  public String getAllOfThisTest() {

    return combine(null, allBuffer);

  }

  /**
   * Returns the stdout of the running test, and nothing of what the tests before it
   * printed. This is the view an assertion about an absent sentence needs.
   *
   * @return The stdout half of {@link #getAllOfThisTest()}, and an empty string where
   *         nothing went there
   */
  public String getOutOfThisTest() {

    return combine(null, outBuffer);

  }

  /**
   * Returns the stderr of the running test, and nothing of what the tests before it
   * printed. This is the view an assertion about an absent sentence needs.
   *
   * @return The stderr half of {@link #getAllOfThisTest()}, and an empty string where
   *         nothing went there
   */
  public String getErrOfThisTest() {

    return combine(null, errBuffer);

  }

  /**
   * Waits up to {@link Await#DEFAULT_TIMEOUT} until {@link #getAll()} contains the sentence.
   * <p>
   * This view includes what the tests before this one printed. So if one of them printed the
   * same sentence, the wait ends at once. Use {@link #awaitInAllOfThisTest(String)} where the
   * sentence has to come from the running test.
   *
   * @param sentence The text to wait for, compared as it is
   * @throws AssertionError if the sentence is not there after the timeout. The message names
   *         the sentence. The extension replays the output of the failed test anyway, so the
   *         message does not repeat it.
   */
  public void awaitInAll(
      final String sentence) {

    awaitInAll(sentence, Await.DEFAULT_TIMEOUT);

  }

  /**
   * Waits up to the given timeout until {@link #getAll()} contains the sentence.
   *
   * @param sentence The text to wait for, compared as it is
   * @param timeout How long to wait at most
   * @throws AssertionError if the sentence is not there after the timeout
   * @see #awaitInAll(String)
   */
  public void awaitInAll(
      final String sentence,
      final Duration timeout) {

    Await.until(
        () -> getAll().contains(sentence),
        timeout,
        "the output of this test class to contain \""
            + sentence
            + "\"");

  }

  /**
   * Waits up to {@link Await#DEFAULT_TIMEOUT} until {@link #getAllOfThisTest()} contains the
   * sentence.
   * <p>
   * This view starts empty for each test. So a sentence which a test before this one printed
   * does not end the wait. A sentence printed before the first test, while the application
   * started, is not in this view either. Wait for such a sentence with
   * {@link #awaitInAll(String)}.
   *
   * @param sentence The text to wait for, compared as it is
   * @throws AssertionError if the sentence is not there after the timeout
   */
  public void awaitInAllOfThisTest(
      final String sentence) {

    awaitInAllOfThisTest(sentence, Await.DEFAULT_TIMEOUT);

  }

  /**
   * Waits up to the given timeout until {@link #getAllOfThisTest()} contains the sentence.
   *
   * @param sentence The text to wait for, compared as it is
   * @param timeout How long to wait at most
   * @throws AssertionError if the sentence is not there after the timeout
   * @see #awaitInAllOfThisTest(String)
   */
  public void awaitInAllOfThisTest(
      final String sentence,
      final Duration timeout) {

    Await.until(
        () -> getAllOfThisTest().contains(sentence),
        timeout,
        "the output of this test to contain \""
            + sentence
            + "\"");

  }

  @Override
  public int length() {

    return toString().length();

  }

  @Override
  public char charAt(
      final int index) {

    return toString().charAt(index);

  }

  @Override
  public CharSequence subSequence(
      final int start,
      final int end) {

    return toString().subSequence(start, end);

  }

  @Override
  public String toString() {

    return getAll();

  }

  private String combine(
      final ByteArrayOutputStream classLevelBuffer,
      final ByteArrayOutputStream methodBuffer) {

    final var result = new StringBuilder();
    if (classLevelBuffer != null) {
      result.append(classLevelBuffer.toString());
    }
    if (methodBuffer != null) {
      result.append(methodBuffer.toString());
    }
    return result.toString();

  }

}
