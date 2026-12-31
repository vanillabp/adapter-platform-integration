package io.vanillabp.integration.spi;

/**
 * The same call runs in another transaction at this moment, and that one reserved the key
 * first. Only a call with {@link IdempotentCalls.Guarantee#AT_LEAST_ONCE} can meet this.
 * <p>
 * The transaction of this call has to roll back, so do not catch the exception inside of it.
 * Some databases ended the transaction already. After the rollback, a retry finds out what
 * became of the other call. An API answers with the HTTP status 409 (Conflict).
 */
public class SameCallIsRunningException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /**
   * Built by the store which holds the reservations.
   *
   * @param message Which call it is, and what to do
   * @param cause What the database said
   */
  public SameCallIsRunningException(
      final String message,
      final Throwable cause) {

    super(message, cause);

  }

}
