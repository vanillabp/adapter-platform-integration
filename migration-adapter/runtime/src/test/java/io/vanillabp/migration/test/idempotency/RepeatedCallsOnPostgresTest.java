package io.vanillabp.migration.test.idempotency;

import static io.vanillabp.integration.spi.IdempotentCalls.Guarantee.AT_LEAST_ONCE;
import static io.vanillabp.integration.spi.IdempotentCalls.Guarantee.AT_MOST_ONCE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import io.vanillabp.integration.adapter.migration.config.IdempotencyProperties;
import io.vanillabp.integration.adapter.migration.idempotency.JdbcIdempotentCallStore;
import io.vanillabp.integration.adapter.migration.idempotency.StoredIdempotentCalls;
import io.vanillabp.integration.spi.SameCallIsRunningException;
import io.vanillabp.integration.test.utils.Await;
import io.vanillabp.integration.test.utils.ContainerImages;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * Two calls with one key at the same time, on PostgreSQL. A violated key ends the transaction
 * there, unlike on H2, so nothing after it can commit.
 */
@ExtendWith(SuppressOutputExtension.class)
public class RepeatedCallsOnPostgresTest {

  private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
      DockerImageName.parse(ContainerImages.POSTGRESQL));

  @BeforeAll
  static void startPostgres() {

    POSTGRES.start();

  }

  @AfterAll
  static void stopPostgres() {

    POSTGRES.stop();

  }

  private final TestConnections transaction = TestConnections
      .to(() -> DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));

  private final StoredIdempotentCalls calls = new StoredIdempotentCalls(
      new JdbcIdempotentCallStore(transaction, IdempotencyProperties.DEFAULT_TABLE), new IdempotencyProperties(), true, () -> null);

  private long count(
      final String fromAndWhere) {

    try {
      return transaction.outsideOfTheTransaction(connection -> {
        try (var statement = connection.createStatement(); var rows = statement
            .executeQuery("SELECT COUNT(*) FROM "
                + fromAndWhere)) {
          rows.next();
          return rows.getLong(1);
        }
      });
    } catch (final SQLException e) {
      throw new IllegalStateException(e);
    }

  }

  private final List<TestConnections> opened = new ArrayList<>(List.of(transaction));

  @AfterEach
  public void endTheTransactions() throws SQLException {

    for (final var connections : opened) {
      connections.endWhatIsLeft();
    }

  }

  @BeforeEach
  public void start() throws SQLException {

    calls.start();
    transaction.outsideOfTheTransaction(connection -> {
      try (var statement = connection.createStatement()) {
        return statement.executeUpdate("DELETE FROM "
            + IdempotencyProperties.DEFAULT_TABLE);
      }
    });

  }

  @Test
  @DisplayName("At least once: the second insert waits, meets the key, and its transaction is over")
  public void atLeastOnce() throws Exception {

    transaction.begin();
    assertTrue(calls.firstTimeForKey("key", AT_LEAST_ONCE));

    final var second = CompletableFuture.runAsync(() -> {
      try {
        transaction.begin();
        try {
          assertTrue(calls.firstTimeForKey("work of the loser", AT_LEAST_ONCE));
          assertThrows(SameCallIsRunningException.class, () -> calls.firstTimeForKey("key", AT_LEAST_ONCE));
          // nobody can go on in this transaction, even if the exception was caught inside of it
          assertThrows(RuntimeException.class, () -> calls.firstTimeForKey("another key", AT_LEAST_ONCE));
        } finally {
          transaction.rollback();
        }
      } catch (final SQLException e) {
        throw new IllegalStateException(e);
      }
    });
    Await
        .until(
            () -> count("pg_stat_activity WHERE wait_event_type = 'Lock' AND query LIKE 'INSERT INTO VANILLABP%'") > 0,
            "the second insert waits for the first transaction");
    transaction.commit();
    second.get(1, TimeUnit.MINUTES);

    assertEquals(1, count(IdempotencyProperties.DEFAULT_TABLE), "the loser left nothing behind");

  }

  @Test
  @DisplayName("At most once: a key which another transaction is about to commit counts as a repetition")
  public void atMostOnce() throws Exception {

    transaction.begin();
    assertTrue(calls.firstTimeForKey("key", AT_LEAST_ONCE));

    // it passes its read, because it cannot see the key yet, and then meets it with its insert
    final var second = CompletableFuture.supplyAsync(() -> calls.firstTimeForKey("key", AT_MOST_ONCE));
    Await
        .until(
            () -> count("pg_stat_activity WHERE wait_event_type = 'Lock' AND query LIKE 'INSERT INTO VANILLABP%'") > 0,
            "the second insert waits for the first transaction");
    transaction.commit();

    assertFalse(second.get(1, TimeUnit.MINUTES));
    assertEquals(1, count(IdempotencyProperties.DEFAULT_TABLE));

  }

  @Test
  @DisplayName("At least once: the key of a failed work goes, also where the insert and the delete are not committed yet")
  public void theWorkFails() throws Exception {

    transaction.begin();
    assertThrows(UnsupportedOperationException.class, () -> calls.onceForKey("key", AT_LEAST_ONCE, () -> {
      throw new UnsupportedOperationException();
    }, () -> "again"));
    assertEquals("worked", calls.onceForKey("key", AT_LEAST_ONCE, () -> "worked", () -> "again"));
    transaction.commit();
    assertEquals(1, count(IdempotencyProperties.DEFAULT_TABLE));

  }

  @Test
  @DisplayName("At least once: after a failed statement the key goes with the transaction, and the failure is passed on")
  public void aStatementOfTheWorkFails() throws Exception {

    transaction.begin();
    final var failure = assertThrows(
        IllegalStateException.class,
        () -> calls.onceForKey("key", AT_LEAST_ONCE, () -> {
          try (var statement = transaction.acquire().createStatement()) {
            return "worked "
                + statement.executeUpdate("DELETE FROM NO_SUCH_TABLE");
          } catch (final SQLException e) {
            throw new IllegalStateException("the statement of the work", e);
          }
        }, () -> "again"));
    assertEquals("the statement of the work", failure.getMessage());
    assertEquals(1, failure.getSuppressed().length, "PostgreSQL refuses every further statement");
    transaction.rollback();

    assertEquals(0, count(IdempotencyProperties.DEFAULT_TABLE));

  }

  private TestConnections withTheSetting(
      final String setting) {

    final var connections = TestConnections.to(() -> {
      final var connection = DriverManager
          .getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
      try (var statement = connection.createStatement()) {
        statement.execute("SET %s".formatted(setting));
      }
      return connection;
    });
    opened.add(connections);
    return connections;

  }

  private static StoredIdempotentCalls on(
      final TestConnections connections) {

    return new StoredIdempotentCalls(
        new JdbcIdempotentCallStore(connections, IdempotencyProperties.DEFAULT_TABLE), new IdempotencyProperties(), true, () -> null);

  }

  @Test
  @DisplayName("The first call takes longer than lock_timeout: the second one hears that the same call runs")
  public void theFirstCallHoldsItsTransaction() throws Exception {

    transaction.begin();
    assertTrue(calls.firstTimeForKey("key", AT_LEAST_ONCE));

    final var second = withTheSetting("lock_timeout = '200ms'");
    second.begin();
    assertThrows(SameCallIsRunningException.class, () -> on(second).firstTimeForKey("key", AT_LEAST_ONCE));
    second.rollback();
    assertThrows(SameCallIsRunningException.class, () -> on(second).firstTimeForKey("key", AT_MOST_ONCE));

    transaction.rollback();
    assertTrue(on(second).firstTimeForKey("key", AT_MOST_ONCE), "nothing was reserved, and the first call failed");

  }

  @Test
  @DisplayName("A statement timeout and a transaction which failed before say nothing about another call")
  public void otherFailures() throws Exception {

    transaction.begin();
    assertTrue(calls.firstTimeForKey("key", AT_LEAST_ONCE));
    final var second = withTheSetting("statement_timeout = '200ms'");
    second.begin();
    final var tooSlow = assertThrows(
        IllegalStateException.class,
        () -> on(second).firstTimeForKey("key", AT_LEAST_ONCE));
    assertTrue(tooSlow.getMessage().contains("Could not reserve"), tooSlow.getMessage());

    final var failedBefore = assertThrows(
        IllegalStateException.class,
        () -> on(second).firstTimeForKey("another key", AT_LEAST_ONCE));
    assertTrue(failedBefore.getMessage().contains("Could not reserve"), failedBefore.getMessage());
    second.rollback();
    transaction.rollback();

  }

}
