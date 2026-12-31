package io.vanillabp.integration.adapter.migration.idempotency;

import java.util.Locale;
import java.util.Set;

import io.vanillabp.integration.adapter.migration.config.IdempotencyProperties;
import io.vanillabp.integration.adapter.migration.config.IdempotencyProperties.Store;

/**
 * Which store an application gets when it injects
 * {@link io.vanillabp.integration.spi.IdempotentCalls} and says nothing else. Both platforms ask
 * here, so both say the same where the answer is missing.
 */
public final class IdempotentCallStoreChoice {

  /**
   * The name of the bean which works on the relational database. An application with two databases
   * injects it by this name: <code>&#64;Qualifier</code> on Spring Boot,
   * <code>&#64;Identifier</code> on Quarkus.
   */
  public static final String JDBC_BEAN = "vanillaBpJdbcIdempotentCalls";

  /**
   * The name of the bean which works on MongoDB.
   */
  public static final String MONGO_BEAN = "vanillaBpMongoIdempotentCalls";

  private IdempotentCallStoreChoice() {
  }

  /**
   * Checks the key <code>vanillabp.idempotency.default-store</code>. The platform calls it at the
   * start, also where nobody injects the bean.
   *
   * @param configured What the application wrote, <code>null</code> where it wrote nothing
   * @param available The stores this application has
   * @throws IllegalStateException If the key names a store which is not there
   */
  public static void validate(
      final Store configured,
      final Set<Store> available) {

    if ((configured == null) || available.contains(configured)) {
      return;
    }
    throw new IllegalStateException(
        """
            The property '%s' is '%s', but this application has no such store! %s"""
            .formatted(
                IdempotencyProperties.DEFAULT_STORE_PROPERTY,
                spelled(configured),
                available.isEmpty()
                    ? howToGetAStore()
                    : "Remove the key. The application has one store, and it is used without it."));

  }

  /**
   * The store for an application which injects the bean without a name.
   *
   * @param configured What the application wrote, <code>null</code> where it wrote nothing
   * @param available The stores this application has
   * @return The store
   * @throws IllegalStateException If there is none, or if there are two and nobody chose
   */
  public static Store of(
      final Store configured,
      final Set<Store> available) {

    validate(configured, available);
    if (configured != null) {
      return configured;
    }
    if (available.isEmpty()) {
      throw new IllegalStateException(
          "This application injects IdempotentCalls, but there is no store for the keys! %s"
              .formatted(howToGetAStore()));
    }
    if (available.size() > 1) {
      throw new IllegalStateException(
          """
              This application injects IdempotentCalls and has a relational database and MongoDB! \
              A key has to commit together with the work it belongs to, and VanillaBP cannot know \
              where that work is. Either
              - set '%s' to '%s' or '%s', or
              - inject the bean '%s' or '%s' by its name."""
              .formatted(
                  IdempotencyProperties.DEFAULT_STORE_PROPERTY,
                  spelled(Store.JDBC),
                  spelled(Store.MONGO),
                  JDBC_BEAN,
                  MONGO_BEAN));
    }
    return available
        .iterator()
        .next();

  }

  private static String howToGetAStore() {

    return """
        Give the application a data source with a transaction manager, or a MongoDB connection, and \
        check that 'vanillabp.outbox.jdbc.enabled' or 'vanillabp.outbox.mongo.enabled' is not \
        'false'.""";

  }

  private static String spelled(
      final Store store) {

    return store
        .name()
        .toLowerCase(Locale.ROOT);

  }

}
