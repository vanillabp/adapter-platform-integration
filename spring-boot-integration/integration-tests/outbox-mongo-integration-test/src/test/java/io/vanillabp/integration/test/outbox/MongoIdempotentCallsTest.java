package io.vanillabp.integration.test.outbox;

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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.mongodb.autoconfigure.MongoClientSettingsBuilderCustomizer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mongodb.MongoDBContainer;
import org.testcontainers.utility.DockerImageName;

import com.mongodb.ConnectionString;

import io.vanillabp.integration.delivery.MongoTaskDeliveryLog;
import io.vanillabp.integration.idempotency.MongoIdempotentCallStore;
import io.vanillabp.integration.spi.IdempotentCalls;
import io.vanillabp.integration.spi.SameCallIsRunningException;
import io.vanillabp.integration.test.utils.CapturedOutput;
import io.vanillabp.integration.test.utils.ContainerImages;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * {@link IdempotentCalls} on Spring Boot with MongoDB and its transactions.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
@SpringBootTest(classes = {
    TestApplication.class, MongoIdempotentCallsTest.MongoConnection.class
})
@Testcontainers
public class MongoIdempotentCallsTest {

  private static final String COLLECTION = "vanillabp-idempotent-calls";

  @Container
  static MongoDBContainer mongoDb = new MongoDBContainer(DockerImageName.parse(ContainerImages.MONGODB))
      // MongoDB transactions require a replica set
      .withReplicaSet()
      .waitingFor(Wait.forLogMessage(".*Waiting for connections.*", 1))
      .withExposedPorts(27017);

  @TestConfiguration
  static class MongoConnection {

    @Bean
    MongoClientSettingsBuilderCustomizer mongoUriCustomizer() {
      return builder -> builder.applyConnectionString(new ConnectionString(mongoDb.getReplicaSetUrl()));
    }

  }

  @Autowired
  private IdempotentCalls idempotentCalls;

  @Autowired
  private TransactionTemplate transactionTemplate;

  @Autowired
  private MongoTemplate mongoTemplate;

  @Autowired
  private MongoTaskDeliveryLog deliveryLog;

  @BeforeEach
  public void emptyTheCollection() {

    mongoTemplate.getCollection(COLLECTION).deleteMany(new Document());

  }

  private long reservations() {

    return mongoTemplate.getCollection(COLLECTION).countDocuments();

  }

  @Test
  @DisplayName("A repeated key takes the way of a repetition")
  public void aRepeatedKey() {

    for (final var expected : new String[]{
        "worked", "again"
    }) {
      assertEquals(
          expected,
          transactionTemplate
              .execute(status -> idempotentCalls.onceForKey("key", AT_LEAST_ONCE, () -> "worked", () -> "again")));
    }

  }

  @Test
  @DisplayName("The reservation rolls back with the work, and one of its own does not")
  public void theRollback() {

    transactionTemplate.executeWithoutResult(status -> {
      assertTrue(idempotentCalls.firstTimeForKey("running", AT_LEAST_ONCE));
      assertTrue(idempotentCalls.firstTimeForKey("own", AT_MOST_ONCE));
      status.setRollbackOnly();
    });

    assertFalse(idempotentCalls.firstTimeForKey("own", AT_MOST_ONCE));
    assertEquals(1, reservations());
    assertEquals(
        Boolean.TRUE,
        transactionTemplate.execute(status -> idempotentCalls.firstTimeForKey("running", AT_LEAST_ONCE)));

  }

  @Test
  @DisplayName("Of two callers at the same time one wins, and the other one rolls back")
  public void twoCallersAtTheSameTime() {

    transactionTemplate.executeWithoutResult(status -> {
      assertTrue(idempotentCalls.firstTimeForKey("key", AT_LEAST_ONCE));
      // MongoDB answers the second insert at once, it does not wait for the first transaction
      CompletableFuture
          .runAsync(() -> assertThrows(
              SameCallIsRunningException.class,
              () -> transactionTemplate
                  .execute(second -> idempotentCalls.firstTimeForKey("key", AT_LEAST_ONCE))))
          .join();
    });

    assertEquals(1, reservations());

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

    assertEquals(2, reservations());
    assertEquals(
        2,
        mongoTemplate.getCollection(COLLECTION)
            .countDocuments(new Document("_id", new Document("$in", List.of("young", "vanillabp|task")))));

  }

  private void makeOlder(
      final String key,
      final Duration age) {

    mongoTemplate.getCollection(COLLECTION)
        .updateOne(
            new Document("_id", key),
            new Document("$set", new Document("recordedAt", Date.from(Instant.now().minus(age)))));

  }

  /**
   * A transaction which is not one of MongoDB, as an application has it with JPA next to MongoDB or
   * without a replica set.
   */
  private static class AnotherTransaction extends AbstractPlatformTransactionManager {

    private static final long serialVersionUID = 1L;

    @Override
    protected Object doGetTransaction() {
      return new Object();
    }

    @Override
    protected void doBegin(
        final Object transaction,
        final org.springframework.transaction.TransactionDefinition definition) {
    }

    @Override
    protected void doCommit(
        final DefaultTransactionStatus status) {
    }

    @Override
    protected void doRollback(
        final DefaultTransactionStatus status) {
    }

  }

  @Test
  @DisplayName("In a transaction which is not one of MongoDB, a rollback deletes the reservation")
  public void anotherTransaction() {

    final var another = new TransactionTemplate(new AnotherTransaction());

    another.executeWithoutResult(status -> {
      assertTrue(idempotentCalls.firstTimeForKey("key", AT_LEAST_ONCE));
      status.setRollbackOnly();
    });
    assertEquals(0, reservations());

    another.executeWithoutResult(status -> assertTrue(idempotentCalls.firstTimeForKey("key", AT_LEAST_ONCE)));
    assertEquals(1, reservations());

  }

  @Test
  @DisplayName("Where the application manages its schema, the missing index is named and nothing fails")
  public void theIndexOfAnApplicationWithItsOwnSchema(
      final CapturedOutput output) {

    final var store = new MongoIdempotentCallStore(mongoTemplate, "calls-without-an-index");

    store.prepare(false);

    assertTrue(output.getAll().contains("'calls-without-an-index' is missing 1 of the indexes"), output.getAll());
    assertTrue(store.reserveInATransactionOfItsOwn("key", null, Instant.now()));

  }

  private String fails() {

    throw new UnsupportedOperationException();

  }

  @Test
  @DisplayName("The key of a failed work goes, with a MongoDB transaction and without one")
  public void theWorkFails() {

    for (final var template : new TransactionTemplate[]{
        transactionTemplate, new TransactionTemplate(new AnotherTransaction())
    }) {
      emptyTheCollection();
      template.executeWithoutResult(status -> {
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
      assertEquals(1, reservations());
      assertEquals(
          "worked",
          template
              .execute(status -> idempotentCalls.onceForKey("caught", AT_LEAST_ONCE, () -> "worked", () -> "again")));
    }

  }

  @Test
  @DisplayName("A late rollback does not delete the key which another call reserved in the meantime")
  public void aLateRollback() {

    final var another = new TransactionTemplate(new AnotherTransaction());

    another.executeWithoutResult(status -> {
      assertThrows(
          UnsupportedOperationException.class,
          () -> idempotentCalls.onceForKey("key", AT_LEAST_ONCE, this::fails, () -> "again"));
      CompletableFuture
          .runAsync(
              () -> another
                  .executeWithoutResult(
                      second -> assertTrue(idempotentCalls.firstTimeForKey("key", AT_LEAST_ONCE))))
          .join();
      status.setRollbackOnly();
    });

    assertEquals(1, reservations());

  }

  @Test
  @DisplayName("At most once waits for a transaction which holds the key, and then counts as a repetition")
  public void atMostOnceWaits() throws Exception {

    final var second = transactionTemplate.execute(status -> {
      assertTrue(idempotentCalls.firstTimeForKey("key", AT_LEAST_ONCE));
      final var waiting = CompletableFuture.supplyAsync(() -> idempotentCalls.firstTimeForKey("key", AT_MOST_ONCE));
      // it cannot end before this transaction does, however long the test looks at it
      assertThrows(TimeoutException.class, () -> waiting.get(1, TimeUnit.SECONDS));
      return waiting;
    });

    assertFalse(second.get(1, TimeUnit.MINUTES));

  }

}
