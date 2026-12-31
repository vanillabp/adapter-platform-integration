package io.vanillabp.migration.test.idempotency;

import java.sql.Connection;
import java.sql.SQLException;

import io.vanillabp.integration.adapter.migration.idempotency.IdempotentCallStore;
import io.vanillabp.integration.adapter.migration.idempotency.JdbcIdempotentCallConnections;

/**
 * The two kinds of connection of the JDBC store, without a platform. A test opens and ends the
 * transaction itself.
 */
public final class TestConnections implements JdbcIdempotentCallConnections {

  /**
   * Opens a connection which commits each statement.
   */
  @FunctionalInterface
  public interface Database {

    /**
     * @return A new connection
     * @throws SQLException If it cannot be opened
     */
    Connection connect() throws SQLException;

  }

  private final Database database;

  private final ThreadLocal<Connection> running = new ThreadLocal<>();

  private TestConnections(
      final Database database) {

    this.database = database;

  }

  public static TestConnections to(
      final Database database) {

    return new TestConnections(database);

  }

  /**
   * Rolls back a transaction which a failed test left open. Another test would wait for its locks.
   */
  void endWhatIsLeft() throws SQLException {

    if (running.get() != null) {
      rollback();
    }

  }

  void begin() throws SQLException {

    final var connection = database.connect();
    connection.setAutoCommit(false);
    running.set(connection);

  }

  void commit() throws SQLException {

    try (var connection = running.get()) {
      running.remove();
      connection.commit();
    }

  }

  void rollback() throws SQLException {

    try (var connection = running.get()) {
      running.remove();
      connection.rollback();
    }

  }

  /**
   * Stands for a transaction which another database runs: the connection commits on its own.
   */
  void beginElsewhere() throws SQLException {

    running.set(database.connect());

  }

  @Override
  public Connection acquire() {

    final var connection = running.get();
    if (connection == null) {
      throw IdempotentCallStore.noTransactionToJoin("No transaction is active!");
    }
    return connection;

  }

  @Override
  public void release(
      final Connection connection) {

    // the end of the transaction closes it

  }

  @Override
  public <T> T outsideOfTheTransaction(
      final Work<T> work) throws SQLException {

    try (var connection = database.connect()) {
      return work.on(connection);
    }

  }

}
