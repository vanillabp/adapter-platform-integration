package io.vanillabp.integration.runtime.idempotency;

import java.time.Instant;
import java.util.Date;
import java.util.regex.Pattern;

import org.bson.Document;
import org.bson.types.ObjectId;
import org.eclipse.microprofile.config.ConfigProvider;

import com.mongodb.MongoWriteException;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCollection;

import io.vanillabp.integration.adapter.migration.delivery.TaskDeliveryRetentionCleanup;
import io.vanillabp.integration.adapter.migration.idempotency.IdempotentCallStore;
import io.vanillabp.integration.adapter.migration.mongo.MongoSchema;
import io.vanillabp.integration.adapter.migration.transaction.TransactionLoss;
import io.vanillabp.integration.runtime.config.QuarkusMigrationAdapterProperties;
import io.vanillabp.integration.runtime.delivery.MongoTaskDeliveryLog;
import io.vanillabp.integration.runtime.mongo.MongoIndexes;
import io.vanillabp.integration.runtime.mongo.MongoSessions;
import io.vanillabp.integration.runtime.processservice.QuarkusPersistenceTechnology;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.transaction.Status;
import jakarta.transaction.Synchronization;
import jakarta.transaction.TransactionSynchronizationRegistry;
import lombok.extern.slf4j.Slf4j;

/**
 * The store in the MongoDB of a Quarkus application. The key is the id of the document.
 * <p>
 * A reservation in the running transaction goes through the session which MongoDB Panache bound to
 * it. Without Panache there is no such session. Then the document is written at once, and deleted
 * again if the transaction does not commit, as in the delivery log. That has two consequences. A
 * process which dies in between leaves a reservation behind although the work is lost, so
 * <code>AT_LEAST_ONCE</code> does not hold for that one call. And a second call sees the key before
 * the first one committed, so it counts as a repetition and gets no exception.
 */
@ApplicationScoped
@Slf4j
public class QuarkusMongoIdempotentCallStore implements QuarkusIdempotentCallStore {

  private static final int DUPLICATE_KEY = 11000;

  /**
   * Tells two reservations of one key apart.
   */
  private static final String RESERVATION = "reservation";

  private static final Pattern BUILT_BY_VANILLABP = Pattern
      .compile("^"
          + Pattern.quote(IdempotentCallStore.PREFIX_OF_VANILLABP));

  @Inject
  Instance<MongoClient> mongoClient;

  @Inject
  TransactionSynchronizationRegistry transactionRegistry;

  @Inject
  MongoTaskDeliveryLog deliveryLog;

  /**
   * The CDI container creates it.
   */
  public QuarkusMongoIdempotentCallStore() {
  }

  @Override
  public QuarkusPersistenceTechnology.Technology technology() {

    return QuarkusPersistenceTechnology.Technology.MONGO;

  }

  @Override
  public boolean isAvailable() {

    return mongoClient.isResolvable();

  }

  @Override
  public TaskDeliveryRetentionCleanup cleanup() {

    return deliveryLog.getRetentionCleanup();

  }

  @Override
  public IdempotentCallStore create(
      final QuarkusMigrationAdapterProperties.IdempotencyProperties properties) {

    final var database = ConfigProvider
        .getConfig()
        .getOptionalValue("quarkus.mongodb.database", String.class)
        .orElseThrow(() -> new IllegalStateException(
            """
                IdempotentCalls needs the name of the MongoDB database! Set the property \
                'quarkus.mongodb.database' (the same database the workflow aggregates live in)."""));
    return new Store(
        mongoClient
            .get()
            .getDatabase(database)
            .getCollection(properties.collection()));

  }

  /**
   * The store on one collection.
   */
  private final class Store implements IdempotentCallStore {

    private final MongoCollection<Document> collection;

    private Store(
        final MongoCollection<Document> collection) {

      this.collection = collection;

    }

    @Override
    public String describe() {

      return "collection '%s'"
          .formatted(
              collection
                  .getNamespace()
                  .getCollectionName());

    }

    @Override
    public void prepare(
        final boolean createSchema) {

      if (createSchema) {
        MongoIndexes.createOn(collection, MongoSchema.IDEMPOTENT_CALL_INDEXES);
      } else {
        // MongoDB creates the collection with the first document, so only the index can be missing
        MongoIndexes.reportMissingOn(collection, MongoSchema.IDEMPOTENT_CALL_INDEXES);
      }

    }

    @Override
    public boolean reserveInATransactionOfItsOwn(
        final String key,
        final String context,
        final Instant reservedAt) {

      if (collection.find(byKey(key)).first() != null) {
        return false;
      }
      try {
        collection.insertOne(document(key, context, reservedAt));
        return true;
      } catch (final MongoWriteException e) {
        if (e.getError().getCode() == DUPLICATE_KEY) {
          // somebody else reserved it between the two commands
          return false;
        }
        throw e;
      }

    }

    @Override
    public boolean reserveInTheRunningTransaction(
        final String key,
        final String context,
        final Instant reservedAt) {

      if (transactionRegistry.getTransactionStatus() == Status.STATUS_NO_TRANSACTION) {
        throw IdempotentCallStore.noTransactionToJoin("No transaction is active!");
      }
      final var session = MongoSessions.activeSession(transactionRegistry);
      final var found = session != null
          ? collection.find(session, byKey(key))
          : collection.find(byKey(key));
      if (found.first() != null) {
        return false;
      }
      final var reservation = document(key, context, reservedAt);
      try {
        if (session != null) {
          collection.insertOne(session, reservation);
        } else {
          collection.insertOne(reservation);
          deleteUnlessCommitted(reservation);
        }
        return true;
      } catch (final RuntimeException e) {
        // two calls with one key can both get here. MongoDB answers the second one with a write
        // conflict and ends its transaction. That is right, because the other call won
        if (((e instanceof final MongoWriteException write) && (write.getError()
            .getCode() == DUPLICATE_KEY)) || TransactionLoss
                .endedTheTransaction(e)) {
          throw IdempotentCallStore.sameCallIsRunning(key, e);
        }
        throw e;
      }

    }

    @Override
    public void takeBackInTheRunningTransaction(
        final String key) {

      final var session = MongoSessions.activeSession(transactionRegistry);
      if (session != null) {
        collection.deleteOne(session, byKey(key));
      } else {
        collection.deleteOne(byKey(key));
      }

    }

    private void deleteUnlessCommitted(
        final Document reservation) {

      transactionRegistry.registerInterposedSynchronization(new Synchronization() {

        @Override
        public void beforeCompletion() {
        }

        @Override
        public void afterCompletion(
            final int status) {

          if (status == Status.STATUS_COMMITTED) {
            return;
          }
          try {
            // only this reservation. The key may have been taken back and reserved by another call
            collection
                .deleteOne(
                    byKey(reservation.getString("_id"))
                        .append(RESERVATION, reservation.get(RESERVATION)));
          } catch (final RuntimeException e) {
            log
                .error(
                    "The key '{}' could not be deleted from {} after its transaction did not "
                        + "commit! The next call with this key counts as a repetition, although its "
                        + "work was rolled back - delete the document yourself.",
                    reservation.getString("_id"),
                    describe(),
                    e);
          }

        }

      });

    }

    @Override
    public long deleteKeysOfTheApplication(
        final Instant reservedBefore) {

      return delete(new Document("$not", BUILT_BY_VANILLABP), reservedBefore);

    }

    @Override
    public long deleteKeysOfVanillaBp(
        final Instant reservedBefore) {

      return delete(BUILT_BY_VANILLABP, reservedBefore);

    }

    private long delete(
        final Object keys,
        final Instant reservedBefore) {

      return collection
          .deleteMany(
              new Document("recordedAt", new Document("$lt", Date.from(reservedBefore)))
                  .append("_id", keys))
          .getDeletedCount();

    }

    private static Document byKey(
        final String key) {

      return new Document("_id", key);

    }

    private static Document document(
        final String key,
        final String context,
        final Instant reservedAt) {

      return byKey(key)
          .append("recordedAt", Date.from(reservedAt))
          .append("context", context)
          .append(RESERVATION, new ObjectId());

    }

  }

}
