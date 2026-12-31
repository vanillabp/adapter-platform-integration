package io.vanillabp.integration.idempotency;

import java.time.Instant;
import java.util.Date;
import java.util.regex.Pattern;

import org.bson.Document;
import org.bson.types.ObjectId;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.SessionSynchronization;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import io.vanillabp.integration.adapter.migration.idempotency.IdempotentCallStore;
import io.vanillabp.integration.adapter.migration.mongo.MongoSchema;
import io.vanillabp.integration.adapter.migration.transaction.TransactionLoss;
import io.vanillabp.integration.mongo.MongoIndexes;
import lombok.extern.slf4j.Slf4j;

/**
 * The reservations in MongoDB, written through Spring Data. The key is the id of the document.
 * <p>
 * Where the running transaction is not one of MongoDB, the document is written at once. It is
 * deleted again if that transaction does not commit, as in the delivery log. That has two
 * consequences. A process which dies in between leaves a reservation behind although the work is
 * lost, so <code>AT_LEAST_ONCE</code> does not hold for that one call. And a second call sees the key
 * before the first one committed, so it counts as a repetition and gets no exception.
 */
@Slf4j
public class MongoIdempotentCallStore implements IdempotentCallStore {

  /**
   * Tells two reservations of one key apart.
   */
  private static final String RESERVATION = "reservation";

  private static final Pattern BUILT_BY_VANILLABP = Pattern
      .compile("^"
          + Pattern.quote(PREFIX_OF_VANILLABP));

  private final MongoTemplate mongoTemplate;

  private final MongoTemplate withoutTransactions;

  private final String collection;

  /**
   * Builds the store, and nothing more.
   *
   * @param mongoTemplate The template which takes part in the transactions of the application
   * @param collection The collection
   */
  public MongoIdempotentCallStore(
      final MongoTemplate mongoTemplate,
      final String collection) {

    this.mongoTemplate = mongoTemplate;
    this.withoutTransactions = new MongoTemplate(
        mongoTemplate.getMongoDatabaseFactory(), mongoTemplate.getConverter());
    this.withoutTransactions.setSessionSynchronization(SessionSynchronization.NEVER);
    this.collection = collection;

  }

  @Override
  public String describe() {

    return "collection '%s'".formatted(collection);

  }

  @Override
  public void prepare(
      final boolean createSchema) {

    if (createSchema) {
      MongoIndexes.createOn(withoutTransactions, collection, MongoSchema.IDEMPOTENT_CALL_INDEXES);
    } else {
      // MongoDB creates the collection with the first document, so only the index can be missing
      MongoIndexes.reportMissingOn(withoutTransactions, collection, MongoSchema.IDEMPOTENT_CALL_INDEXES);
    }

  }

  @Override
  public boolean reserveInATransactionOfItsOwn(
      final String key,
      final String context,
      final Instant reservedAt) {

    if (isReserved(withoutTransactions, key)) {
      return false;
    }
    try {
      withoutTransactions.insert(document(key, context, reservedAt), collection);
      return true;
    } catch (final DuplicateKeyException e) {
      // somebody else reserved it between the two commands
      return false;
    }

  }

  @Override
  public boolean reserveInTheRunningTransaction(
      final String key,
      final String context,
      final Instant reservedAt) {

    if (!TransactionSynchronizationManager.isActualTransactionActive()) {
      throw IdempotentCallStore.noTransactionToJoin("No transaction is active!");
    }
    if (isReserved(mongoTemplate, key)) {
      return false;
    }
    final var reservation = document(key, context, reservedAt);
    try {
      mongoTemplate.insert(reservation, collection);
    } catch (final RuntimeException e) {
      // two calls with one key can both get here. MongoDB answers the second one with a write
      // conflict and ends its transaction. That is right, because the other call won
      if ((e instanceof DuplicateKeyException) || TransactionLoss.endedTheTransaction(e)) {
        throw IdempotentCallStore.sameCallIsRunning(key, e);
      }
      throw e;
    }
    deleteUnlessCommitted(reservation);
    return true;

  }

  private boolean isReserved(
      final MongoTemplate template,
      final String key) {

    return template.exists(byKey(key), collection);

  }

  private static Query byKey(
      final String key) {

    return Query.query(Criteria.where("_id").is(key));

  }

  @Override
  public void takeBackInTheRunningTransaction(
      final String key) {

    mongoTemplate.remove(byKey(key), collection);

  }

  private static Document document(
      final String key,
      final String context,
      final Instant reservedAt) {

    return new Document("_id", key)
        .append("recordedAt", Date.from(reservedAt))
        .append("context", context)
        .append(RESERVATION, new ObjectId());

  }

  private void deleteUnlessCommitted(
      final Document reservation) {

    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {

      @Override
      public void afterCompletion(
          final int status) {

        if (status == TransactionSynchronization.STATUS_COMMITTED) {
          return;
        }
        try {
          // only this reservation. The key may have been taken back and reserved by another call
          withoutTransactions
              .remove(
                  Query.query(Criteria.where(RESERVATION).is(reservation.get(RESERVATION)).and("_id")
                      .is(reservation.get("_id"))),
                  collection);
        } catch (final RuntimeException e) {
          log
              .error(
                  "The key '{}' could not be deleted from collection '{}' after its transaction did "
                      + "not commit! The next call with this key counts as a repetition, although "
                      + "its work was rolled back - delete the document yourself.",
                  reservation.get("_id"),
                  collection,
                  e);
        }

      }

    });

  }

  @Override
  public long deleteKeysOfTheApplication(
      final Instant reservedBefore) {

    return delete(Criteria.where("_id").not().regex(BUILT_BY_VANILLABP), reservedBefore);

  }

  @Override
  public long deleteKeysOfVanillaBp(
      final Instant reservedBefore) {

    return delete(Criteria.where("_id").regex(BUILT_BY_VANILLABP), reservedBefore);

  }

  private long delete(
      final Criteria keys,
      final Instant reservedBefore) {

    return withoutTransactions
        .remove(
            Query
                .query(
                    keys
                        .and("recordedAt")
                        .lt(Date.from(reservedBefore))),
            collection)
        .getDeletedCount();

  }

}
