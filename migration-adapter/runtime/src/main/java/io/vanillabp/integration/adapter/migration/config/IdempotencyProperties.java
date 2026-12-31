package io.vanillabp.integration.adapter.migration.config;

import java.time.Duration;

/**
 * How VanillaBP recognises a call of the application which comes twice (properties section
 * <code>vanillabp.idempotency</code>). An application which never uses
 * {@link io.vanillabp.integration.spi.IdempotentCalls} needs none of these keys.
 * <p>
 * Whether VanillaBP creates the table or the indexes is not decided here.
 * <code>vanillabp.outbox.create-schema</code> decides it for all stores of VanillaBP.
 */
public class IdempotencyProperties {

  /**
   * Which of the two stores an application gets which has both.
   */
  public enum Store {

    /**
     * The relational database.
     */
    JDBC,

    /**
     * MongoDB.
     */
    MONGO

  }

  /**
   * The section below which an application writes these keys: <code>vanillabp.idempotency</code>.
   */
  public static final String SECTION = MigrationAdapterProperties.PREFIX
      + ".idempotency";

  /**
   * The key of {@link #retention}.
   */
  public static final String RETENTION_PROPERTY = SECTION
      + ".retention";

  /**
   * The key of {@link #taskRetention}.
   */
  public static final String TASK_RETENTION_PROPERTY = SECTION
      + ".task-retention";

  /**
   * The key of {@link #defaultStore}.
   */
  public static final String DEFAULT_STORE_PROPERTY = SECTION
      + ".default-store";

  /**
   * The key of {@link #table}.
   */
  public static final String TABLE_PROPERTY = SECTION
      + ".table";

  /**
   * The key of {@link #collection}.
   */
  public static final String COLLECTION_PROPERTY = SECTION
      + ".collection";

  /**
   * The default of {@link #retention}: 24 hours.
   */
  public static final Duration DEFAULT_RETENTION = Duration.ofHours(24);

  /**
   * The default of {@link #taskRetention}: 30 days.
   */
  public static final Duration DEFAULT_TASK_RETENTION = Duration.ofDays(30);

  /**
   * The default of {@link #table}.
   */
  public static final String DEFAULT_TABLE = "VANILLABP_IDEMPOTENT_CALL";

  /**
   * The default of {@link #collection}.
   */
  public static final String DEFAULT_COLLECTION = "vanillabp-idempotent-calls";

  /**
   * How long a key is kept which the application brought. In this time, a call with the same key
   * counts as a repetition. It is 24 hours by default. <code>PT0S</code> keeps these keys for good.
   * It is a key of its own and does not follow the retention of the outbox or of the delivery log.
   * How long a caller of an API repeats its call has nothing to do with how long a BPMS repeats a
   * delivery.
   */
  private Duration retention = DEFAULT_RETENTION;

  /**
   * How long a key is kept which VanillaBP built for a call in a method it called. It is 30 days by
   * default. <code>PT0S</code> keeps these keys for good. A task comes back when somebody resolved
   * its incident, and that may take a long weekend or more. A card which was charged before the
   * task failed must not be charged again then. So this period has to be longer than an incident
   * stays open.
   */
  private Duration taskRetention = DEFAULT_TASK_RETENTION;

  /**
   * Which store serves <code>IdempotentCalls</code> where the application has a relational database
   * and MongoDB. An application with one of them does not need it.
   */
  private Store defaultStore;

  /**
   * The table of the relational store.
   */
  private String table = DEFAULT_TABLE;

  /**
   * The collection of the MongoDB store.
   */
  private String collection = DEFAULT_COLLECTION;

  /**
   * The empty section from which a configuration binder starts.
   */
  public IdempotencyProperties() {
  }

  /**
   * Checks the section at startup, like every other one.
   *
   * @throws IllegalStateException Naming the key and what to write
   */
  public void validate() {

    if (retention == null) {
      // a binder which maps a missing key to null must not cost the default
      retention = DEFAULT_RETENTION;
    }
    if (taskRetention == null) {
      taskRetention = DEFAULT_TASK_RETENTION;
    }
    refuseANegativePeriod(RETENTION_PROPERTY, retention, DEFAULT_RETENTION);
    refuseANegativePeriod(TASK_RETENTION_PROPERTY, taskRetention, DEFAULT_TASK_RETENTION);
    refuseAnEmptyName(TABLE_PROPERTY, table, DEFAULT_TABLE);
    refuseAnEmptyName(COLLECTION_PROPERTY, collection, DEFAULT_COLLECTION);

  }

  private static void refuseANegativePeriod(
      final String property,
      final Duration period,
      final Duration defaultPeriod) {

    if (period.isNegative()) {
      throw new IllegalStateException(
          """
              The property '%s' is '%s' but has to be a duration of zero or more! It is how long \
              VanillaBP recognises a call which comes twice. Remove the property to use the default \
              of %s, or set 'PT0S' to keep these keys for good."""
              .formatted(property, period, defaultPeriod));
    }

  }

  private static void refuseAnEmptyName(
      final String property,
      final String name,
      final String defaultName) {

    if ((name == null) || name.isBlank()) {
      throw new IllegalStateException(
          """
              The property '%s' is empty! Write the name of the store, or remove the key to keep the \
              default '%s'."""
              .formatted(property, defaultName));
    }

  }

  /**
   * How long a key is kept which VanillaBP built.
   *
   * @return The value of {@link #taskRetention}
   */
  public Duration getTaskRetention() {

    return taskRetention;

  }

  /**
   * How long a key is kept which VanillaBP built.
   *
   * @param taskRetention The value of {@link #taskRetention}
   */
  public void setTaskRetention(
      final Duration taskRetention) {

    this.taskRetention = taskRetention;

  }

  /**
   * How long a key is kept which the application brought.
   *
   * @return The value of {@link #retention}
   */
  public Duration getRetention() {

    return retention;

  }

  /**
   * How long a key is kept which the application brought.
   *
   * @param retention The value of {@link #retention}
   */
  public void setRetention(
      final Duration retention) {

    this.retention = retention;

  }

  /**
   * Which store an application gets which has both.
   *
   * @return The value of {@link #defaultStore}, <code>null</code> where the application says
   *         nothing
   */
  public Store getDefaultStore() {

    return defaultStore;

  }

  /**
   * Which store an application gets which has both.
   *
   * @param defaultStore The value of {@link #defaultStore}
   */
  public void setDefaultStore(
      final Store defaultStore) {

    this.defaultStore = defaultStore;

  }

  /**
   * The table of the relational store.
   *
   * @return The value of {@link #table}
   */
  public String getTable() {

    return table;

  }

  /**
   * The table of the relational store.
   *
   * @param table The value of {@link #table}
   */
  public void setTable(
      final String table) {

    this.table = table;

  }

  /**
   * The collection of the MongoDB store.
   *
   * @return The value of {@link #collection}
   */
  public String getCollection() {

    return collection;

  }

  /**
   * The collection of the MongoDB store.
   *
   * @param collection The value of {@link #collection}
   */
  public void setCollection(
      final String collection) {

    this.collection = collection;

  }

}
