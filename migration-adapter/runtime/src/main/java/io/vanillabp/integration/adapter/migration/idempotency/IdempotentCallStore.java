package io.vanillabp.integration.adapter.migration.idempotency;

import java.time.Instant;

import io.vanillabp.integration.spi.SameCallIsRunningException;

/**
 * Where the reservations of {@link StoredIdempotentCalls} are kept. There is one implementation
 * per persistence technology.
 */
public interface IdempotentCallStore {

  /**
   * What each key starts with which VanillaBP built.
   */
  String PREFIX_OF_VANILLABP = RunningCall.PREFIX;

  /**
   * The place of the reservations, as a message names it.
   *
   * @return For example "table 'VANILLABP_IDEMPOTENT_CALL'"
   */
  String describe();

  /**
   * Makes the store ready. Where the application manages its schema itself, it only says what is
   * missing and how to create it. That does not end the start. The first call fails instead.
   *
   * @param createSchema Whether VanillaBP creates what the store needs
   */
  void prepare(
      boolean createSchema);

  /**
   * Reserves the key in a transaction of its own, whatever runs on this thread.
   *
   * @param key The key, already limited to what the store can hold
   * @param context What the key is about, for somebody who reads the store, may be
   *          <code>null</code>
   * @param reservedAt The moment of the reservation
   * @return Whether the key was free
   * @throws SameCallIsRunningException If another transaction holds the key and did not end in time
   */
  boolean reserveInATransactionOfItsOwn(
      String key,
      String context,
      Instant reservedAt);

  /**
   * Reserves the key in the running transaction.
   *
   * @param key The key, already limited to what the store can hold
   * @param context What the key is about, for somebody who reads the store, may be
   *          <code>null</code>
   * @param reservedAt The moment of the reservation
   * @return Whether the key was free
   * @throws IllegalStateException If no transaction runs which covers this store
   * @throws SameCallIsRunningException If another transaction reserved the key at the same time
   */
  boolean reserveInTheRunningTransaction(
      String key,
      String context,
      Instant reservedAt);

  /**
   * Deletes a key which {@link #reserveInTheRunningTransaction} just reserved, in the same
   * transaction. It is called where the work failed. Whoever catches that failure may commit, and
   * then the key must not stay without its work.
   *
   * @param key The key as it was reserved
   */
  void takeBackInTheRunningTransaction(
      String key);

  /**
   * Deletes the keys which the application brought and which are older than the given moment.
   *
   * @param reservedBefore The moment
   * @return The number of reservations deleted
   */
  long deleteKeysOfTheApplication(
      Instant reservedBefore);

  /**
   * Deletes the keys which VanillaBP built and which are older than the given moment. They start
   * with {@link #PREFIX_OF_VANILLABP}, whoever handed them in.
   *
   * @param reservedBefore The moment
   * @return The number of reservations deleted
   */
  long deleteKeysOfVanillaBp(
      Instant reservedBefore);

  /**
   * The refusal of a call which needs a transaction where none runs. It is here, so all stores say
   * the same.
   *
   * @param whatIsWrong What the store found
   * @return The exception to throw
   */
  static IllegalStateException noTransactionToJoin(
      final String whatIsWrong) {

    return new IllegalStateException(
        """
            %s With IdempotentCalls.Guarantee.AT_LEAST_ONCE the key is reserved in the running \
            transaction, so it goes away if the work is rolled back. Either
            - open a transaction around the call, for example with @Transactional on the method \
            which makes it. It has to cover the database of the reservation. Or
            - use IdempotentCalls.Guarantee.AT_MOST_ONCE. The key is then reserved in a transaction \
            of its own, and a failure of the work does not take it back."""
            .formatted(whatIsWrong));

  }

  /**
   * What the loser of two calls with the same key gets.
   *
   * @param key The key both calls use
   * @param cause What the database said
   * @return The exception to throw
   */
  static SameCallIsRunningException sameCallIsRunning(
      final String key,
      final Throwable cause) {

    return new SameCallIsRunningException(
        """
            Another transaction reserved the key '%s' at the same moment, so the same call runs \
            twice right now! This one lost and has to roll back. Try again later: the call is then \
            answered as a repetition, or it runs if the other one failed."""
            .formatted(key), cause);

  }

  /**
   * What a call gets which reserves in a transaction of its own, where another transaction holds
   * the key and does not end in time.
   *
   * @param key The key both calls use
   * @param cause What the database said
   * @return The exception to throw
   */
  static SameCallIsRunningException sameCallHoldsTheKey(
      final String key,
      final Throwable cause) {

    return new SameCallIsRunningException(
        """
            Another transaction holds the key '%s' and did not end in time, so the same call runs \
            right now! This one reserved nothing and did no work. Try again later: the call is then \
            answered as a repetition, or it runs if the other one failed."""
            .formatted(key), cause);

  }

}
