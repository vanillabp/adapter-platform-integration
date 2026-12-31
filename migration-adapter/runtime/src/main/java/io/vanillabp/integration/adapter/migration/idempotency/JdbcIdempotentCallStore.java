package io.vanillabp.integration.adapter.migration.idempotency;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;

import io.vanillabp.integration.adapter.migration.config.PhaseTwoOutboxProperties;
import io.vanillabp.integration.adapter.migration.jdbc.JdbcDialect;
import io.vanillabp.integration.adapter.migration.jdbc.JdbcFailures;
import io.vanillabp.integration.adapter.migration.jdbc.JdbcSchema;
import io.vanillabp.integration.adapter.migration.jdbc.UtcTimestamps;
import lombok.extern.slf4j.Slf4j;

/**
 * The reservations in a relational database, for both platforms. A row is written once and never
 * changed.
 */
@Slf4j
public class JdbcIdempotentCallStore implements IdempotentCallStore {

  private static final String SELECT = "SELECT 1 FROM %s WHERE CALL_KEY = ?";

  private static final String INSERT = "INSERT INTO %s (CALL_KEY, RECORDED_AT, CONTEXT) VALUES (?, ?, ?)";

  private static final String TAKE_BACK = "DELETE FROM %s WHERE CALL_KEY = ?";

  private static final String DELETE_KEYS_OF_VANILLABP = "DELETE FROM %%s WHERE RECORDED_AT < ? AND CALL_KEY LIKE '%s%%%%'"
      .formatted(PREFIX_OF_VANILLABP);

  private static final String DELETE_KEYS_OF_THE_APPLICATION = "DELETE FROM %%s WHERE RECORDED_AT < ? AND CALL_KEY NOT LIKE '%s%%%%'"
      .formatted(PREFIX_OF_VANILLABP);

  private final JdbcIdempotentCallConnections connections;

  private final String tableName;

  /**
   * The table was missing when the application started. It is <code>null</code> as soon as the
   * table is there.
   */
  private volatile String howToCreateTheMissingTable;

  /**
   * Builds the store, and nothing more.
   *
   * @param connections How the platform hands out connections
   * @param tableName The table
   */
  public JdbcIdempotentCallStore(
      final JdbcIdempotentCallConnections connections,
      final String tableName) {

    this.connections = connections;
    this.tableName = tableName;

  }

  @Override
  public String describe() {

    return "table '%s'".formatted(tableName);

  }

  @Override
  public void prepare(
      final boolean createSchema) {

    try {
      final var ddl = connections
          .outsideOfTheTransaction(connection -> JdbcSchema.tableExists(connection, tableName)
              ? null
              : createTable(connection));
      if (ddl == null) {
        return;
      }
      if (createSchema) {
        create(ddl);
        return;
      }
      howToCreateTheMissingTable = whatToDo(ddl);
      log.warn("{} Until then, every call of IdempotentCalls fails.", howToCreateTheMissingTable);
    } catch (final SQLException e) {
      throw new IllegalStateException(
          "Could not check whether the table '%s' exists!".formatted(tableName), e);
    }

  }

  private void create(
      final String ddl) throws SQLException {

    try {
      connections
          .outsideOfTheTransaction(connection -> {
            try (var statement = connection.createStatement()) {
              for (final var single : ddl.split(";\n")) {
                statement.executeUpdate(single);
              }
            }
            return committed(connection, null);
          });
    } catch (final SQLException e) {
      if (tableIsThere()) {
        // another instance started at the same moment and was faster
        return;
      }
      throw new IllegalStateException(
          """
              Could not create the table '%s'! Set '%s' to 'false' and create the table yourself if \
              the DDL does not fit your database. VanillaBP tried:
              %s"""
              .formatted(tableName, PhaseTwoOutboxProperties.CREATE_SCHEMA_PROPERTY, ddl), e);
    }

  }

  private boolean tableIsThere() throws SQLException {

    // a connection of its own, because the failed statement may have ended the transaction of the
    // first one
    return connections
        .outsideOfTheTransaction(connection -> JdbcSchema.tableExistsQuietly(connection, tableName));

  }

  private String whatToDo(
      final String ddl) {

    return """
        The table '%s' does not exist, and '%s' is 'false'! This application injects \
        IdempotentCalls, which keeps the keys of its calls there. Either
        - apply the current schema of VanillaBP with your migration tool: the artifact \
        'io.vanillabp:vanillabp-schema' ships the Liquibase changelog \
        'vanillabp/schema/changelog.xml' and the SQL generated from it for Flyway, or
        - create the table yourself:
        %s"""
        .formatted(tableName, PhaseTwoOutboxProperties.CREATE_SCHEMA_PROPERTY, ddl);

  }

  /**
   * Refuses a call while the table is missing. It asks again each time, so nobody has to restart
   * the application after the table was created.
   */
  private void refuseWithoutTable() {

    final var missing = howToCreateTheMissingTable;
    if (missing == null) {
      return;
    }
    try {
      if (tableIsThere()) {
        howToCreateTheMissingTable = null;
        return;
      }
    } catch (final SQLException e) {
      throw new IllegalStateException(missing, e);
    }
    throw new IllegalStateException(missing);

  }

  @Override
  public boolean reserveInATransactionOfItsOwn(
      final String key,
      final String context,
      final Instant reservedAt) {

    refuseWithoutTable();
    try {
      return connections
          .outsideOfTheTransaction(connection -> {
            if (isReserved(connection, key)) {
              return false;
            }
            try {
              insert(connection, key, context, reservedAt);
              return committed(connection, true);
            } catch (final SQLException e) {
              if (!connection.getAutoCommit()) {
                connection.rollback();
              }
              if (JdbcFailures.isDuplicateKey(e) && isReserved(connection, key)) {
                // somebody else reserved it between the two statements. Nothing else is in this
                // transaction, so nothing is lost, and the answer is the one of a repetition. The
                // key is read again, because a table which somebody built may have other rules, and
                // a database reports those the same way
                return false;
              }
              throw e;
            }
          });
    } catch (final SQLException e) {
      if (JdbcFailures.isHeldUpByAnotherTransaction(e)) {
        // a call with AT_LEAST_ONCE holds the key in its running transaction. Nobody knows yet
        // whether it commits, so this is neither the first call nor a repetition
        throw IdempotentCallStore.sameCallHoldsTheKey(key, e);
      }
      throw couldNotReserve(key, e);
    }

  }

  @Override
  public boolean reserveInTheRunningTransaction(
      final String key,
      final String context,
      final Instant reservedAt) {

    refuseWithoutTable();
    Connection connection = null;
    try {
      connection = connections.acquire();
      if (connection.getAutoCommit()) {
        throw IdempotentCallStore
            .noTransactionToJoin(
                "The running transaction does not cover the database of the table '%s'!".formatted(tableName));
      }
      if (isReserved(connection, key)) {
        return false;
      }
      // two calls with one key can both get here. The second insert waits for the first
      // transaction and then meets the unique key. There is NO savepoint behind it, unlike in the
      // delivery log. The other call won, so everything this transaction did has to go. On
      // PostgreSQL the violated key ended the transaction anyway, and a savepoint would only bring
      // back a transaction which must not commit
      insert(connection, key, context, reservedAt);
      return true;
    } catch (final SQLException e) {
      // the first call may hold its transaction longer than the database lets this one wait. On a
      // database whose readers wait too, the read above can already meet that
      if (JdbcFailures.isDuplicateKey(e) || JdbcFailures.isHeldUpByAnotherTransaction(e)) {
        throw IdempotentCallStore.sameCallIsRunning(key, e);
      }
      throw couldNotReserve(key, e);
    } finally {
      release(connection);
    }

  }

  @Override
  public void takeBackInTheRunningTransaction(
      final String key) {

    Connection connection = null;
    try {
      connection = connections.acquire();
      try (var statement = connection.prepareStatement(TAKE_BACK.formatted(tableName))) {
        statement.setString(1, key);
        statement.executeUpdate();
      }
    } catch (final SQLException e) {
      throw new IllegalStateException(
          "Could not take back the key '%s' in table '%s'!".formatted(key, tableName), e);
    } finally {
      release(connection);
    }

  }

  @Override
  public long deleteKeysOfTheApplication(
      final Instant reservedBefore) {

    return delete(DELETE_KEYS_OF_THE_APPLICATION, reservedBefore);

  }

  @Override
  public long deleteKeysOfVanillaBp(
      final Instant reservedBefore) {

    return delete(DELETE_KEYS_OF_VANILLABP, reservedBefore);

  }

  private long delete(
      final String statementText,
      final Instant reservedBefore) {

    if (howToCreateTheMissingTable != null) {
      return 0;
    }
    try {
      return connections
          .outsideOfTheTransaction(connection -> {
            try (var statement = connection.prepareStatement(statementText.formatted(tableName))) {
              UtcTimestamps.write(statement, 1, reservedBefore);
              return committed(connection, (long) statement.executeUpdate());
            }
          });
    } catch (final SQLException e) {
      throw new IllegalStateException(
          "Could not delete the expired keys from table '%s'!".formatted(tableName), e);
    }

  }

  private boolean isReserved(
      final Connection connection,
      final String key) throws SQLException {

    try (var statement = connection.prepareStatement(SELECT.formatted(tableName))) {
      statement.setString(1, key);
      try (var found = statement.executeQuery()) {
        return found.next();
      }
    }

  }

  private void insert(
      final Connection connection,
      final String key,
      final String context,
      final Instant reservedAt) throws SQLException {

    try (var statement = connection.prepareStatement(INSERT.formatted(tableName))) {
      statement.setString(1, key);
      UtcTimestamps.write(statement, 2, reservedAt);
      statement.setString(3, context);
      statement.executeUpdate();
    }

  }

  /**
   * Commits where the pool does not do it after each statement.
   */
  private static <T> T committed(
      final Connection connection,
      final T result) throws SQLException {

    if (!connection.getAutoCommit()) {
      connection.commit();
    }
    return result;

  }

  private RuntimeException couldNotReserve(
      final String key,
      final SQLException e) {

    return new IllegalStateException(
        "Could not reserve the key '%s' in table '%s'!".formatted(key, tableName), e);

  }

  private void release(
      final Connection connection) {

    if (connection == null) {
      return;
    }
    try {
      connections.release(connection);
    } catch (final SQLException e) {
      log.warn("Could not release the connection used for the table '{}'", tableName, e);
    }

  }

  /**
   * The statements which create the table and the index the cleanup reads by. The type of the
   * moment differs per database, as in the other stores of VanillaBP. The
   * <code>TIMESTAMP</code> of SQL Server is a row version, and the one of MySQL ends in 2038.
   * <p>
   * The key needs a binary collation on MySQL, MariaDB and SQL Server. Their default looks at
   * "A" and "a" as the same letter, so two calls would share one key. The other databases compare
   * byte by byte, unless somebody created the database with another rule.
   */
  private String createTable(
      final Connection connection) throws SQLException {

    final var dialect = JdbcDialect.of(connection);
    final var collationOfTheKey = switch (dialect) {
      case SQL_SERVER -> " COLLATE Latin1_General_100_BIN2";
      case MYSQL -> " CHARACTER SET utf8mb4 COLLATE utf8mb4_bin";
      default -> "";
    };
    final var timestampType = switch (dialect) {
      case SQL_SERVER -> "DATETIME2";
      case MYSQL -> "DATETIME(6)";
      default -> "TIMESTAMP";
    };
    return """
        CREATE TABLE %s (CALL_KEY VARCHAR(%d)%s NOT NULL PRIMARY KEY, RECORDED_AT %s NOT NULL, \
        CONTEXT VARCHAR(%d));
        CREATE INDEX %s_AGE ON %s (RECORDED_AT)"""
        .formatted(
            tableName,
            StoredIdempotentCalls.MAX_KEY_LENGTH,
            collationOfTheKey,
            timestampType,
            StoredIdempotentCalls.MAX_CONTEXT_LENGTH,
            tableName,
            tableName);

  }

}
