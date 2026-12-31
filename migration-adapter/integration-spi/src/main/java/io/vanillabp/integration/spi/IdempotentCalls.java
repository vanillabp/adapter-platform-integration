package io.vanillabp.integration.spi;

import java.util.function.Supplier;

/**
 * Runs a piece of work once, although somebody asks for it twice. Inject it as a bean.
 * <p>
 * A caller of your application may repeat a call: an HTTP client after a timeout, a message
 * broker after a restart, a BPMS after a crash. Give the call a key which is the same for each
 * repetition. The first call reserves the key and does the work. A repetition finds the key and
 * does not do the work again.
 *
 * <pre>
 * // in an API: the caller sends the key
 * return idempotentCalls.onceForKey(
 *     "start-loan-approval/" + idempotencyKey,
 *     AT_LEAST_ONCE,
 *     () -&gt; service.startLoanApproval(request),
 *     () -&gt; service.loanApprovalOf(request));
 *
 * // in a &#64;WorkflowTask method: VanillaBP builds the key
 * order.setPaymentId(
 *     idempotentCalls.once(
 *         "chargeCard",
 *         AT_MOST_ONCE,
 *         () -&gt; payments.charge(order, idempotentCalls.keyOf("chargeCard")),
 *         () -&gt; payments.findByKey(idempotentCalls.keyOf("chargeCard"))));
 * </pre>
 *
 * <strong>No result is stored.</strong> A repetition only learns that the work was started
 * before. So your application builds the answer again, usually by reading it. If the answer
 * cannot be read again from anywhere, this does not fit. Then nothing is there to go on with.
 * <p>
 * <strong>A reservation is a row in your database.</strong> It knows nothing about the other
 * side of a remote call. {@link Guarantee} says what you get if something fails in between.
 * <p>
 * <strong>The promise holds as long as the key is kept.</strong> After that, the same key counts as
 * a new call, and the work is done again, also with {@link Guarantee#AT_MOST_ONCE}. There are two
 * periods:
 * <ul>
 * <li>A key of your application is kept for <code>vanillabp.idempotency.retention</code>, which is
 * 24 hours by default. Make it longer than your callers repeat a call.</li>
 * <li>A key which VanillaBP built is kept for <code>vanillabp.idempotency.task-retention</code>,
 * which is 30 days by default. A task may come back late: its retries are used up, and somebody
 * resolves the incident days later. Make it longer than an incident stays open.</li>
 * </ul>
 * <code>PT0S</code> keeps the keys for good. It may take longer until a key is deleted, but never
 * shorter. The key itself says who built it. So a key of {@link #keyOf} has the long period, also
 * where a thread of yours passes it to {@link #onceForKey}.
 * <p>
 * <strong>Which key VanillaBP builds.</strong> {@link #once}, {@link #firstTime} and
 * {@link #keyOf} work in a method which VanillaBP calls. The key is built from:
 * <ul>
 * <li><code>&#64;WorkflowTask</code>: the workflow module, the BPMN process, the id of the
 * workflow aggregate, the BPMN element (or the task definition, where the BPMS names no
 * element), the index of each multi-instance element around it, the task event, an id of the BPMS
 * for this piece of work, and the name. That id stays the same when the BPMS repeats the task, and
 * is new in the next round of a loop. So a retry is recognised, and round two is a new
 * call.</li>
 * <li><code>&#64;WorkflowEnded</code>: the workflow module, the BPMN process, the id of the
 * workflow aggregate, the id of the workflow in the BPMS, and the name.</li>
 * <li>A method of an extension: the workflow module, the BPMN process, the id of the workflow
 * aggregate, the extension, its annotation, the id of the event it reports, and the name. An
 * extension which gives its events no id offers no key.</li>
 * </ul>
 * <strong>When the name needs the round.</strong> Sometimes the BPMS has no such id. Then a retry
 * and the next round of a loop look the same, and the work of round two is skipped. VanillaBP
 * writes a WARN when it skips a call in that situation. Put the round into the name there, for
 * example <code>"offer-" + round</code>. The documentation of your BPMS adapter says for which
 * tasks there is no id. For Camunda 7 it is a user task which is created or canceled while your own
 * code calls the engine, and not by a job of the engine.
 * <p>
 * Everywhere else you bring the key yourself. That includes a
 * <code>&#64;WorkflowStartedByBpms</code> method, because nothing there is sure to be the same
 * when the BPMS repeats the start.
 * <p>
 * <strong>Threads.</strong> VanillaBP knows the running task on the thread on which it called
 * your method, and only there. In a thread which your application opened, those three methods
 * fail. Call {@link #keyOf} before you hand the work over, and use {@link #onceForKey} in the
 * other thread.
 */
public interface IdempotentCalls {

  /**
   * What you get if something fails after the key was reserved. No setting gives you both, as
   * long as the work leaves your database. A callee which accepts an idempotency key closes the
   * gap: pass it {@link IdempotentCalls#keyOf}, and {@link #AT_LEAST_ONCE} is safe there too.
   */
  enum Guarantee {

    /**
     * Never twice, but maybe not at all. The key is reserved and committed before the work
     * starts, in a transaction of its own. So nothing takes it back: no rollback of your
     * transaction, no exception of the work, no crash.
     * <p>
     * Use it for work outside your database which must not happen twice, like charging a card.
     * A repetition does not know whether the first call came through. So ask the other side
     * before you go on.
     * <p>
     * Inside a transaction this takes a second connection to the database while the first one is
     * held. So make the connection pool larger than the number of threads which may do this at the
     * same time. Otherwise all of them can wait for a connection which none of them gives back.
     * <p>
     * A repetition does not wait for the first call. If that one still runs, the second caller gets
     * <code>whenRepeated</code> at once, and there may be no answer to read yet. Do not take that
     * for a failure of the first call. In an API, answer that the work is still going on, for
     * example with the HTTP status 409. In a <code>&#64;WorkflowTask</code> method, throw an
     * exception, so the BPMS tries again later.
     */
    AT_MOST_ONCE,

    /**
     * Never lost, but work outside your database may happen twice. The key is reserved in the
     * running transaction. If that transaction rolls back, the reservation goes with it, and the
     * next call does the work again.
     * <p>
     * Use it for work in your database, like saving an aggregate, starting a workflow or
     * correlating a message. It commits together with the key, so it happens exactly once.
     * Without a running transaction, the call fails.
     * <p>
     * If the work of {@link IdempotentCalls#once} or {@link IdempotentCalls#onceForKey} throws, the
     * key is taken back in the same transaction. So you may catch the failure and try again, or
     * commit and do the work later.
     * <p>
     * This needs a transaction which covers the key. MongoDB has none without a replica set, and
     * on Quarkus only with MongoDB Panache. There the key is written at once and deleted after a
     * rollback, which leaves two gaps. If the process dies in between, the key stays and the work is
     * lost. And a second call sees the key before the first one committed. It counts as a
     * repetition, although the first one may still roll back.
     * <p>
     * If the same call runs in another transaction at the same moment, one of the two wins. The
     * other one waits for it, and gets a {@link SameCallIsRunningException} if the first one commits
     * or takes longer than the database lets it wait.
     */
    AT_LEAST_ONCE

  }

  /**
   * Does the work, unless the same call did it before. VanillaBP builds the key, so this works
   * in a method which VanillaBP calls. The list of these methods is at the top of this page.
   * <p>
   * This default is for a double in a test. It knows no store, so it does not take a key back.
   *
   * @param <T> The type of the answer
   * @param name What this call does, for example <code>"chargeCard"</code>. It tells apart two
   *          calls in one method. A changed name is a new call. A method which uses one name twice
   *          gets an exception, also for a call inside of the same call. In a loop over several
   *          items, add the id of the item to the name
   * @param guarantee What you get if something fails in between
   * @param work The work. What it throws is passed on unchanged
   * @param whenRepeated Builds the answer where the work was started before. The first call may
   *          still be running, or may have failed (see {@link Guarantee#AT_MOST_ONCE})
   * @return The answer of whichever of the two ran
   * @throws IllegalStateException If VanillaBP cannot build a key here, if the method used the name
   *           before, or if there is no transaction for {@link Guarantee#AT_LEAST_ONCE}
   */
  default <T> T once(
      final String name,
      final Guarantee guarantee,
      final Supplier<T> work,
      final Supplier<T> whenRepeated) {

    return firstTime(name, guarantee)
        ? work.get()
        : whenRepeated.get();

  }

  /**
   * Does the work, unless a call with the same key did it before. This works everywhere.
   * <p>
   * Do not make a call inside of another one with the same key. The inner one may wait for the
   * transaction of the outer one, so for its own thread. A database without a lock timeout never
   * ends that.
   * <p>
   * This default is for a double in a test. It knows no store, so it does not take a key back.
   *
   * @param <T> The type of the answer
   * @param key The key of this call. The whole application shares one set of keys. So start with
   *          what the call does, and with who is calling if the caller picks the rest. Two keys are
   *          the same only if every character is the same, upper and lower case included. A key
   *          which is longer than 512 characters, has a character outside of ASCII or ends with a
   *          space is stored as a hash
   * @param guarantee What you get if something fails in between
   * @param work The work. What it throws is passed on unchanged
   * @param whenRepeated Builds the answer where the work was started before. The first call may
   *          still be running, or may have failed (see {@link Guarantee#AT_MOST_ONCE})
   * @return The answer of whichever of the two ran
   * @throws IllegalStateException If there is no transaction for
   *           {@link Guarantee#AT_LEAST_ONCE}
   */
  default <T> T onceForKey(
      final String key,
      final Guarantee guarantee,
      final Supplier<T> work,
      final Supplier<T> whenRepeated) {

    return firstTimeForKey(key, guarantee)
        ? work.get()
        : whenRepeated.get();

  }

  /**
   * The same as {@link #once}, for an application which wants to write its own
   * <code>if</code>. It reserves the key, so ask only once per call.
   * <p>
   * VanillaBP cannot see whether your work failed. So with {@link Guarantee#AT_LEAST_ONCE} the key
   * stays if you catch the failure and the transaction commits. Every later call is skipped then.
   * Let the failure roll back the transaction, or use {@link #once}.
   *
   * @param name What this call does
   * @param guarantee What you get if something fails after the answer
   * @return Whether this is the first call. Then do the work now
   * @throws IllegalStateException If VanillaBP cannot build a key here, if the method used the name
   *           before, or if there is no transaction for {@link Guarantee#AT_LEAST_ONCE}
   */
  default boolean firstTime(
      final String name,
      final Guarantee guarantee) {

    return firstTimeForKey(keyOf(name), guarantee);

  }

  /**
   * The same as {@link #onceForKey}, for an application which wants to write its own
   * <code>if</code>. It reserves the key, so ask only once per call.
   * <p>
   * VanillaBP cannot see whether your work failed. So with {@link Guarantee#AT_LEAST_ONCE} the key
   * stays if you catch the failure and the transaction commits. Every later call is skipped then.
   * Let the failure roll back the transaction, or use {@link #onceForKey}.
   *
   * @param key The key of this call
   * @param guarantee What you get if something fails after the answer
   * @return Whether this is the first call. Then do the work now
   * @throws IllegalStateException If there is no transaction for
   *           {@link Guarantee#AT_LEAST_ONCE}
   */
  boolean firstTimeForKey(
      String key,
      Guarantee guarantee);

  /**
   * The key which {@link #once} and {@link #firstTime} use for this name. It stays the same when
   * the BPMS repeats the task. It reserves nothing.
   * <p>
   * Pass it to a callee which accepts an idempotency key, or to a thread of your own. It has up
   * to 512 characters, all of them ASCII, and usually contains the id of the workflow aggregate. If
   * the callee accepts less, or must not see that id, pass a hash of it.
   *
   * @param name What the call does
   * @return The key
   * @throws IllegalStateException If VanillaBP cannot build a key here
   */
  String keyOf(
      String name);

}
