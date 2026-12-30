package io.vanillabp.integration.test.upgradecost;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import io.vanillabp.bpmsdouble.DummyPhaseTwoListener;

/**
 * Stands where the BPMS would stand and writes down which thread brought the call. This
 * story is about that number. Version 1 moved a workflow on in a thread which was already
 * there. Version 2 brings its own threads.
 * <p>
 * It can also hold the first calls until a given number of them are inside at the same time.
 * Holding proves the width. If fewer threads dispatch than the measurement waits for, the
 * missing calls never arrive and the wait runs out. Then the measurement failed, it was
 * not just slow. Once that many calls met, every later one passes. The width is proven, and
 * the calls left over may be too few to meet again.
 */
public class WhereTheDispatchRan implements DummyPhaseTwoListener {

  private final List<String> threads = new CopyOnWriteArrayList<>();

  private volatile CountDownLatch missingCalls;

  private volatile long holdAtMostMillis;

  /**
   * Forgets what was seen so far and stops holding anything.
   */
  public void startWatching() {

    threads.clear();
    missingCalls = null;

  }

  /**
   * Holds the first calls until that many of them are inside at the same time.
   *
   * @param many How many calls have to meet
   * @param atMostMillis How long one of them waits for the others before it gives up
   */
  public void holdTheFirstCallsUntilThereAre(
      final int many,
      final long atMostMillis) {

    holdAtMostMillis = atMostMillis;
    missingCalls = new CountDownLatch(many);

  }

  /**
   * The threads which brought a call, one entry per call, in the order they arrived.
   *
   * @return The thread names
   */
  public List<String> threadsWhichBroughtACall() {

    return List.copyOf(threads);

  }

  /**
   * How many different threads brought a call.
   *
   * @return The names without repetition
   */
  public Set<String> differentThreads() {

    return Set.copyOf(threads);

  }

  @Override
  public void startedWorkflowPhaseTwo(
      final Object workflowAggregateId) {

    threads.add(Thread.currentThread().getName());
    final var missing = missingCalls;
    if (missing == null) {
      return;
    }
    missing.countDown();
    try {
      // where the wait runs out, the dispatch is narrower than expected. The test sees that in
      // the threads it collected, not in an exception thrown in another thread
      missing.await(holdAtMostMillis, TimeUnit.MILLISECONDS);
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
    }

  }

}
