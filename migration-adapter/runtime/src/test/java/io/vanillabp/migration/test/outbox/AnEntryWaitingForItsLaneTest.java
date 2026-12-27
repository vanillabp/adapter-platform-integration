package io.vanillabp.migration.test.outbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import io.vanillabp.integration.adapter.migration.config.PhaseTwoOutboxProperties;
import io.vanillabp.integration.adapter.migration.delivery.JdbcConnectionAccess;
import io.vanillabp.integration.adapter.migration.jdbc.UtcTimestamps;
import io.vanillabp.integration.adapter.migration.observability.VanillaBpMetrics;
import io.vanillabp.integration.adapter.migration.outbox.JdbcPhaseTwoOutboxDispatcher;
import io.vanillabp.integration.adapter.migration.outbox.JdbcPhaseTwoOutboxStore;
import io.vanillabp.integration.adapter.migration.outbox.JdbcPhaseTwoPayloadStore;
import io.vanillabp.integration.adapter.migration.processservice.MigrationProcessService;
import io.vanillabp.integration.adapter.migration.processservice.PhaseTwoRouter;
import io.vanillabp.integration.spi.PhaseOperation;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.integration.test.utils.SuppressOutputExtension.SuppressBackgroundOutput;

/**
 * What a claimed entry does while it waits for the thread which dispatches its aggregate.
 * <p>
 * The poller claims an entry and hands it to a lane. The lane may be busy with an earlier
 * entry of the same aggregate. Two things used to go wrong in that wait. First, nobody
 * renewed the lease of the waiting entry. A wait longer than one
 * <code>attempt-frequency</code> let another node claim it, and both nodes carried out the
 * same operation. Second, the poller held its connection while it waited for a full lane.
 * But the lane needs that connection to write down how its dispatch ended.
 * <p>
 * The tests below hold both. The lease of a waiting entry moves. Another node leaves such an
 * entry alone. And a full lane does not hold up the dispatch which would empty it.
 */
@ExtendWith(SuppressOutputExtension.class)
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@SuppressBackgroundOutput
public class AnEntryWaitingForItsLaneTest {

  /**
   * How long a claim lasts here. It is short, so the wait in the queue below outlasts it
   * several times. That made the defect visible.
   */
  private static final Duration LEASE = Duration.ofMillis(400);

  /**
   * The lease of the test which watches the lease move. The renewal pushes the lease along
   * after a third of it. A new claim only comes after all of it. The test tells the two apart
   * by the moment the entry changes. So the lease must be long enough that a machine under
   * load does not decide the answer.
   */
  private static final Duration A_LEASE_LONG_ENOUGH_TO_WATCH = Duration.ofMillis(1500);

  /**
   * The lease of the test with two nodes. A node which gets no turn for a whole lease loses its
   * entries, and that is right. So the lease must be longer than a machine under load keeps a
   * thread waiting.
   */
  private static final Duration A_LEASE_A_BUSY_MACHINE_CAN_RENEW = Duration.ofSeconds(3);

  /**
   * How long a test waits for something it expects to happen. It guards against a machine
   * which leaves the JVM without a turn. It does not measure speed.
   */
  private static final Duration UNTIL_IT_HAPPENED = Duration.ofSeconds(30);

  /**
   * How many entries of one aggregate the test writes when it wants a full lane queue. One
   * queue cannot hold them all. So the poller reaches an entry it cannot hand over, and it has
   * to wait.
   */
  private static final int MORE_THAN_ONE_QUEUE_HOLDS = 40;

  /**
   * How many entries of one aggregate one lane holds claimed at the same time. These are the
   * one it dispatches, the one waiting at it, and the one the poller is holding out to it. Any
   * entry beyond that is one nobody works on, and this node renews its lease at every tick.
   */
  private static final int AS_MANY_AS_ONE_LANE_HOLDS = 3;

  /**
   * How long the test watches the claims after the poller stopped claiming. A poller which
   * wanted more would have taken it by then: it claims by primary key, and all the entries are
   * there. It is not a measurement of speed.
   */
  private static final long WATCHING_THE_CLAIMS_MILLIS = 500;

  private static final String MODULE = "test-module";

  private static final String PROCESS = "TestProcess";

  private static final String AGGREGATE = "42";

  /**
   * The aggregate of the entry the second node writes for itself. It is a different one, so
   * its entry never queues behind what the first node holds.
   */
  private static final String ANOTHER_AGGREGATE = "43";

  private static final String INSERT_ENTRY = """
      INSERT INTO %s \
      (ID, WORKFLOW_MODULE_ID, BPMN_PROCESS_ID, OPERATION, AGGREGATE_ID, ADAPTER_ID, ARGS, \
      IDEMPOTENCY_KEY, DEDUP_KEY, STATUS, CREATED_AT, ATTEMPTS, NEXT_ATTEMPT_AT, LEASED_BY, LEASED_UNTIL) \
      VALUES (?, '%s', '%s', ?, ?, 'dummy', NULL, NULL, ?, '%s', ?, 0, ?, NULL, NULL)""";

  private static final String SELECT_ENTRY = """
      SELECT STATUS, ATTEMPTS, LEASED_BY, LEASED_UNTIL FROM %s WHERE ID = ?""";

  @Mock
  private MigrationProcessService<Object> theHoldingNode;

  @Mock
  private MigrationProcessService<Object> theOtherNode;

  /**
   * The test releases it, so the dispatch which holds a lane can end. Every test lets go of
   * it. Otherwise the lane thread would wait for the whole run.
   */
  private final CountDownLatch letTheLaneGo = new CountDownLatch(1);

  /**
   * The first call into the adapter counts it down. So a test can wait until the dispatch
   * has STARTED, instead of sleeping for a while.
   */
  private final CountDownLatch theFirstCallStarted = new CountDownLatch(1);

  private final AtomicInteger callsIntoTheOtherNode = new AtomicInteger();

  /**
   * A database per test. Every test of this class writes into the outbox table and reads
   * what is in it afterwards.
   *
   * @param name The database this test works on
   * @return Connections to it, as many at a time as anybody asks for
   */
  private static JdbcConnectionAccess databaseNamed(
      final String name) {

    return () -> DriverManager.getConnection(urlOf(name), "sa", "");

  }

  /**
   * The same database, but it hands out ONE connection at a time, like a pool of one
   * connection. "Somebody holds a connection somebody else needs" then becomes a test which
   * ends, and not just a delay.
   *
   * @param name The database this test works on
   * @return Connections to it, one at a time
   */
  private static JdbcConnectionAccess databaseNamedWithOneConnection(
      final String name) {

    final var freeConnection = new Semaphore(1);
    return new JdbcConnectionAccess() {

      @Override
      public Connection acquire() throws SQLException {

        try {
          freeConnection.acquire();
        } catch (final InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new SQLException("waiting for the one connection was interrupted", e);
        }
        return DriverManager.getConnection(urlOf(name), "sa", "");

      }

      @Override
      public void release(
          final Connection connection) throws SQLException {

        try {
          connection.close();
        } finally {
          freeConnection.release();
        }

      }

    };

  }

  private static String urlOf(
      final String name) {

    return "jdbc:h2:mem:%s;DB_CLOSE_DELAY=-1".formatted(name);

  }

  /**
   * The properties of a store with one lane, so every entry of the test meets the same
   * queue. The lease is short, so a wait in that queue outlasts it.
   *
   * @param lease How long a claim lasts
   * @return The properties of such a store
   */
  private static PhaseTwoOutboxProperties oneLaneLeasingFor(
      final Duration lease) {

    final var properties = new PhaseTwoOutboxProperties();
    properties.setAttemptFrequency(lease);
    // the poll interval caps the sleep. A short one makes the poll happen again while the
    // entries below are still waiting
    properties.setPollInterval(lease);
    properties.setDispatchThreads(1);
    return properties;

  }

  /**
   * A router whose adapter holds the lane. The first call waits until the test lets go. So
   * every entry handed in after it waits in the queue.
   *
   * @return The router of the node holding the entries
   */
  private PhaseTwoRouter aRouterWhoseAdapterHoldsTheLane() {

    answersFor(theHoldingNode, AGGREGATE);
    Mockito
        .doAnswer(invocation -> {
          theFirstCallStarted.countDown();
          letTheLaneGo.await(UNTIL_IT_HAPPENED.toSeconds(), TimeUnit.SECONDS);
          return null;
        })
        .when(theHoldingNode)
        .executePhaseTwo(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyBoolean());
    final var router = new PhaseTwoRouter();
    router.register(theHoldingNode);
    return router;

  }

  /**
   * A router whose adapter returns at once and counts how often it was called. It is the
   * second node. The count says whether it took an entry of the first node.
   *
   * @return The router of the second node
   */
  private PhaseTwoRouter aRouterOfASecondNode() {

    answersFor(theOtherNode, AGGREGATE);
    when(theOtherNode.convertAggregateId(ANOTHER_AGGREGATE)).thenReturn(ANOTHER_AGGREGATE);
    Mockito
        .doAnswer(invocation -> {
          callsIntoTheOtherNode.incrementAndGet();
          return null;
        })
        .when(theOtherNode)
        .executePhaseTwo(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyBoolean());
    final var router = new PhaseTwoRouter();
    router.register(theOtherNode);
    return router;

  }

  /**
   * A router whose adapter returns at once and is not asked to count anything.
   *
   * @return The router
   */
  private PhaseTwoRouter aRouterWhoseAdapterReturnsAtOnce() {

    answersFor(theHoldingNode, AGGREGATE);
    final var router = new PhaseTwoRouter();
    router.register(theHoldingNode);
    return router;

  }

  private static void answersFor(
      final MigrationProcessService<Object> node,
      final String aggregate) {

    when(node.getWorkflowModuleId()).thenReturn(MODULE);
    when(node.getBpmnProcessId()).thenReturn(PROCESS);
    when(node.convertAggregateId(aggregate)).thenReturn(aggregate);

  }

  private JdbcPhaseTwoOutboxDispatcher dispatcherOf(
      final JdbcConnectionAccess connections,
      final PhaseTwoOutboxProperties properties,
      final PhaseTwoRouter router,
      final String table) {

    final var payloads = new JdbcPhaseTwoPayloadStore(
        connections, table + JdbcPhaseTwoPayloadStore.TABLE_NAME_SUFFIX, JdbcPhaseTwoOutboxStore
            .entriesNamingTheirPayload(table));
    return new JdbcPhaseTwoOutboxDispatcher(
        connections, properties, table, payloads, () -> router, () -> VanillaBpMetrics.NONE, "JdbcPhaseTwoOutbox");

  }

  /**
   * Writes an entry which is due now.
   *
   * @param connections The database to write into
   * @param table The outbox table
   * @param aggregate Which workflow the entry belongs to
   * @param writtenAt When the entry was written, which is the order the poller claims in
   * @return The entry's id
   */
  private String anEntryDueNow(
      final JdbcConnectionAccess connections,
      final String table,
      final String aggregate,
      final Instant writtenAt) throws SQLException {

    final var id = UUID.randomUUID().toString();
    final var connection = connections.acquire();
    try (var statement = connection
        .prepareStatement(
            INSERT_ENTRY.formatted(table, MODULE, PROCESS, JdbcPhaseTwoOutboxDispatcher.STATUS_OPEN))) {
      statement.setString(1, id);
      statement.setString(2, PhaseOperation.START_WORKFLOW.name());
      statement.setString(3, aggregate);
      statement.setString(4, id);
      UtcTimestamps.write(statement, 5, writtenAt);
      UtcTimestamps.write(statement, 6, writtenAt);
      statement.executeUpdate();
    } finally {
      connections.release(connection);
    }
    return id;

  }

  /**
   * Writes the given number of entries of one aggregate, each one written a moment after
   * Writes the given number of entries of one aggregate. Each one is written a moment after
   * the one before, so the poller claims them in the order they are returned.
   * @return The ids, oldest first
   */
  private List<String> entriesOfOneAggregate(
      final JdbcConnectionAccess connections,
      final String table,
      final int count) throws SQLException {

    final var ids = new ArrayList<String>();
    final var firstOne = Instant.now().minusSeconds(count);
    for (var entry = 0; entry < count; entry++) {
      ids.add(anEntryDueNow(connections, table, AGGREGATE, firstOne.plusSeconds(entry)));
    }
    return ids;

  }

  /**
   * How many entries of the table this node holds a claim on right now.
   *
   * @param connections The database to read
   * @param table The outbox table
   * @return The number of claimed entries
   */
  private long claimedEntries(
      final JdbcConnectionAccess connections,
      final String table) throws SQLException {

    final var connection = connections.acquire();
    try (var statement = connection
        .prepareStatement("SELECT COUNT(*) FROM %s WHERE LEASED_BY IS NOT NULL"
            .formatted(table)); var resultSet = statement.executeQuery()) {
      resultSet.next();
      return resultSet.getLong(1);
    } finally {
      connections.release(connection);
    }

  }

  /**
   * @return The entry as the table shows it now
   */
  private Entry entryOf(
      final JdbcConnectionAccess connections,
      final String table,
      final String id) throws SQLException {

    final var connection = connections.acquire();
    try (var statement = connection.prepareStatement(SELECT_ENTRY.formatted(table))) {
      statement.setString(1, id);
      try (var resultSet = statement.executeQuery()) {
        assertTrue(resultSet.next(), "the entry is gone");
        return new Entry(
            resultSet.getString(1), resultSet.getInt(2), resultSet.getString(3), UtcTimestamps.read(resultSet, 4));
      }
    } finally {
      connections.release(connection);
    }

  }

  /**
   * Whether every one of the given entries is DONE.
   */
  private boolean allDispatched(
      final JdbcConnectionAccess connections,
      final String table,
      final List<String> entries) throws SQLException {

    for (final var entry : entries) {
      if (!JdbcPhaseTwoOutboxDispatcher.STATUS_DONE.equals(entryOf(connections, table, entry).status())) {
        return false;
      }
    }
    return true;

  }

  private record Entry(String status, int attempts, String leasedBy, Instant leasedUntil) {
  }

  private static void waitUntil(
      final String whatDidNotHappen,
      final Callable<Boolean> itHappened) throws Exception {

    final var deadline = System.currentTimeMillis() + UNTIL_IT_HAPPENED.toMillis();
    while (!itHappened.call()) {
      assertTrue(System.currentTimeMillis() < deadline, whatDidNotHappen);
      Thread.sleep(50);
    }

  }

  @Test
  @DisplayName("An entry waiting for its lane has its lease pushed along")
  public void aWaitingEntryKeepsItsLease() throws Exception {

    final var table = "OUTBOX_WAITING_ENTRY_KEEPS_ITS_LEASE";
    final var connections = databaseNamed("a-waiting-entry-keeps-its-lease");
    final var dispatcher = dispatcherOf(
        connections, oneLaneLeasingFor(A_LEASE_LONG_ENOUGH_TO_WATCH), aRouterWhoseAdapterHoldsTheLane(), table);
    dispatcher.prepareSchema();
    // three entries of one aggregate meet one lane. The first holds it, the second waits at
    // the lane, and the third waits in the hand of the poller
    final var entries = entriesOfOneAggregate(connections, table, 3);
    final var waiting = entries.get(2);

    try {
      dispatcher.start();
      assertTrue(
          theFirstCallStarted.await(UNTIL_IT_HAPPENED.toSeconds(), TimeUnit.SECONDS),
          "the first entry was never dispatched");
      waitUntil(
          "the entry waiting for the lane was never claimed",
          () -> entryOf(connections, table, waiting).leasedBy() != null);
      final var claimedBy = entryOf(connections, table, waiting).leasedBy();
      final var leaseAtTheStart = entryOf(connections, table, waiting).leasedUntil();

      // the whole test is about the moment the lease moves. A renewal pushes it along after
      // a third of the lease. An entry nobody renews keeps its lease until it has run out, and
      // then the next poll claims the entry anew. That moves the lease as well and looks the
      // same afterwards
      var lease = leaseAtTheStart;
      while (!lease.isAfter(leaseAtTheStart)) {
        assertTrue(
            Instant.now().isBefore(leaseAtTheStart),
            "the lease of the entry waiting for its lane moved only after it had run out, so nothing "
                + "renewed it and another node was free to claim the entry");
        Thread.sleep(20);
        lease = entryOf(connections, table, waiting).leasedUntil();
      }

      assertEquals(
          claimedBy,
          entryOf(connections, table, waiting).leasedBy(),
          "the entry changed hands while it was waiting for its lane");
    } finally {
      letTheLaneGo.countDown();
      dispatcher.stop();
    }

  }

  @Test
  @DisplayName("A node claims what its lane dispatches, the one waiting at it and the one in its hand")
  public void aNodeClaimsNoBacklogBeyondItsLanes() throws Exception {

    final var table = "OUTBOX_A_NODE_CLAIMS_NO_BACKLOG";
    final var connections = databaseNamed("a-node-claims-no-backlog");
    final var dispatcher = dispatcherOf(
        connections, oneLaneLeasingFor(A_LEASE_LONG_ENOUGH_TO_WATCH), aRouterWhoseAdapterHoldsTheLane(), table);
    dispatcher.prepareSchema();
    // far more entries than the lane can take. All of them are due, and all belong to the
    // one aggregate that lane serves
    entriesOfOneAggregate(connections, table, MORE_THAN_ONE_QUEUE_HOLDS);

    try {
      dispatcher.start();
      assertTrue(
          theFirstCallStarted.await(UNTIL_IT_HAPPENED.toSeconds(), TimeUnit.SECONDS),
          "the first entry was never dispatched");
      waitUntil(
          "the poller never claimed the entries around the one being dispatched",
          () -> claimedEntries(connections, table) >= AS_MANY_AS_ONE_LANE_HOLDS);

      // and there it stops. The poller waits for the lane instead of claiming the backlog.
      // Every further claim would be an entry nobody dispatches. Its lease would be renewed at
      // every tick, and the other nodes could not see it meanwhile
      final var watchUntil = System.currentTimeMillis() + WATCHING_THE_CLAIMS_MILLIS;
      while (System.currentTimeMillis() < watchUntil) {
        assertEquals(
            AS_MANY_AS_ONE_LANE_HOLDS,
            claimedEntries(connections, table),
            "this node claimed more than its lane works on, so it renews leases of entries which "
                + "are only waiting and keeps them from every other node");
        Thread.sleep(20);
      }
    } finally {
      letTheLaneGo.countDown();
      dispatcher.stop();
    }

  }

  @Test
  @DisplayName("Another node leaves an entry alone which waits for the lane of the node holding it")
  public void anotherNodeLeavesAWaitingEntryAlone() throws Exception {

    final var table = "OUTBOX_WAITING_ENTRY_IS_LEFT_ALONE";
    final var connections = databaseNamed("a-waiting-entry-is-left-alone");
    final var holdingNode = dispatcherOf(
        connections, oneLaneLeasingFor(A_LEASE_A_BUSY_MACHINE_CAN_RENEW), aRouterWhoseAdapterHoldsTheLane(), table);
    final var secondNode = dispatcherOf(
        connections, oneLaneLeasingFor(A_LEASE_A_BUSY_MACHINE_CAN_RENEW), aRouterOfASecondNode(), table);
    holdingNode.prepareSchema();
    final var entries = entriesOfOneAggregate(connections, table, 3);
    final var waiting = entries.get(2);

    try {
      holdingNode.start();
      assertTrue(
          theFirstCallStarted.await(UNTIL_IT_HAPPENED.toSeconds(), TimeUnit.SECONDS),
          "the first entry was never dispatched");
      waitUntil(
          "the entry waiting for the lane was never claimed",
          () -> entryOf(connections, table, waiting).leasedBy() != null);
      final var endOfTheFirstLease = entryOf(connections, table, waiting).leasedUntil();
      secondNode.start();
      // from this moment on the entry is free for every node, unless the first one renewed it
      while (!Instant.now().isAfter(endOfTheFirstLease)) {
        Thread.sleep(50);
      }
      // an entry of the second node itself, written only now. Once it is done, that node has
      // polled after the first lease ended, and a poll takes the oldest entries first
      final var ofTheSecondNode = anEntryDueNow(connections, table, ANOTHER_AGGREGATE, Instant.now());
      waitUntil(
          "the second node never dispatched anything, so it never polled",
          () -> JdbcPhaseTwoOutboxDispatcher.STATUS_DONE
              .equals(entryOf(connections, table, ofTheSecondNode).status()));

      assertEquals(
          1,
          callsIntoTheOtherNode.get(),
          "the second node dispatched an entry the first one is holding");
      final var stillWaiting = entryOf(connections, table, waiting);
      assertEquals(
          JdbcPhaseTwoOutboxDispatcher.STATUS_OPEN, stillWaiting.status(), "the waiting entry was dispatched");
      assertEquals(0, stillWaiting.attempts(), "the waiting entry was attempted by somebody");
    } finally {
      letTheLaneGo.countDown();
      secondNode.stop();
      holdingNode.stop();
    }

  }

  @Test
  @DisplayName("A poller waiting for a full lane holds no connection, so the lane can empty it")
  public void aFullLaneDoesNotHoldTheConnectionItsDispatchNeeds() throws Exception {

    final var database = "a-full-lane-holds-no-connection";
    final var table = "OUTBOX_FULL_LANE_HOLDS_NO_CONNECTION";
    // one connection at a time. That turns "somebody holds what somebody else needs" into a
    // test which ends. A poller which waits for a full lane while it holds the connection
    // waits for the lane to write down a dispatch. That write waits for the connection. The
    // test reads the table through a connection of its own. So if the two wait for each
    // other, the test fails after the deadline instead of hanging
    final var connections = databaseNamedWithOneConnection(database);
    final var whatTheTestReadsWith = databaseNamed(database);
    final var properties = oneLaneLeasingFor(LEASE);
    // the default lease, so no renewal competes for the one connection while the entries
    // travel. This test is about the poller, not about the renewal
    properties.setAttemptFrequency(Duration.ofSeconds(30));
    // the real payload store, with housekeeping. Every step of the cleanup borrows the one
    // connection and gives it back. So the test measures the store the application runs
    final var dispatcher = dispatcherOf(connections, properties, aRouterWhoseAdapterReturnsAtOnce(), table);
    dispatcher.prepareSchema();
    final var entries = entriesOfOneAggregate(whatTheTestReadsWith, table, MORE_THAN_ONE_QUEUE_HOLDS);

    try {
      dispatcher.start();
      waitUntil(
          "the entries never all reached the adapter - the poller and its lane are waiting for each other",
          () -> allDispatched(whatTheTestReadsWith, table, entries));
    } finally {
      letTheLaneGo.countDown();
      dispatcher.stop();
    }

  }

}
