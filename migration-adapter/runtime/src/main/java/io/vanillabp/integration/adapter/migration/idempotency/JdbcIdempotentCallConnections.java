package io.vanillabp.integration.adapter.migration.idempotency;

import java.sql.Connection;
import java.sql.SQLException;

import io.vanillabp.integration.adapter.migration.delivery.JdbcConnectionAccess;

/**
 * How a platform hands out the two kinds of connection which {@link JdbcIdempotentCallStore}
 * needs. {@link #acquire()} is the one of the running transaction.
 */
public interface JdbcIdempotentCallConnections extends JdbcConnectionAccess {

  /**
   * Work on one connection.
   *
   * @param <T> The type of the result
   */
  @FunctionalInterface
  interface Work<T> {

    /**
     * Does the work.
     *
     * @param connection The connection
     * @return The result
     * @throws SQLException If a statement fails
     */
    T on(
        Connection connection) throws SQLException;

  }

  /**
   * A connection which takes part in the running transaction.
   *
   * @return The connection
   * @throws SQLException If no connection can be acquired
   * @throws IllegalStateException If no transaction runs
   */
  @Override
  Connection acquire() throws SQLException;

  /**
   * Runs the work on a connection which does not belong to the transaction of this thread. The
   * platform only provides the connection and closes it. The store commits.
   *
   * @param <T> The type of the result
   * @param work The work
   * @return Its result
   * @throws SQLException If the work or the connection fails
   */
  <T> T outsideOfTheTransaction(
      Work<T> work) throws SQLException;

}
