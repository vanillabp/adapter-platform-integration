package io.vanillabp.migration.test.outbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import io.vanillabp.integration.adapter.migration.config.PhaseTwoOutboxProperties;
import io.vanillabp.integration.adapter.migration.delivery.JdbcConnectionAccess;
import io.vanillabp.integration.adapter.migration.jdbc.UtcTimestamps;
import io.vanillabp.integration.adapter.migration.observability.VanillaBpMetrics;
import io.vanillabp.integration.adapter.migration.outbox.JdbcPhaseTwoOutboxDispatcher;
import io.vanillabp.integration.adapter.migration.outbox.JdbcPhaseTwoOutboxStore;
import io.vanillabp.integration.adapter.migration.outbox.JdbcPhaseTwoPayloadStore;
import io.vanillabp.integration.adapter.migration.outbox.PhaseTwoOutboxTransaction;
import io.vanillabp.integration.adapter.migration.processservice.MigrationProcessService;
import io.vanillabp.integration.adapter.migration.processservice.PhaseTwoRouter;
import io.vanillabp.integration.spi.PhaseOperation;
import io.vanillabp.integration.spi.PhaseTwoCall;
import io.vanillabp.integration.test.utils.ContainerImages;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.integration.test.utils.SuppressOutputExtension.SuppressBackgroundOutput;

/**
 * The two queries which tell a scaler from outside whether the JDBC outbox owes work: the
 * moment the earliest entry is due, and the number of entries which are due now. The wiki page
 * "Scaling to zero" gives them to an operator. This test runs them word for word on
 * PostgreSQL, against the tables the store creates itself.
 * <p>
 * The store has the first query as well. Its poller sleeps until the moment the query
 * answers. So the test compares both answers. If the store changes what it waits for, the
 * documented query has to follow.
 * <p>
 * The table name and the number of attempts are the defaults. The page names the properties
 * which change them: <code>vanillabp.outbox.jdbc.table</code> and
 * <code>vanillabp.outbox.block-after-attempts</code>.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressBackgroundOutput
public class TheScalerQueryOfTheJdbcStoreTest {

  private static final String TABLE = JdbcPhaseTwoOutboxStore.DEFAULT_TABLE_NAME;

  private static final int BLOCK_AFTER_ATTEMPTS = new PhaseTwoOutboxProperties().getBlockAfterAttempts();

  /**
   * The earliest due moment, as the wiki page writes it. It needs no clock, so it has no time
   * zone trap. Its answer is a UTC time of day without a zone.
   */
  private static final String EARLIEST_DUE = """
      SELECT MIN(NEXT_ATTEMPT_AT) FROM %s \
      WHERE STATUS = 'OPEN' AND ATTEMPTS < %d"""
      .formatted(TABLE, BLOCK_AFTER_ATTEMPTS);

  /**
   * What is due now, as the wiki page writes it for PostgreSQL. A KEDA SQL trigger accepts
   * only a number, so this is the form a scaler uses. The column holds UTC, so the query
   * compares it with the time of day in UTC, never with <code>now()</code> alone.
   */
  private static final String DUE_NOW = """
      SELECT COUNT(*) FROM %s \
      WHERE STATUS = 'OPEN' AND ATTEMPTS < %d \
      AND NEXT_ATTEMPT_AT <= (now() AT TIME ZONE 'UTC')"""
      .formatted(TABLE, BLOCK_AFTER_ATTEMPTS);

  /**
   * The same count with the mistake the page warns about. Only the time zone test runs it, to
   * show that the mistake is real.
   */
  private static final String DUE_NOW_COMPARED_WITH_THE_SESSION_CLOCK = """
      SELECT COUNT(*) FROM %s \
      WHERE STATUS = 'OPEN' AND ATTEMPTS < %d \
      AND NEXT_ATTEMPT_AT <= now()"""
      .formatted(TABLE, BLOCK_AFTER_ATTEMPTS);

  private static final String INSERT_ENTRY = """
      INSERT INTO %s \
      (ID, WORKFLOW_MODULE_ID, BPMN_PROCESS_ID, OPERATION, AGGREGATE_ID, ADAPTER_ID, ARGS, \
      IDEMPOTENCY_KEY, DEDUP_KEY, STATUS, CREATED_AT, ATTEMPTS, NEXT_ATTEMPT_AT, DONE_AT) \
      VALUES (?, 'scaler-module', 'ScalerProcess', 'START_WORKFLOW', ?, 'dummy', NULL, NULL, ?, ?, ?, ?, ?, ?)"""
      .formatted(TABLE);

  private static final String MODULE = "scaler-module";

  private static final String PROCESS = "ScalerProcess";

  /**
   * The time until the first retry after a failed dispatch. It is long, so the retry which the
   * store plans stays in the future while the test reads it.
   */
  private static final Duration FIRST_RETRY_AFTER = Duration.ofMinutes(10);

  /**
   * How long a test waits for something it expects to happen. It guards against a machine
   * which leaves the JVM without a turn. It does not measure speed.
   */
  private static final Duration UNTIL_IT_HAPPENED = Duration.ofSeconds(30);

  private static PostgreSQLContainer postgres;

  @BeforeAll
  static void startPostgres() {

    Assumptions.assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "PostgreSQL needs Docker");
    postgres = new PostgreSQLContainer(DockerImageName.parse(ContainerImages.POSTGRESQL));
    postgres.start();

  }

  @AfterAll
  static void stopPostgres() {

    if (postgres != null) {
      postgres.stop();
      postgres = null;
    }

  }

  /**
   * Opens a connection of its own, the way a scaler does. Nothing it reads comes from the
   * store's objects.
   */
  private static final JdbcConnectionAccess CONNECTIONS = () -> DriverManager
      .getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());

  private JdbcPhaseTwoOutboxDispatcher dispatcher;

  @BeforeEach
  void anEmptyOutboxCreatedByTheStore() throws SQLException {

    dispatcher = aDispatcher(aRouterWhichFails());
    dispatcher.prepareSchema();
    try (var connection = CONNECTIONS.acquire(); var statement = connection.createStatement()) {
      statement.executeUpdate("DELETE FROM %s".formatted(TABLE));
    }

  }

  private static PhaseTwoOutboxProperties outboxProperties() {

    final var properties = new PhaseTwoOutboxProperties();
    properties.setPollInterval(Duration.ofMillis(200));
    properties.setAttemptFrequency(FIRST_RETRY_AFTER);
    // the housekeeping window is shut, so nothing but the test removes an entry
    final var now = LocalTime.now(ZoneId.systemDefault());
    properties.getHousekeeping().setStart(now.minusHours(3));
    properties.getHousekeeping().setEnd(now.minusHours(2));
    return properties;

  }

  private static PhaseTwoRouter aRouterWhichFails() {

    @SuppressWarnings("unchecked")
    final MigrationProcessService<Object> processService = Mockito.mock(MigrationProcessService.class);
    Mockito.when(processService.getWorkflowModuleId()).thenReturn(MODULE);
    Mockito.when(processService.getBpmnProcessId()).thenReturn(PROCESS);
    Mockito.when(processService.convertAggregateId(Mockito.anyString()))
        .thenAnswer(invocation -> invocation.getArgument(0));
    Mockito
        .doThrow(new IllegalStateException("the BPMS is not reachable"))
        .when(processService)
        .executePhaseTwo(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyBoolean());
    final var router = new PhaseTwoRouter();
    router.register(processService);
    return router;

  }

  private static JdbcPhaseTwoOutboxDispatcher aDispatcher(
      final PhaseTwoRouter router) {

    final var payloadStore = new JdbcPhaseTwoPayloadStore(
        CONNECTIONS, TABLE + JdbcPhaseTwoPayloadStore.TABLE_NAME_SUFFIX, JdbcPhaseTwoOutboxStore
            .entriesNamingTheirPayload(TABLE));
    return new JdbcPhaseTwoOutboxDispatcher(
        CONNECTIONS, outboxProperties(), TABLE, payloadStore, () -> router, () -> VanillaBpMetrics.NONE, "JdbcPhaseTwoOutbox");

  }

  private static JdbcPhaseTwoOutboxStore aStore() {

    final var payloadStore = new JdbcPhaseTwoPayloadStore(
        CONNECTIONS, TABLE + JdbcPhaseTwoPayloadStore.TABLE_NAME_SUFFIX, JdbcPhaseTwoOutboxStore
            .entriesNamingTheirPayload(TABLE));
    return new JdbcPhaseTwoOutboxStore(CONNECTIONS, ALWAYS_RUNNING, TABLE, payloadStore, () -> {
    });

  }

  /**
   * A transaction which is always running and commits at once. The connections of this test
   * commit every statement on their own.
   */
  private static final PhaseTwoOutboxTransaction ALWAYS_RUNNING = new PhaseTwoOutboxTransaction() {

    @Override
    public boolean isActive() {

      return true;

    }

    @Override
    public void afterCommit(
        final Runnable action) {

      action.run();

    }

  };

  /**
   * The moment the store's poller sleeps until. The method is private, because only the poller
   * asks it. The test reads it as it is, so that the comparison is with the store's own
   * answer and not with a copy of its query.
   */
  private static Instant theMomentTheStoreWaitsFor(
      final JdbcPhaseTwoOutboxDispatcher dispatcher) throws Exception {

    final var method = JdbcPhaseTwoOutboxDispatcher.class.getDeclaredMethod("earliestDueAt");
    method.setAccessible(true);
    return (Instant) method.invoke(dispatcher);

  }

  /**
   * Writes an entry the way the store does, with its moments in UTC.
   */
  private static void anEntry(
      final String status,
      final int attempts,
      final Instant nextAttemptAt) throws SQLException {

    final var id = UUID.randomUUID().toString();
    try (var connection = CONNECTIONS.acquire(); var statement = connection.prepareStatement(INSERT_ENTRY)) {
      statement.setString(1, id);
      statement.setString(2, id);
      statement.setString(3, id);
      statement.setString(4, status);
      UtcTimestamps.write(statement, 5, nextAttemptAt.minus(Duration.ofHours(4)));
      statement.setInt(6, attempts);
      UtcTimestamps.write(statement, 7, nextAttemptAt);
      if (JdbcPhaseTwoOutboxDispatcher.STATUS_DONE.equals(status)) {
        UtcTimestamps.write(statement, 8, nextAttemptAt);
      } else {
        statement.setNull(8, java.sql.Types.TIMESTAMP);
      }
      statement.executeUpdate();
    }

  }

  private static Instant earliestDue(
      final Connection connection) throws SQLException {

    try (var statement = connection.createStatement(); var resultSet = statement.executeQuery(EARLIEST_DUE)) {
      assertTrue(resultSet.next());
      final var utcTimeOfDay = resultSet.getObject(1, LocalDateTime.class);
      return utcTimeOfDay == null ? null : utcTimeOfDay.toInstant(ZoneOffset.UTC);
    }

  }

  private static long count(
      final Connection connection,
      final String query) throws SQLException {

    try (var statement = connection.createStatement(); var resultSet = statement.executeQuery(query)) {
      assertTrue(resultSet.next());
      return resultSet.getLong(1);
    }

  }

  private static int attemptsOfTheOnlyEntry() throws SQLException {

    try (var connection = CONNECTIONS.acquire(); var statement = connection.createStatement(); var resultSet = statement
        .executeQuery("SELECT ATTEMPTS, LEASED_BY FROM %s".formatted(TABLE))) {
      assertTrue(resultSet.next(), "the entry is gone");
      return resultSet.getString(2) == null ? resultSet.getInt(1) : -1;
    }

  }

  @Test
  @DisplayName("After the application stopped, the query names the retry which the store planned")
  public void theQueryNamesThePlannedRetryWhileNoApplicationRuns() throws Exception {

    assertTrue(
        aStore().schedule(PhaseTwoCall.of(PhaseOperation.START_WORKFLOW, MODULE, PROCESS, "4711", "dummy", Map.of())),
        "the entry was not written");
    final Instant plannedByTheStore;
    try {
      dispatcher.start();
      final var deadline = System.currentTimeMillis() + UNTIL_IT_HAPPENED.toMillis();
      while (attemptsOfTheOnlyEntry() != 1) {
        assertTrue(System.currentTimeMillis() < deadline, "the first attempt never ended");
        Thread.sleep(50);
      }
      plannedByTheStore = theMomentTheStoreWaitsFor(dispatcher);
    } finally {
      dispatcher.stop();
    }
    assertNotNull(plannedByTheStore, "the store waits for nothing, although its entry failed once");
    assertTrue(
        plannedByTheStore.isAfter(Instant.now().plus(FIRST_RETRY_AFTER).minus(Duration.ofMinutes(1))),
        "the store planned the retry one attempt frequency ahead, not at "
            + plannedByTheStore);

    // the application is gone. Only the database answers now
    try (var connection = CONNECTIONS.acquire()) {
      assertEquals(plannedByTheStore, earliestDue(connection),
          "the query and the store disagree about the next moment");
      assertEquals(0, count(connection, DUE_NOW), "the retry is minutes ahead, so nothing is due now");
    }

  }

  @Test
  @DisplayName("The count takes what was due a second ago, and nothing in an hour, nothing blocked, nothing used up")
  public void theCountIsRightAtTheEdges() throws Exception {

    final var now = Instant.now();
    anEntry(JdbcPhaseTwoOutboxDispatcher.STATUS_OPEN, 0, now.minusSeconds(1));
    anEntry(JdbcPhaseTwoOutboxDispatcher.STATUS_OPEN, 0, now.plus(Duration.ofHours(1)));
    // all of these are older than the one which counts, so the minimum shows whether the
    // query really leaves them out
    anEntry(JdbcPhaseTwoOutboxDispatcher.STATUS_BLOCKED, 3, now.minus(Duration.ofHours(2)));
    anEntry(JdbcPhaseTwoOutboxDispatcher.STATUS_OPEN, BLOCK_AFTER_ATTEMPTS, now.minus(Duration.ofHours(2)));
    anEntry(JdbcPhaseTwoOutboxDispatcher.STATUS_DONE, 1, now.minus(Duration.ofHours(3)));

    try (var connection = CONNECTIONS.acquire()) {
      assertEquals(1, count(connection, DUE_NOW), "only the entry which was due a second ago is owed now");
      final var earliest = earliestDue(connection);
      assertEquals(
          now.minusSeconds(1).toEpochMilli(), earliest.toEpochMilli(),
          "the earliest due entry is the one of a second ago");
      assertEquals(theMomentTheStoreWaitsFor(dispatcher), earliest, "the query and the store disagree");
    }

  }

  @Test
  @DisplayName("Both queries are answered from the index which the store creates")
  public void bothQueriesUseTheIndexOfTheStore() throws Exception {

    // enough dispatched entries that reading the whole table costs more than the index
    try (var connection = CONNECTIONS.acquire(); var statement = connection.createStatement()) {
      statement.executeUpdate("""
          INSERT INTO %s \
          (ID, WORKFLOW_MODULE_ID, BPMN_PROCESS_ID, OPERATION, AGGREGATE_ID, ADAPTER_ID, \
          DEDUP_KEY, STATUS, CREATED_AT, ATTEMPTS, NEXT_ATTEMPT_AT, DONE_AT) \
          SELECT md5(i::text), 'm', 'p', 'START_WORKFLOW', i::text, 'dummy', md5(i::text), 'DONE', \
          now() AT TIME ZONE 'UTC', 1, now() AT TIME ZONE 'UTC', now() AT TIME ZONE 'UTC' \
          FROM generate_series(1, 20000) AS i""".formatted(TABLE));
      statement.execute("ANALYZE %s".formatted(TABLE));
    }
    anEntry(JdbcPhaseTwoOutboxDispatcher.STATUS_OPEN, 0, Instant.now().minusSeconds(1));

    // the planner may take any index which starts with STATUS, because every one of them
    // narrows the table down to the few open entries. What must not happen is a read of the
    // whole table
    final var indexesOfTheStore = JdbcPhaseTwoOutboxDispatcher.INDEXES
        .stream()
        .map(index -> index.nameOn(TABLE).toLowerCase())
        .toList();
    try (var connection = CONNECTIONS.acquire()) {
      for (final var query : new String[]{
          EARLIEST_DUE, DUE_NOW
      }) {
        final var plan = planOf(connection, query).toLowerCase();
        assertTrue(
            !plan.contains("seq scan") && indexesOfTheStore.stream().anyMatch(plan::contains),
            "'%s' is not answered from an index of the store %s:%n%s".formatted(query, indexesOfTheStore, plan));
      }
    }

  }

  private static String planOf(
      final Connection connection,
      final String query) throws SQLException {

    final var plan = new StringBuilder();
    try (var statement = connection.createStatement(); var resultSet = statement.executeQuery("EXPLAIN "
        + query)) {
      while (resultSet.next()) {
        plan.append(resultSet.getString(1)).append('\n');
      }
    }
    return plan.toString();

  }

  /**
   * The moments have no time zone, and the store writes them in UTC, whatever the zones of the
   * application and the database are. A session of the database has a zone of its own. Plain
   * <code>now()</code> reads the column in that zone, and the count is off by the difference.
   * Kiritimati is fourteen hours ahead of UTC, so an entry due in an hour already counts there.
   * Los Angeles is eight hours behind, so an entry due a second ago does not count yet. The
   * documented query compares with UTC and is right in both.
   */
  @ParameterizedTest(name = "session in {0}")
  @ValueSource(strings = {
      "UTC", "Pacific/Kiritimati", "America/Los_Angeles"
  })
  @DisplayName("The count is right in every zone of the session, because it compares with UTC")
  public void theCountComparesWithUtcAndNotWithTheZoneOfTheSession(
      final String zoneOfTheSession) throws Exception {

    final var now = Instant.now();
    anEntry(JdbcPhaseTwoOutboxDispatcher.STATUS_OPEN, 0, now.minusSeconds(1));
    anEntry(JdbcPhaseTwoOutboxDispatcher.STATUS_OPEN, 0, now.plus(Duration.ofHours(1)));

    try (var connection = CONNECTIONS.acquire()) {
      try (var statement = connection.createStatement()) {
        statement.execute("SET TIME ZONE '%s'".formatted(zoneOfTheSession));
      }
      assertEquals(1, count(connection, DUE_NOW), "the documented count depends on the zone of the session");
      final var offsetHours = ZoneId.of(zoneOfTheSession).getRules().getOffset(now).getTotalSeconds() / 3600;
      final long countedByTheSessionClock = count(connection, DUE_NOW_COMPARED_WITH_THE_SESSION_CLOCK);
      if (offsetHours > 1) {
        assertEquals(2, countedByTheSessionClock, "ahead of UTC, plain now() takes an entry which is not due yet");
      } else if (offsetHours < 0) {
        assertEquals(0, countedByTheSessionClock, "behind UTC, plain now() misses an entry which is due");
      } else {
        assertEquals(1, countedByTheSessionClock, "in UTC both forms agree, which is why the mistake hides");
      }
    }

  }

}
