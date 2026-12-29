package io.vanillabp.integration.test.outbox;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import io.vanillabp.bpmsdouble.DummyPhaseTwoListener;

/**
 * Records the phase-two calls of the dummy adapter. It can also fail a given number of
 * dispatches, to test how the outbox retries.
 */
public class RecordingPhaseTwoListener implements DummyPhaseTwoListener {

  private final List<Object> invocations = new CopyOnWriteArrayList<>();

  private final AtomicInteger failuresRemaining = new AtomicInteger(0);

  /**
   * Whether the failures this listener raises are the kind the dummy adapter reports as
   * permanent.
   */
  private volatile boolean failPermanently = false;

  /**
   * Whether the failures this listener raises are the kind the dummy adapter reports as a
   * lost race against another change of the same workflow.
   */
  private volatile boolean failWithACollision = false;

  /**
   * Whether the failures this listener raises are of the kind which the dummy adapter
   * reports as a busy BPMS.
   */
  private volatile boolean failWithABusyBpms = false;

  /**
   * What happens inside each dispatch, the way an embedded engine runs its listeners in
   * the call which starts a workflow.
   */
  private final java.util.concurrent.atomic.AtomicReference<Runnable> insideEachDispatch = new java.util.concurrent.atomic.AtomicReference<>();

  /**
   * Runs something inside each dispatch from now on. What it throws ends the dispatch.
   *
   * @param work What to run, <code>null</code> to stop it
   */
  public void insideEachDispatch(
      final Runnable work) {

    insideEachDispatch.set(work);

  }

  @Override
  public void startedWorkflowPhaseTwo(
      final Object workflowAggregateId) {

    invocations.add(workflowAggregateId);
    final var work = insideEachDispatch.get();
    if (work != null) {
      work.run();
    }
    if (failuresRemaining.getAndUpdate(remaining -> remaining > 0 ? remaining - 1 : 0) > 0) {
      if (failPermanently) {
        throw new io.vanillabp.bpmsdouble.DummyPermanentFailure(
            "phase two failed permanently for testing purposes");
      }
      if (failWithACollision) {
        throw new io.vanillabp.bpmsdouble.DummyCollision(
            "phase two lost a race for testing purposes");
      }
      if (failWithABusyBpms) {
        throw new io.vanillabp.bpmsdouble.DummyBusy(
            "the BPMS is busy for testing purposes");
      }
      throw new RuntimeException("phase two failed for testing purposes");
    }

  }

  /**
   * Recorded phase-two task completions as "aggregateId:taskId".
   */
  private final List<String> completedTasks = new CopyOnWriteArrayList<>();

  /**
   * Recorded phase-two task cancellations as "aggregateId:taskId:errorCode".
   */
  private final List<String> canceledTasks = new CopyOnWriteArrayList<>();

  @Override
  public void completedTaskPhaseTwo(
      final Object workflowAggregateId,
      final String taskId) {

    completedTasks.add(workflowAggregateId
        + ":"
        + taskId);
    if (failuresRemaining.getAndUpdate(remaining -> remaining > 0 ? remaining - 1 : 0) > 0) {
      throw new RuntimeException("phase two failed for testing purposes");
    }

  }

  @Override
  public void canceledTaskPhaseTwo(
      final Object workflowAggregateId,
      final String taskId,
      final String bpmnErrorCode) {

    canceledTasks.add(workflowAggregateId
        + ":"
        + taskId
        + ":"
        + bpmnErrorCode);

  }

  private final List<String> completedUserTasks = new CopyOnWriteArrayList<>();

  private final List<String> canceledUserTasks = new CopyOnWriteArrayList<>();

  @Override
  public void completedUserTaskPhaseTwo(
      final Object workflowAggregateId,
      final String taskId) {

    completedUserTasks.add(workflowAggregateId
        + ":"
        + taskId);

  }

  @Override
  public void canceledUserTaskPhaseTwo(
      final Object workflowAggregateId,
      final String taskId,
      final String bpmnErrorCode) {

    canceledUserTasks.add(workflowAggregateId
        + ":"
        + taskId
        + ":"
        + bpmnErrorCode);

  }

  public List<String> getCompletedUserTasks() {

    return List.copyOf(completedUserTasks);

  }

  public List<String> getCanceledUserTasks() {

    return List.copyOf(canceledUserTasks);

  }

  private final List<String> correlatedMessages = new CopyOnWriteArrayList<>();

  private final List<String> startedByMessage = new CopyOnWriteArrayList<>();

  @Override
  public void correlatedMessagePhaseTwo(
      final Object workflowAggregateId,
      final String messageName,
      final String correlationId) {

    correlatedMessages.add(workflowAggregateId
        + ":"
        + messageName
        + ":"
        + correlationId);

  }

  @Override
  public void startedWorkflowByMessagePhaseTwo(
      final Object workflowAggregateId,
      final String messageName) {

    startedByMessage.add(workflowAggregateId
        + ":"
        + messageName);

  }

  public List<String> getCorrelatedMessages() {

    return List.copyOf(correlatedMessages);

  }

  public List<String> getStartedByMessage() {

    return List.copyOf(startedByMessage);

  }

  public List<String> getCompletedTasks() {

    return List.copyOf(completedTasks);

  }

  public List<String> getCanceledTasks() {

    return List.copyOf(canceledTasks);

  }

  /**
   * Waits until at least the given number of phase-two task completions were
   * recorded.
   * <p>
   * Same caveat as {@link #awaitInvocations}: the entry is not done yet when this
   * returns.
   *
   * @param numberOfCompletions The number of completions to wait for
   * @param timeoutMillis How long to wait at most
   * @return All completions recorded so far
   */
  public List<String> awaitCompletedTasks(
      final int numberOfCompletions,
      final long timeoutMillis) throws InterruptedException {

    final var deadline = System.currentTimeMillis() + timeoutMillis;
    while (completedTasks.size() < numberOfCompletions) {
      if (System.currentTimeMillis() > deadline) {
        throw new AssertionError(
            "Expected at least %d phase-two task completion(s) within %dms but got %d!"
                .formatted(numberOfCompletions, timeoutMillis, completedTasks.size()));
      }
      Thread.sleep(50);
    }
    return getCompletedTasks();

  }

  /**
   * Waits until at least the given number of phase-two task cancellations were
   * recorded.
   * <p>
   * Same caveat as {@link #awaitInvocations}: the entry is not done yet when this
   * returns.
   *
   * @param numberOfCancellations The number of cancellations to wait for
   * @param timeoutMillis How long to wait at most
   * @return All cancellations recorded so far
   */
  public List<String> awaitCanceledTasks(
      final int numberOfCancellations,
      final long timeoutMillis) throws InterruptedException {

    final var deadline = System.currentTimeMillis() + timeoutMillis;
    while (canceledTasks.size() < numberOfCancellations) {
      if (System.currentTimeMillis() > deadline) {
        throw new AssertionError(
            "Expected at least %d phase-two task cancellation(s) within %dms but got %d!"
                .formatted(numberOfCancellations, timeoutMillis, canceledTasks.size()));
      }
      Thread.sleep(50);
    }
    return getCanceledTasks();

  }

  /**
   * Lets the next dispatches fail with a failure the adapter reports as PERMANENT. The
   * store must block such an entry right away.
   *
   * @param numberOfFailures How many dispatches fail
   */
  public void failNextDispatchesPermanently(
      final int numberOfFailures) {

    failPermanently = true;
    failNextDispatches(numberOfFailures);

  }

  /**
   * Lets the next dispatches fail with a failure the adapter reports as a COLLISION: a race
   * against another change of the same workflow, lost. The core repeats such a dispatch at
   * once.
   *
   * @param numberOfFailures How many dispatches fail
   */
  public void failNextDispatchesWithACollision(
      final int numberOfFailures) {

    failWithACollision = true;
    failNextDispatches(numberOfFailures);

  }

  /**
   * Lets the next dispatches fail with a failure which the adapter reports as BUSY: the BPMS
   * refused the operation because it is overloaded. The outbox plans such a dispatch again
   * without counting an attempt.
   *
   * @param numberOfFailures How many dispatches fail
   */
  public void failNextDispatchesWithABusyBpms(
      final int numberOfFailures) {

    failWithABusyBpms = true;
    failNextDispatches(numberOfFailures);

  }

  public void failNextDispatches(
      final int numberOfFailures) {

    failuresRemaining.set(numberOfFailures);

  }

  public List<Object> getInvocations() {

    return List.copyOf(invocations);

  }

  public void reset() {

    invocations.clear();
    insideEachDispatch.set(null);
    completedTasks.clear();
    canceledTasks.clear();
    completedUserTasks.clear();
    canceledUserTasks.clear();
    correlatedMessages.clear();
    startedByMessage.clear();
    failuresRemaining.set(0);
    failPermanently = false;
    failWithACollision = false;
    failWithABusyBpms = false;

  }

  /**
   * Waits until at least the given number of phase-two invocations were recorded.
   * <p>
   * This says that the ADAPTER was called, not that the operation is over. The listener
   * runs inside the dispatch. The dispatcher marks the outbox entry DONE only after the
   * dispatch returned, and that frees its idempotency key. When this method returns, the
   * entry may still wait to be marked. So if the same operation is planned again right
   * here, it may be discarded as a duplicate. A test which needs a free key must wait for
   * the ENTRY, in the store.
   *
   * @param numberOfInvocations The number of invocations to wait for
   * @param timeoutMillis How long to wait at most
   * @return All invocations recorded so far
   * @throws AssertionError If the invocations did not happen within the timeout
   */
  public List<Object> awaitInvocations(
      final int numberOfInvocations,
      final long timeoutMillis) throws InterruptedException {

    final var deadline = System.currentTimeMillis() + timeoutMillis;
    while (invocations.size() < numberOfInvocations) {
      if (System.currentTimeMillis() > deadline) {
        throw new AssertionError(
            "Expected at least %d phase-two invocation(s) within %dms but got %d!"
                .formatted(numberOfInvocations, timeoutMillis, invocations.size()));
      }
      Thread.sleep(50);
    }
    return getInvocations();

  }

}
