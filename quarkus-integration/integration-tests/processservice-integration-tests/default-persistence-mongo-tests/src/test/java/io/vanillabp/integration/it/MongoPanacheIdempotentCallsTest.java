package io.vanillabp.integration.it;

import static io.vanillabp.integration.spi.IdempotentCalls.Guarantee.AT_LEAST_ONCE;
import static io.vanillabp.integration.spi.IdempotentCalls.Guarantee.AT_MOST_ONCE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.bson.Document;
import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCollection;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.QuarkusExtensionTest;
import io.vanillabp.integration.runtime.delivery.MongoTaskDeliveryLog;
import io.vanillabp.integration.spi.IdempotentCalls;
import io.vanillabp.integration.spi.SameCallIsRunningException;
import io.vanillabp.integration.test.persistence.MongoRepositoryAggregate;
import io.vanillabp.integration.test.persistence.MongoRepositoryAggregateRepository;
import io.vanillabp.integration.test.persistence.MongoRepositoryWorkflowService;
import io.vanillabp.integration.test.persistence.SingleTaskWiringSource;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import jakarta.inject.Inject;

/**
 * {@link IdempotentCalls} on Quarkus with MongoDB Panache. Panache joins the JTA transaction with a
 * MongoDB transaction, and the reservation goes through its session.
 */
@ExtendWith(SuppressOutputExtension.class)
public class MongoPanacheIdempotentCallsTest {

  private static final String DATABASE = "panache-idempotent-calls-it";

  @RegisterExtension
  static final QuarkusExtensionTest extensionTest = new QuarkusExtensionTest()
      .withApplicationRoot(jar -> jar
          .addAsResource("application.yaml")
          .addClass(MongoRepositoryAggregate.class)
          .addClass(MongoRepositoryAggregateRepository.class)
          .addClass(MongoRepositoryWorkflowService.class)
          .addClass(SingleTaskWiringSource.class)
          .addAsResource(new StringAsset("not parsed by the dummy adapter"), "processes/dummy/TestProcess.bpmn")
          .addAsResource("workflow-module-descriptor/workflow-module", "META-INF/workflow-module"))
      .overrideConfigKey("quarkus.mongodb.database", DATABASE)
      .overrideConfigKey("vanillabp.idempotency.collection", "calls-of-this-test");

  @Inject
  IdempotentCalls idempotentCalls;

  @Inject
  MongoTaskDeliveryLog deliveryLog;

  @Inject
  MongoClient mongoClient;

  @BeforeEach
  public void emptyTheCollection() {

    collection().deleteMany(new Document());

  }

  private MongoCollection<Document> collection() {

    return mongoClient
        .getDatabase(DATABASE)
        .getCollection("calls-of-this-test");

  }

  @Test
  @DisplayName("A repeated key takes the way of a repetition")
  public void aRepeatedKey() {

    for (final var expected : new String[]{
        "worked", "again"
    }) {
      assertEquals(
          expected,
          QuarkusTransaction
              .requiringNew()
              .call(() -> idempotentCalls.onceForKey("key", AT_LEAST_ONCE, () -> "worked", () -> "again")));
    }

  }

  @Test
  @DisplayName("The reservation rolls back with the work, and one of its own does not")
  public void theRollback() {

    assertThrows(UnsupportedOperationException.class, () -> QuarkusTransaction.requiringNew().run(() -> {
      assertTrue(idempotentCalls.firstTimeForKey("running", AT_LEAST_ONCE));
      assertTrue(idempotentCalls.firstTimeForKey("own", AT_MOST_ONCE));
      throw new UnsupportedOperationException();
    }));

    assertFalse(idempotentCalls.firstTimeForKey("own", AT_MOST_ONCE));
    assertEquals(1, collection().countDocuments());
    assertTrue(
        QuarkusTransaction
            .requiringNew()
            .call(() -> idempotentCalls.firstTimeForKey("running", AT_LEAST_ONCE)));

  }

  @Test
  @DisplayName("Of two callers at the same time one wins, and the other one rolls back")
  public void twoCallersAtTheSameTime() {

    QuarkusTransaction.requiringNew().run(() -> {
      assertTrue(idempotentCalls.firstTimeForKey("key", AT_LEAST_ONCE));
      assertEquals(0, collection().countDocuments(), "nobody outside of the transaction sees it");
      // MongoDB answers the second insert at once, it does not wait for the first transaction
      CompletableFuture
          .runAsync(() -> assertThrows(
              SameCallIsRunningException.class,
              () -> QuarkusTransaction
                  .requiringNew()
                  .run(() -> idempotentCalls.firstTimeForKey("key", AT_LEAST_ONCE))))
          .join();
    });

    assertEquals(1, collection().countDocuments());

  }

  @Test
  @DisplayName("Without a transaction the call fails and says what to do")
  public void withoutATransaction() {

    final var message = assertThrows(
        IllegalStateException.class,
        () -> idempotentCalls.firstTimeForKey("key", AT_LEAST_ONCE))
        .getMessage();

    assertTrue(message.contains("No transaction is active!"), message);

  }

  @Test
  @DisplayName("The retention removes an old reservation, by the cleanup of the delivery log")
  public void theRetention() {

    idempotentCalls.firstTimeForKey("old", AT_MOST_ONCE);
    idempotentCalls.firstTimeForKey("young", AT_MOST_ONCE);
    // as VanillaBP builds it. A task comes back late, so its key is kept longer
    idempotentCalls.firstTimeForKey("vanillabp|task", AT_MOST_ONCE);
    idempotentCalls.firstTimeForKey("vanillabp|task of last month", AT_MOST_ONCE);
    makeOlder("old", Duration.ofHours(30));
    makeOlder("vanillabp|task", Duration.ofHours(30));
    makeOlder("vanillabp|task of last month", Duration.ofDays(31));

    deliveryLog.getRetentionCleanup().cleanUpWhereSomethingWasRecorded();

    assertEquals(2, collection().countDocuments());
    assertEquals(
        2,
        collection()
            .countDocuments(new Document("_id", new Document("$in", List.of("young", "vanillabp|task")))));

  }

  private void makeOlder(
      final String key,
      final Duration age) {

    collection()
        .updateOne(
            new Document("_id", key),
            new Document("$set", new Document("recordedAt", Date.from(Instant.now().minus(age)))));

  }

  private String fails() {

    throw new UnsupportedOperationException();

  }

  @Test
  @DisplayName("The key of a failed work goes: a second try works, and so does a later call")
  public void theWorkFails() {

    QuarkusTransaction.requiringNew().run(() -> {
      assertThrows(
          UnsupportedOperationException.class,
          () -> idempotentCalls.onceForKey("tried again", AT_LEAST_ONCE, this::fails, () -> "again"));
      assertEquals(
          "worked",
          idempotentCalls.onceForKey("tried again", AT_LEAST_ONCE, () -> "worked", () -> "again"));
      assertThrows(
          UnsupportedOperationException.class,
          () -> idempotentCalls.onceForKey("caught", AT_LEAST_ONCE, this::fails, () -> "again"));
    });

    assertEquals(1, collection().countDocuments());
    assertEquals(
        "worked",
        QuarkusTransaction
            .requiringNew()
            .call(() -> idempotentCalls.onceForKey("caught", AT_LEAST_ONCE, () -> "worked", () -> "again")));

  }

  @Test
  @DisplayName("At most once waits for a transaction which holds the key, and then counts as a repetition")
  public void atMostOnceWaits() throws Exception {

    final var second = QuarkusTransaction.requiringNew().call(() -> {
      assertTrue(idempotentCalls.firstTimeForKey("key", AT_LEAST_ONCE));
      final var waiting = CompletableFuture.supplyAsync(() -> idempotentCalls.firstTimeForKey("key", AT_MOST_ONCE));
      // it cannot end before this transaction does, however long the test looks at it
      assertThrows(TimeoutException.class, () -> waiting.get(1, TimeUnit.SECONDS));
      return waiting;
    });

    assertFalse(second.get(1, TimeUnit.MINUTES));

  }

}
