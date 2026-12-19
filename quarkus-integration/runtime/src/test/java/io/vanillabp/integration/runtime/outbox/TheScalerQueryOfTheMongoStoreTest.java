package io.vanillabp.integration.runtime.outbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;

import org.bson.Document;
import org.eclipse.microprofile.config.spi.ConfigProviderResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mongodb.MongoDBContainer;
import org.testcontainers.utility.DockerImageName;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.Sorts;

import io.quarkus.runtime.StartupEvent;
import io.smallrye.config.PropertiesConfigSource;
import io.smallrye.config.SmallRyeConfig;
import io.smallrye.config.SmallRyeConfigBuilder;
import io.vanillabp.integration.adapter.migration.config.PhaseTwoOutboxProperties;
import io.vanillabp.integration.adapter.migration.mongo.MongoSchema;
import io.vanillabp.integration.adapter.migration.observability.VanillaBpMetrics;
import io.vanillabp.integration.adapter.migration.processservice.MigrationProcessService;
import io.vanillabp.integration.adapter.migration.processservice.PhaseTwoRouter;
import io.vanillabp.integration.runtime.config.QuarkusMigrationAdapterProperties;
import io.vanillabp.integration.runtime.mongo.MongoIndexes;
import io.vanillabp.integration.runtime.test.InstanceDouble;
import io.vanillabp.integration.spi.PhaseOperation;
import io.vanillabp.integration.test.utils.ContainerImages;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.integration.test.utils.SuppressOutputExtension.SuppressBackgroundOutput;

/**
 * The two queries which tell a scaler from outside whether the MongoDB outbox of Quarkus
 * owes work: the moment the earliest entry is due, and the number of entries which are due
 * now. The wiki page "Scaling to zero" gives them to an operator. This test runs them as the
 * page writes them, on the collection and the indexes the store creates.
 * <p>
 * The store has the first query as well. Its poller sleeps until the moment the query
 * answers. So the test compares both answers. If the store changes what it waits for, the
 * documented query has to follow. The Spring Boot store keeps the same layout and has the same
 * test, because its dispatcher is a class of its own. Like the other tests of this dispatcher,
 * this one lives in the package of the class, because it fills the injection points the same
 * way as the container does.
 */
@ExtendWith(SuppressOutputExtension.class)
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@SuppressBackgroundOutput
@Testcontainers
public class TheScalerQueryOfTheMongoStoreTest {

  private static final String DATABASE = "scaler-query-test";

  private static final String COLLECTION = new PhaseTwoOutboxProperties().getMongo().getCollection();

  private static final int BLOCK_AFTER_ATTEMPTS = new PhaseTwoOutboxProperties().getBlockAfterAttempts();

  /**
   * The filter of the earliest due moment, as the wiki page writes it. The page sorts by
   * <code>nextAttemptAt</code> and takes the first document.
   */
  private static final String EARLIEST_DUE_FILTER = """
      {"status": "OPEN", "attempts": {"$lt": %d}}""".formatted(BLOCK_AFTER_ATTEMPTS);

  /**
   * What is due now, as the wiki page writes it for the KEDA MongoDB trigger, which counts
   * the documents a filter matches. <code>$$NOW</code> is the clock of the database server, and
   * a BSON date is a moment in UTC. So there is no time zone in this comparison.
   */
  private static final String DUE_NOW_FILTER = """
      {"status": "OPEN", "attempts": {"$lt": %d}, "$expr": {"$lte": ["$nextAttemptAt", "$$NOW"]}}"""
      .formatted(BLOCK_AFTER_ATTEMPTS);

  private static final String MODULE = "scaler-module";

  private static final String PROCESS = "ScalerProcess";

  private static final String AGGREGATE = "4711";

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

  private static final TimeZone ZONE_OF_THE_BUILD = TimeZone.getDefault();

  @Container
  static MongoDBContainer mongoDb = new MongoDBContainer(DockerImageName.parse(ContainerImages.MONGODB));

  @Mock
  private MigrationProcessService<Object> processService;

  private MongoClient mongoClient;

  private SmallRyeConfig config;

  @BeforeEach
  public void anEmptyCollectionWithTheIndexesOfTheStore() {

    mongoClient = MongoClients.create(mongoDb.getConnectionString());
    theCollectionOf(mongoClient).deleteMany(new Document());
    MongoIndexes.createOn(theCollectionOf(mongoClient), MongoSchema.OUTBOX_INDEXES);

    config = new SmallRyeConfigBuilder()
        .withMapping(QuarkusMigrationAdapterProperties.class)
        .withSources(
            new PropertiesConfigSource(
                Map
                    .of(
                        "quarkus.mongodb.database", DATABASE,
                        "vanillabp.outbox.attempt-frequency", FIRST_RETRY_AFTER.toString(),
                        "vanillabp.outbox.poll-interval", "PT0.2S"), "the test", 500))
        .build();
    ConfigProviderResolver
        .instance()
        .registerConfig(config, Thread.currentThread().getContextClassLoader());

  }

  @AfterEach
  public void disconnect() {

    TimeZone.setDefault(ZONE_OF_THE_BUILD);
    ConfigProviderResolver
        .instance()
        .releaseConfig(config);
    mongoClient.close();

  }

  private PhaseTwoRouter aRouterWhichFails() {

    when(processService.getWorkflowModuleId()).thenReturn(MODULE);
    when(processService.getBpmnProcessId()).thenReturn(PROCESS);
    when(processService.convertAggregateId(AGGREGATE)).thenReturn(AGGREGATE);
    Mockito
        .doThrow(new IllegalStateException("the BPMS is not reachable"))
        .when(processService)
        .executePhaseTwo(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyBoolean());
    final var router = new PhaseTwoRouter();
    router.register(processService);
    return router;

  }

  /**
   * The real dispatcher on the real collection. Its injection points are filled the same way
   * as the container fills them.
   */
  private MongoPhaseTwoOutboxDispatcher aDispatcher() {

    final var dispatcher = new MongoPhaseTwoOutboxDispatcher();
    dispatcher.mongoClient = InstanceDouble.of(List.of(mongoClient));
    dispatcher.phaseTwoRouter = InstanceDouble.of(List.of(aRouterWhichFails()));
    dispatcher.vanillaBpMetrics = InstanceDouble.of(List.of(VanillaBpMetrics.NONE));
    return dispatcher;

  }

  /**
   * The moment the store's poller sleeps until. The method is private, because only the poller
   * asks it. The test reads it as it is, so that the comparison is with the store's own
   * answer and not with a copy of its query.
   */
  private static Instant theMomentTheStoreWaitsFor(
      final MongoPhaseTwoOutboxDispatcher dispatcher) throws Exception {

    final var method = MongoPhaseTwoOutboxDispatcher.class.getDeclaredMethod("earliestDueAt");
    method.setAccessible(true);
    return (Instant) method.invoke(dispatcher);

  }

  private void anEntry(
      final String status,
      final int attempts,
      final Instant nextAttemptAt) {

    final var id = UUID.randomUUID().toString();
    final var document = new Document()
        .append("_id", id)
        .append("workflowModuleId", MODULE)
        .append("bpmnProcessId", PROCESS)
        .append("operation", PhaseOperation.START_WORKFLOW.name())
        .append("aggregateId", AGGREGATE)
        .append("adapterId", "dummy")
        .append("idempotencyKey", id)
        .append("dedupKey", id)
        .append("status", status)
        .append("createdAt", Date.from(nextAttemptAt.minus(Duration.ofHours(4))))
        .append("attempts", attempts)
        .append("nextAttemptAt", Date.from(nextAttemptAt));
    if (MongoPhaseTwoOutbox.STATUS_DONE.equals(status)) {
      document.append("doneAt", Date.from(nextAttemptAt));
    }
    theCollectionOf(mongoClient).insertOne(document);

  }

  /**
   * The collection as a scaler sees it, through a client of its own.
   */
  private static MongoCollection<Document> theCollectionOf(
      final MongoClient client) {

    return client.getDatabase(DATABASE).getCollection(COLLECTION);

  }

  private static Instant earliestDue(
      final MongoCollection<Document> collection) {

    final var first = collection
        .find(Document.parse(EARLIEST_DUE_FILTER))
        .projection(Projections.include("nextAttemptAt"))
        .sort(Sorts.ascending("nextAttemptAt"))
        .limit(1)
        .first();
    return first == null ? null : first.getDate("nextAttemptAt").toInstant();

  }

  private static long dueNow(
      final MongoCollection<Document> collection) {

    return collection.countDocuments(Document.parse(DUE_NOW_FILTER));

  }

  private Document theOnlyEntry() {

    final var entry = theCollectionOf(mongoClient).find().first();
    assertNotNull(entry, "the entry is gone");
    return entry;

  }

  @Test
  @DisplayName("After the application stopped, the query names the retry which the store planned")
  public void theQueryNamesThePlannedRetryWhileNoApplicationRuns() throws Exception {

    anEntry(MongoPhaseTwoOutbox.STATUS_OPEN, 0, Instant.now());
    final var dispatcher = aDispatcher();
    final Instant plannedByTheStore;
    try {
      dispatcher.onStart(new StartupEvent());
      final var deadline = System.currentTimeMillis() + UNTIL_IT_HAPPENED.toMillis();
      while (theOnlyEntry().getInteger("attempts") != 1 || theOnlyEntry().get("leasedBy") != null) {
        assertTrue(System.currentTimeMillis() < deadline, "the first attempt never ended");
        Thread.sleep(50);
      }
      plannedByTheStore = theMomentTheStoreWaitsFor(dispatcher);
    } finally {
      dispatcher.shutdown();
    }
    assertNotNull(plannedByTheStore, "the store waits for nothing, although its entry failed once");
    assertTrue(
        plannedByTheStore.isAfter(Instant.now().plus(FIRST_RETRY_AFTER).minus(Duration.ofMinutes(1))),
        "the store planned the retry one attempt frequency ahead, not at "
            + plannedByTheStore);

    // the application is gone. Only the database answers now
    try (var scaler = MongoClients.create(mongoDb.getConnectionString())) {
      final var collection = theCollectionOf(scaler);
      assertEquals(plannedByTheStore, earliestDue(collection),
          "the query and the store disagree about the next moment");
      assertEquals(0, dueNow(collection), "the retry is minutes ahead, so nothing is due now");
    }

  }

  @Test
  @DisplayName("The count takes what was due a second ago, and nothing in an hour, nothing blocked, nothing used up")
  public void theCountIsRightAtTheEdges() throws Exception {

    final var now = Instant.now();
    anEntry(MongoPhaseTwoOutbox.STATUS_OPEN, 0, now.minusSeconds(1));
    anEntry(MongoPhaseTwoOutbox.STATUS_OPEN, 0, now.plus(Duration.ofHours(1)));
    // all of these are older than the one which counts, so the earliest moment shows whether
    // the query really leaves them out
    anEntry(MongoPhaseTwoOutbox.STATUS_BLOCKED, 3, now.minus(Duration.ofHours(2)));
    anEntry(MongoPhaseTwoOutbox.STATUS_OPEN, BLOCK_AFTER_ATTEMPTS, now.minus(Duration.ofHours(2)));
    anEntry(MongoPhaseTwoOutbox.STATUS_DONE, 1, now.minus(Duration.ofHours(3)));

    try (var scaler = MongoClients.create(mongoDb.getConnectionString())) {
      final var collection = theCollectionOf(scaler);
      assertEquals(1, dueNow(collection), "only the entry which was due a second ago is owed now");
      final var earliest = earliestDue(collection);
      assertEquals(now.minusSeconds(1).toEpochMilli(), earliest.toEpochMilli(),
          "the earliest due entry is the one of a second ago");
      assertEquals(theMomentTheStoreWaitsFor(aDispatcher()), earliest, "the query and the store disagree");
    }

  }

  @Test
  @DisplayName("Both queries are answered from an index which the store creates")
  public void bothQueriesUseAnIndexOfTheStore() {

    anEntry(MongoPhaseTwoOutbox.STATUS_OPEN, 0, Instant.now().minusSeconds(1));
    anEntry(MongoPhaseTwoOutbox.STATUS_DONE, 1, Instant.now().minus(Duration.ofHours(1)));

    final var collection = theCollectionOf(mongoClient);
    final var plans = new Document[]{
        collection
            .find(Document.parse(EARLIEST_DUE_FILTER))
            .sort(Sorts.ascending("nextAttemptAt"))
            .limit(1)
            .explain(), collection.find(Document.parse(DUE_NOW_FILTER)).explain()
    };
    for (final var plan : plans) {
      final var winningPlan = plan
          .get("queryPlanner", Document.class)
          .get("winningPlan")
          .toString();
      assertTrue(winningPlan.contains("IXSCAN"), "the query is not answered from an index: "
          + winningPlan);
      assertFalse(winningPlan.contains("COLLSCAN"), "the query reads the whole collection: "
          + winningPlan);
    }

  }

  /**
   * A BSON date is a moment in UTC, and <code>$$NOW</code> is the clock of the server. So the
   * zone of the application which wrote the entry does not enter the count. Kiritimati is
   * fourteen hours ahead of UTC, Los Angeles eight behind. The JDBC store has the case where it
   * matters.
   */
  @Test
  @DisplayName("The count is right for entries written fourteen hours ahead of UTC")
  public void theCountIsRightForAWriterAheadOfUtc() {

    assertTheCountIsRightForEntriesWrittenIn("Pacific/Kiritimati");

  }

  @Test
  @DisplayName("The count is right for entries written eight hours behind UTC")
  public void theCountIsRightForAWriterBehindUtc() {

    assertTheCountIsRightForEntriesWrittenIn("America/Los_Angeles");

  }

  private void assertTheCountIsRightForEntriesWrittenIn(
      final String zoneOfTheWriter) {

    TimeZone.setDefault(TimeZone.getTimeZone(zoneOfTheWriter));
    final var now = Instant.now();
    anEntry(MongoPhaseTwoOutbox.STATUS_OPEN, 0, now.minusSeconds(1));
    anEntry(MongoPhaseTwoOutbox.STATUS_OPEN, 0, now.plus(Duration.ofHours(1)));
    TimeZone.setDefault(ZONE_OF_THE_BUILD);

    try (var scaler = MongoClients.create(mongoDb.getConnectionString())) {
      assertEquals(1, dueNow(theCollectionOf(scaler)), "the count depends on the zone of the writer");
    }

  }

}
