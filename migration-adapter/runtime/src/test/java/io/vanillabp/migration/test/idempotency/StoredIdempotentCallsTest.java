package io.vanillabp.migration.test.idempotency;

import static io.vanillabp.integration.spi.IdempotentCalls.Guarantee.AT_LEAST_ONCE;
import static io.vanillabp.integration.spi.IdempotentCalls.Guarantee.AT_MOST_ONCE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.vanillabp.integration.adapter.migration.config.IdempotencyProperties;
import io.vanillabp.integration.adapter.migration.delivery.TaskDeliveryRetentionCleanup;
import io.vanillabp.integration.adapter.migration.idempotency.JdbcIdempotentCallStore;
import io.vanillabp.integration.adapter.migration.idempotency.RunningCall;
import io.vanillabp.integration.adapter.migration.idempotency.StoredIdempotentCalls;
import io.vanillabp.integration.adapter.spi.workflowtask.TaskInvocationContext;
import io.vanillabp.integration.spi.SameCallIsRunningException;
import io.vanillabp.integration.test.utils.Await;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * What {@link io.vanillabp.integration.spi.IdempotentCalls} promises, on H2 and without a platform.
 */
@ExtendWith(SuppressOutputExtension.class)
public class StoredIdempotentCallsTest {

  private final String database = "calls-"
      + UUID.randomUUID();

  private final TestConnections transaction = TestConnections.to(this::connect);

  private final AtomicInteger work = new AtomicInteger();

  private StoredIdempotentCalls calls;

  private Connection connect() throws SQLException {

    return DriverManager.getConnection("jdbc:h2:mem:%s;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=20000".formatted(database), "sa",
        "");

  }

  private StoredIdempotentCalls calls(
      final Duration retention,
      final boolean createSchema,
      final TaskDeliveryRetentionCleanup cleanup) {

    return new StoredIdempotentCalls(
        new JdbcIdempotentCallStore(transaction, IdempotencyProperties.DEFAULT_TABLE), keptFor(
            retention), createSchema, () -> cleanup);

  }

  private ListAppender<ILoggingEvent> log;

  private static Logger logger() {

    return (Logger) LoggerFactory.getLogger(StoredIdempotentCalls.class.getPackageName());

  }

  private String logged() {

    return log.list
        .stream()
        .map(ILoggingEvent::getFormattedMessage)
        .collect(Collectors.joining("\n"));

  }

  private final List<TestConnections> opened = new ArrayList<>(List.of(transaction));

  @AfterEach
  public void endTheTransactions() throws SQLException {

    for (final var connections : opened) {
      connections.endWhatIsLeft();
    }

  }

  @AfterEach
  public void stopListening() {

    logger().detachAppender(log);
    logger().setLevel(null);

  }

  private static IdempotencyProperties keptFor(
      final Duration retention) {

    final var properties = new IdempotencyProperties();
    properties.setRetention(retention);
    return properties;

  }

  @BeforeEach
  public void start() {

    log = new ListAppender<>();
    log.start();
    logger().addAppender(log);
    logger().setLevel(Level.INFO);

    calls = calls(Duration.ofHours(24), true, null);
    calls.start();

  }

  private String work() {

    return "worked "
        + work.incrementAndGet();

  }

  private long rows() throws SQLException {

    try (var connection = connect(); var statement = connection.createStatement(); var rows = statement
        .executeQuery("SELECT COUNT(*) FROM "
            + IdempotencyProperties.DEFAULT_TABLE)) {
      rows.next();
      return rows.getLong(1);
    }

  }

  private void waitForABlockedInsert() {

    Await.until(() -> {
      try (var connection = connect(); var statement = connection.createStatement(); var blocked = statement
          .executeQuery(
              "SELECT 1 FROM INFORMATION_SCHEMA.SESSIONS WHERE EXECUTING_STATEMENT LIKE 'INSERT INTO VANILLABP_IDEMPOTENT_CALL%'")) {
        return blocked.next();
      } catch (final SQLException e) {
        throw new IllegalStateException(e);
      }
    }, "the second insert waits for the first transaction");

  }

  private String column(
      final String column) throws SQLException {

    try (var connection = connect(); var statement = connection.createStatement(); var rows = statement
        .executeQuery("SELECT %s FROM %s".formatted(column, IdempotencyProperties.DEFAULT_TABLE))) {
      rows.next();
      return rows.getString(1);
    }

  }

  /**
   * One delivery of a task as an adapter builds it.
   */
  private static TaskInvocationContext task(
      final String repetitionId) {

    return new TaskInvocationContext() {

      @Override
      public String getAdapterId() {
        return "bpms";
      }

      @Override
      public String getTaskDefinition() {
        return "chargeCard";
      }

      @Override
      public String getWorkflowAggregateId() {
        return "4711";
      }

      @Override
      public String getRepetitionId() {
        return repetitionId;
      }

    };

  }

  @Test
  @DisplayName("At least once: a repeated key takes the way of a repetition")
  public void atLeastOnceRepeated() throws Exception {

    transaction.begin();
    assertEquals("worked 1", calls.onceForKey("key", AT_LEAST_ONCE, this::work, () -> "again"));
    // the same transaction sees its own reservation
    assertEquals("again", calls.onceForKey("key", AT_LEAST_ONCE, this::work, () -> "again"));
    transaction.commit();

    transaction.begin();
    assertEquals("again", calls.onceForKey("key", AT_LEAST_ONCE, this::work, () -> "again"));
    assertTrue(calls.firstTimeForKey("other key", AT_LEAST_ONCE));
    transaction.commit();
    assertEquals(2, rows());

  }

  @Test
  @DisplayName("At least once: a rollback takes the reservation with it, so the work runs again")
  public void atLeastOnceRolledBack() throws Exception {

    transaction.begin();
    assertTrue(calls.firstTimeForKey("key", AT_LEAST_ONCE));
    transaction.rollback();

    transaction.begin();
    assertTrue(calls.firstTimeForKey("key", AT_LEAST_ONCE));
    transaction.commit();

  }

  @Test
  @DisplayName("At least once: without a transaction which covers the store the call fails and says what to do")
  public void atLeastOnceWithoutATransaction() throws Exception {

    final var none = assertThrows(IllegalStateException.class, () -> calls.firstTimeForKey("key", AT_LEAST_ONCE))
        .getMessage();
    assertTrue(none.contains("@Transactional"), none);
    assertTrue(none.contains("AT_MOST_ONCE"), none);

    transaction.beginElsewhere();
    final var elsewhere = assertThrows(IllegalStateException.class, () -> calls.firstTimeForKey("key", AT_LEAST_ONCE))
        .getMessage();
    assertTrue(elsewhere.contains("does not cover the database"), elsewhere);
    assertEquals(0, rows());

  }

  @Test
  @DisplayName("At least once: of two callers at the same time one wins, and the other one has to roll back")
  public void atLeastOnceAtTheSameTime() throws Exception {

    transaction.begin();
    assertTrue(calls.firstTimeForKey("key", AT_LEAST_ONCE));

    final var second = CompletableFuture.supplyAsync(() -> {
      try {
        transaction.begin();
        try {
          return assertThrows(
              SameCallIsRunningException.class,
              () -> calls.firstTimeForKey("key", AT_LEAST_ONCE));
        } finally {
          transaction.rollback();
        }
      } catch (final SQLException e) {
        throw new IllegalStateException(e);
      }
    });
    // the second insert waits for this transaction. The commit has to come after that, because a
    // read after the commit would find the key and answer as a repetition
    waitForABlockedInsert();
    transaction.commit();

    final var refused = second.get(10, TimeUnit.SECONDS);
    assertTrue(refused.getMessage().contains("'key'"), refused.getMessage());
    assertEquals(1, rows());

  }

  @Test
  @DisplayName("At most once: neither an exception of the work nor a rollback takes the reservation back")
  public void atMostOnceIsKept() throws Exception {

    transaction.begin();
    assertThrows(UnsupportedOperationException.class, () -> calls.onceForKey("key", AT_MOST_ONCE, () -> {
      throw new UnsupportedOperationException();
    }, () -> "again"));
    transaction.rollback();

    assertEquals("again", calls.onceForKey("key", AT_MOST_ONCE, this::work, () -> "again"));
    assertEquals(0, work.get());

  }

  @Test
  @DisplayName("At most once: a second caller does not wait for the first one")
  public void atMostOnceWhileTheFirstOneRuns() throws Exception {

    final var answer = calls
        .onceForKey(
            "key",
            AT_MOST_ONCE,
            () -> CompletableFuture
                .supplyAsync(() -> calls.onceForKey("key", AT_MOST_ONCE, this::work, () -> "still running"))
                .join(),
            () -> "again");

    assertEquals("still running", answer);
    assertEquals(0, work.get());

  }

  @Test
  @DisplayName("At most once: of many callers at the same time exactly one works")
  public void atMostOnceAtTheSameTime() throws Exception {

    final var callers = new CompletableFuture<?>[16];
    final var go = new CountDownLatch(1);
    for (var i = 0; i < callers.length; i++) {
      callers[i] = CompletableFuture.runAsync(() -> {
        try {
          go.await();
        } catch (final InterruptedException e) {
          throw new IllegalStateException(e);
        }
        calls.onceForKey("key", AT_MOST_ONCE, this::work, () -> "again");
      });
    }
    go.countDown();
    CompletableFuture.allOf(callers).get(30, TimeUnit.SECONDS);

    assertEquals(1, work.get());
    assertEquals(1, rows());

  }

  @Test
  @DisplayName("A task: a retry is recognised, and the next round of a loop is a new call")
  public void aLoop() {

    for (final var delivery : new String[]{
        "round-1", "round-1", "round-2"
    }) {
      try (var running = RunningCall.ofTask("module", "Process", task(delivery))) {
        calls.once("charge", AT_MOST_ONCE, this::work, () -> "again");
      }
    }

    assertEquals(2, work.get());

  }

  @Test
  @DisplayName("A task whose BPMS cannot tell a retry from a round: a skipped call is a WARN")
  public void aLoopNobodyCanTellApart() throws Exception {

    try (var running = RunningCall.ofTask("module", "Process", task(null))) {
      assertTrue(calls.firstTime("charge", AT_MOST_ONCE));
    }
    assertFalse(logged().contains("was skipped"), "the first call has nothing to warn about");

    try (var running = RunningCall.ofTask("module", "Process", task(null))) {
      assertFalse(calls.firstTime("charge", AT_MOST_ONCE));
      // the way out which the message names
      assertTrue(calls.firstTime("charge-2", AT_MOST_ONCE));
    }
    assertTrue(logged().contains("The call 'charge' was skipped"), logged());
    assertTrue(logged().contains("may be a retry of the same task, or another round"), logged());

    transaction.begin();
    try (var running = RunningCall.ofTask("module", "Process", task(null))) {
      assertTrue(calls.firstTime("save", AT_LEAST_ONCE));
    }
    transaction.commit();
    transaction.begin();
    try (var running = RunningCall.ofTask("module", "Process", task(null))) {
      assertFalse(calls.firstTime("save", AT_LEAST_ONCE));
    }
    transaction.rollback();
    assertTrue(logged().contains("most likely another round"), logged());

  }

  @Test
  @DisplayName("One name used twice in one method is refused, nested or one after the other")
  public void oneNameTwice() {

    try (var running = RunningCall.ofTask("module", "Process", task("job-1"))) {

      final var nested = assertThrows(IllegalStateException.class, () -> calls
          .once(
              "charge",
              AT_MOST_ONCE,
              () -> calls.once("charge", AT_MOST_ONCE, this::work, () -> "again"),
              () -> "again"))
          .getMessage();
      assertTrue(nested.contains("'charge'"), nested);
      assertEquals(0, work.get());

      assertTrue(calls.firstTime("mail", AT_MOST_ONCE));
      assertThrows(IllegalStateException.class, () -> calls.firstTime("mail", AT_MOST_ONCE));
      // a different name inside is fine
      assertEquals(
          "worked 1",
          calls.once("outer", AT_MOST_ONCE, () -> calls.once("inner", AT_MOST_ONCE, this::work, () -> "again"),
              () -> "again"));
    }

  }

  @Test
  @DisplayName("At most once: a method which catches the failure may ask again, and the work is not repeated")
  public void aMethodAsksAgainAtMostOnce() {

    try (var running = RunningCall.ofTask("module", "Process", task("job-1"))) {
      assertThrows(UnsupportedOperationException.class, () -> calls.once("charge", AT_MOST_ONCE, () -> {
        throw new UnsupportedOperationException();
      }, () -> "again"));
      assertEquals("again", calls.once("charge", AT_MOST_ONCE, this::work, () -> "again"));
      // a call which could not reserve anything did not use up its name either
      assertThrows(IllegalStateException.class, () -> calls.firstTime("save", AT_LEAST_ONCE));
      assertTrue(calls.firstTime("save", AT_MOST_ONCE));
    }

  }

  @Test
  @DisplayName("The store shows a person what a key was built from, also where the key is hashed")
  public void whatTheRowSays() throws Exception {

    try (var running = RunningCall.ofTask("module-%s".formatted("ü".repeat(300)), "Process", task("job-1"))) {
      calls.firstTime("charge", AT_MOST_ONCE);
    }

    assertTrue(column("CALL_KEY").startsWith("vanillabp|sha256:"));
    final var context = column("CONTEXT");
    assertTrue(context.startsWith("vanillabp|task|module-üü"), context);
    assertTrue(context.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 255, context);
    assertFalse(context.contains("�"), "no character is cut in half");

  }

  @Test
  @DisplayName("A key of the application is stored as it is, and nothing is said about it")
  public void aKeyOfTheApplication() throws Exception {

    calls.firstTimeForKey("start/4711", AT_MOST_ONCE);

    assertEquals("start/4711", column("CALL_KEY"));
    assertNull(column("CONTEXT"));

  }

  @Test
  @DisplayName("A call without a key, a name or a guarantee is refused")
  public void somethingIsMissing() {

    assertThrows(IllegalArgumentException.class, () -> calls.firstTimeForKey(null, AT_MOST_ONCE));
    assertThrows(IllegalArgumentException.class, () -> calls.firstTimeForKey(" ", AT_MOST_ONCE));
    assertThrows(IllegalArgumentException.class, () -> calls.firstTime("", AT_MOST_ONCE));
    assertThrows(IllegalArgumentException.class, () -> calls.keyOf(null));
    assertThrows(IllegalArgumentException.class, () -> calls.firstTimeForKey("key", null));

  }

  @Test
  @DisplayName("The retention removes an old reservation, by the timer of the delivery log")
  public void theRetention() throws Exception {

    final var deliveryCleanups = new AtomicInteger();
    final var cleanup = new TaskDeliveryRetentionCleanup(
        "deliveries", Duration.ofDays(7), Duration.ofDays(30), deliveryCleanups::incrementAndGet, () -> {
        });
    final var joined = calls(Duration.ofHours(24), true, cleanup);
    joined.start();
    calls.firstTimeForKey("old", AT_MOST_ONCE);
    joined.firstTimeForKey("young", AT_MOST_ONCE);
    try (var connection = connect(); var statement = connection.createStatement()) {
      statement
          .executeUpdate("UPDATE %s SET RECORDED_AT = DATEADD(HOUR, -30, RECORDED_AT) WHERE CALL_KEY = 'old'"
              .formatted(IdempotencyProperties.DEFAULT_TABLE));
    }

    cleanup.cleanUpWhereSomethingWasRecorded();

    assertEquals(1, rows());
    assertEquals("young", column("CALL_KEY"));
    assertTrue(joined.firstTimeForKey("old", AT_MOST_ONCE), "after the retention the key is a new call");

  }

  @Test
  @DisplayName("PT0S keeps every key, so there is nothing to clean up")
  public void noRetention() throws Exception {

    final var cleanup = new TaskDeliveryRetentionCleanup(
        "deliveries", Duration.ofDays(7), Duration.ofDays(30), () -> {
        }, () -> {
        });
    final var forGood = calls(Duration.ZERO, true, cleanup);
    forGood.start();
    forGood.firstTimeForKey("key", AT_MOST_ONCE);

    cleanup.cleanUpWhereSomethingWasRecorded();

    assertEquals(1, rows());

  }

  @Test
  @DisplayName("A missing table does not end the start. The DDL is in the log, and the first call fails")
  public void theTableIsMissing() throws Exception {

    try (var connection = connect(); var statement = connection.createStatement()) {
      statement.executeUpdate("DROP TABLE "
          + IdempotencyProperties.DEFAULT_TABLE);
    }
    final var ownSchema = calls(Duration.ofHours(24), false, null);

    ownSchema.start();

    final var ddl = "CREATE TABLE VANILLABP_IDEMPOTENT_CALL (CALL_KEY VARCHAR(512) NOT NULL PRIMARY KEY, "
        + "RECORDED_AT TIMESTAMP NOT NULL, CONTEXT VARCHAR(255))";
    assertTrue(logged().contains(ddl), logged());
    final var refused = assertThrows(IllegalStateException.class, () -> ownSchema.firstTimeForKey("key", AT_MOST_ONCE))
        .getMessage();
    assertTrue(refused.contains(ddl), refused);
    assertEquals(0, ownSchema.deleteExpired());

    // somebody creates the table with the statement from the message. No restart is needed
    try (var connection = connect(); var statement = connection.createStatement()) {
      statement.executeUpdate(ddl);
    }
    assertTrue(ownSchema.firstTimeForKey("key", AT_MOST_ONCE));

  }

  @Test
  @DisplayName("A start says once where the keys go")
  public void theStartSaysWhereTheKeysGo() {

    calls(Duration.ofHours(24), true, null).start();
    calls.start();

    assertEquals(
        2,
        logged()
            .lines()
            .filter(line -> line.contains("recognised by their key in table 'VANILLABP_IDEMPOTENT_CALL'"))
            .filter(
                line -> line.contains("A key of the application is kept for PT24H ('vanillabp.idempotency.retention')"))
            .filter(line -> line.contains("built for a task for PT720H ('vanillabp.idempotency.task-retention')"))
            .count(),
        "one line per object, and the second start of one object says nothing");

  }

  @Test
  @DisplayName("A pool which does not commit by itself: the store commits each reservation of its own")
  public void aPoolWithoutAutoCommit() throws Exception {

    final var ofThePool = TestConnections.to(() -> {
      final var connection = connect();
      connection.setAutoCommit(false);
      return connection;
    });
    final var onThePool = new StoredIdempotentCalls(
        new JdbcIdempotentCallStore(ofThePool, "CALLS_OF_THE_POOL"), new IdempotencyProperties(), true, () -> null);

    onThePool.start();

    assertTrue(onThePool.firstTimeForKey("key", AT_MOST_ONCE));
    assertFalse(onThePool.firstTimeForKey("key", AT_MOST_ONCE));
    assertEquals(0, onThePool.deleteExpired());

  }

  @Test
  @DisplayName("A table which cannot be created ends the start and names the way out")
  public void theTableCannotBeCreated() {

    final var store = new JdbcIdempotentCallStore(transaction, "NOT A TABLE NAME");

    final var message = assertThrows(IllegalStateException.class, () -> store.prepare(true)).getMessage();

    assertTrue(message.contains("'vanillabp.outbox.create-schema'"), message);
    assertTrue(message.contains("CREATE TABLE NOT A TABLE NAME"), message);

  }

  @Test
  @DisplayName("A failure of the database is not taken for a repetition")
  public void theDatabaseFails() throws Exception {

    try (var connection = connect(); var statement = connection.createStatement()) {
      statement.executeUpdate("DROP TABLE "
          + IdempotencyProperties.DEFAULT_TABLE);
    }

    final var own = assertThrows(IllegalStateException.class, () -> calls.firstTimeForKey("key", AT_MOST_ONCE));
    assertTrue(own.getMessage().contains("Could not reserve the key 'key'"), own.getMessage());
    transaction.begin();
    final var running = assertThrows(IllegalStateException.class, () -> calls.firstTimeForKey("key", AT_LEAST_ONCE));
    transaction.rollback();
    assertTrue(running.getMessage().contains("Could not reserve the key 'key'"), running.getMessage());
    assertThrows(IllegalStateException.class, () -> calls.deleteExpired());

  }

  private void letTimePass(
      final int days) throws SQLException {

    try (var connection = connect(); var statement = connection.createStatement()) {
      statement
          .executeUpdate(
              "UPDATE %s SET RECORDED_AT = DATEADD(DAY, -%d, RECORDED_AT)"
                  .formatted(IdempotencyProperties.DEFAULT_TABLE, days));
    }

  }

  @Test
  @DisplayName("A task which comes back after its incident still finds its key, and an API caller does not")
  public void aTaskMayComeBackAfterDays() throws Exception {

    final var friday = task("job-1");
    try (var running = RunningCall.ofTask("module", "Process", friday)) {
      assertTrue(calls.firstTime("charge", AT_MOST_ONCE));
    }
    assertTrue(calls.firstTimeForKey("request-1", AT_MOST_ONCE));

    letTimePass(3);
    assertEquals(1, calls.deleteExpired());

    try (var running = RunningCall.ofTask("module", "Process", friday)) {
      assertFalse(calls.firstTime("charge", AT_MOST_ONCE), "the card was charged on Friday");
    }
    assertTrue(calls.firstTimeForKey("request-1", AT_MOST_ONCE));

    letTimePass(28);
    assertEquals(2, calls.deleteExpired());
    assertEquals(0, rows());

  }

  @Test
  @DisplayName("A key VanillaBP built is kept as one, also when a thread hands it in and when it is hashed")
  public void theKeySaysWhoBuiltIt() throws Exception {

    final String handedOver;
    try (var running = RunningCall.ofTask("module", "Process", task("job-1"))) {
      handedOver = calls.keyOf("charge");
    }
    final String handedOverAndHashed;
    try (var running = RunningCall.ofTask("module", "Process", task("job-%s".formatted("1".repeat(600))))) {
      handedOverAndHashed = calls.keyOf("charge");
    }
    assertTrue(handedOverAndHashed.contains("sha256:"), handedOverAndHashed);
    assertTrue(calls.firstTimeForKey(handedOver, AT_MOST_ONCE));
    assertTrue(calls.firstTimeForKey(handedOverAndHashed, AT_MOST_ONCE));

    letTimePass(3);

    assertEquals(0, calls.deleteExpired());
    // the method which built the key meets the reservation of the thread
    try (var running = RunningCall.ofTask("module", "Process", task("job-%s".formatted("1".repeat(600))))) {
      assertFalse(calls.firstTime("charge", AT_MOST_ONCE));
    }

  }

  @Test
  @DisplayName("Each period can be switched off, and the other one still deletes")
  public void onePeriodForGood() throws Exception {

    final var tasksForGood = keptFor(Duration.ofHours(1));
    tasksForGood.setTaskRetention(Duration.ZERO);
    final var requestsForGood = keptFor(Duration.ZERO);
    requestsForGood.setTaskRetention(Duration.ofDays(1));
    final var store = new JdbcIdempotentCallStore(transaction, IdempotencyProperties.DEFAULT_TABLE);
    try (var running = RunningCall.ofTask("module", "Process", task("job-1"))) {
      calls.firstTime("charge", AT_MOST_ONCE);
    }
    calls.firstTimeForKey("request-1", AT_MOST_ONCE);
    letTimePass(400);

    assertEquals(1, new StoredIdempotentCalls(store, tasksForGood, true, () -> null).deleteExpired());
    assertTrue(column("CALL_KEY").startsWith("vanillabp|"));
    assertTrue(calls.firstTimeForKey("request-1", AT_MOST_ONCE));
    letTimePass(400);
    assertEquals(1, new StoredIdempotentCalls(store, requestsForGood, true, () -> null).deleteExpired());
    assertEquals("request-1", column("CALL_KEY"));

  }

  @Test
  @DisplayName("Two keys which a database may take for equal are stored as two texts nobody can mix up")
  public void keysWhichADatabaseMayTakeForEqual() throws Exception {

    // an accent, a character outside of the code page of the column, and spaces at the end
    for (final var key : new String[]{
        "start/M\u00fcller/1", "start/\u6771\u4eac/1", "start/1 ", "start/1  "
    }) {
      assertTrue(calls.firstTimeForKey(key, AT_MOST_ONCE));
      final var stored = column("CALL_KEY");
      assertTrue(stored.matches("sha256:[0-9a-f]{64}"), stored);
      letTimePass(3);
      assertEquals(1, calls.deleteExpired());
    }
    assertTrue(calls.firstTimeForKey("start/1", AT_MOST_ONCE));
    assertEquals("start/1", column("CALL_KEY"), "a plain key stays readable");
    assertTrue(calls.firstTimeForKey("start/1 ", AT_MOST_ONCE));
    assertTrue(calls.firstTimeForKey("start/1  ", AT_MOST_ONCE));
    assertEquals(3, rows());

  }

  private String fails() {

    throw new UnsupportedOperationException("the work fails");

  }

  @Test
  @DisplayName("At least once: a method which catches the failure and tries again does the work")
  public void aMethodTriesAgainAtLeastOnce() throws Exception {

    transaction.begin();
    try (var running = RunningCall.ofTask("module", "Process", task("job-1"))) {
      assertThrows(
          UnsupportedOperationException.class,
          () -> calls.once("save", AT_LEAST_ONCE, this::fails, () -> "again"));
      assertEquals("worked 1", calls.once("save", AT_LEAST_ONCE, this::work, () -> "again"));
    }
    assertThrows(
        UnsupportedOperationException.class,
        () -> calls.onceForKey("key", AT_LEAST_ONCE, this::fails, () -> "again"));
    assertEquals("worked 2", calls.onceForKey("key", AT_LEAST_ONCE, this::work, () -> "again"));
    transaction.commit();

    transaction.begin();
    assertEquals("again", calls.onceForKey("key", AT_LEAST_ONCE, this::work, () -> "again"));
    transaction.rollback();

  }

  @Test
  @DisplayName("At least once: a failure which is caught and committed does not leave the key behind")
  public void aFailureIsCaughtAndCommitted() throws Exception {

    transaction.begin();
    try (var running = RunningCall.ofTask("module", "Process", task("job-1"))) {
      assertThrows(
          UnsupportedOperationException.class,
          () -> calls.once("save", AT_LEAST_ONCE, this::fails, () -> "again"));
    }
    assertThrows(
        UnsupportedOperationException.class,
        () -> calls.onceForKey("key", AT_LEAST_ONCE, this::fails, () -> "again"));
    transaction.commit();
    assertEquals(0, rows());

    transaction.begin();
    try (var running = RunningCall.ofTask("module", "Process", task("job-1"))) {
      assertEquals("worked 1", calls.once("save", AT_LEAST_ONCE, this::work, () -> "again"));
    }
    assertEquals("worked 2", calls.onceForKey("key", AT_LEAST_ONCE, this::work, () -> "again"));
    transaction.commit();

  }

  @Test
  @DisplayName("Only the call which reserved the key takes it back")
  public void aRepetitionWhichFailsKeepsTheKey() throws Exception {

    transaction.begin();
    assertEquals("worked 1", calls.onceForKey("key", AT_LEAST_ONCE, this::work, () -> "again"));
    transaction.commit();

    transaction.begin();
    assertThrows(
        UnsupportedOperationException.class,
        () -> calls.onceForKey("key", AT_LEAST_ONCE, this::work, this::fails));
    transaction.commit();
    assertEquals(1, rows());

    assertThrows(
        UnsupportedOperationException.class,
        () -> calls.onceForKey("card", AT_MOST_ONCE, this::fails, () -> "again"));
    assertEquals(2, rows(), "at most once keeps its key");

  }

  @Test
  @DisplayName("A key which cannot be taken back does not hide the failure of the work")
  public void theKeyCannotBeTakenBack() throws Exception {

    transaction.begin();
    final var failure = assertThrows(
        UnsupportedOperationException.class,
        () -> calls.onceForKey("key", AT_LEAST_ONCE, () -> {
          try {
            // the work ended the transaction, so there is none any more in which the key could go
            transaction.rollback();
          } catch (final SQLException e) {
            throw new IllegalStateException(e);
          }
          return fails();
        }, () -> "again"));

    assertEquals("the work fails", failure.getMessage());
    assertEquals(1, failure.getSuppressed().length);

  }

  @Test
  @DisplayName("A rule of a table somebody built is not taken for a repetition")
  public void anotherRuleOfTheTable() throws Exception {

    try (var connection = connect(); var statement = connection.createStatement()) {
      statement
          .executeUpdate(
              "ALTER TABLE %s ALTER COLUMN CONTEXT SET NOT NULL".formatted(IdempotencyProperties.DEFAULT_TABLE));
    }

    final var failure = assertThrows(
        IllegalStateException.class,
        () -> calls.onceForKey("key", AT_MOST_ONCE, this::work, () -> "again"));

    assertTrue(failure.getMessage().contains("Could not reserve the key 'key'"), failure.getMessage());

  }

  private StoredIdempotentCalls on(
      final TestConnections connections) {

    return new StoredIdempotentCalls(
        new JdbcIdempotentCallStore(connections, IdempotencyProperties.DEFAULT_TABLE), new IdempotencyProperties(), true, () -> null);

  }

  /**
   * Connections which do not wait long. The timeout is a setting of the session, so the other
   * connections of this test keep theirs.
   */
  private TestConnections withALockTimeoutOf(
      final int milliseconds) {

    final var connections = TestConnections.to(() -> {
      final var connection = connect();
      try (var statement = connection.createStatement()) {
        statement.execute("SET LOCK_TIMEOUT %d".formatted(milliseconds));
      }
      return connection;
    });
    opened.add(connections);
    return connections;

  }

  @Test
  @DisplayName("The first call takes longer than the second one waits: the second one hears that the same call runs")
  public void theFirstCallHoldsItsTransaction() throws Exception {

    transaction.begin();
    assertTrue(calls.firstTimeForKey("key", AT_LEAST_ONCE));

    final var second = withALockTimeoutOf(200);
    second.begin();
    assertThrows(SameCallIsRunningException.class, () -> on(second).firstTimeForKey("key", AT_LEAST_ONCE));
    second.rollback();

    transaction.commit();
    second.begin();
    assertFalse(on(second).firstTimeForKey("key", AT_LEAST_ONCE));
    second.rollback();

  }

  @Test
  @DisplayName("At most once waits as well, reserves nothing, and says that the same call runs")
  public void atMostOnceWhileAnotherTransactionHoldsTheKey() throws Exception {

    final var second = on(withALockTimeoutOf(200));
    transaction.begin();
    assertTrue(calls.firstTimeForKey("key", AT_LEAST_ONCE));

    final var refused = assertThrows(
        SameCallIsRunningException.class,
        () -> second.onceForKey("key", AT_MOST_ONCE, this::work, () -> "again"));
    assertTrue(refused.getMessage().contains("reserved nothing"), refused.getMessage());
    assertEquals(0, work.get());

    // the first call failed, so the second one may do the work now
    transaction.rollback();
    assertEquals("worked 1", second.onceForKey("key", AT_MOST_ONCE, this::work, () -> "again"));

  }

}
