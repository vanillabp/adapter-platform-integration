package io.vanillabp.integration.delivery;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.data.mongodb.MongoDatabaseFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.repository.MongoRepository;

import io.vanillabp.integration.adapter.migration.delivery.AggregateBoundWorkflowStarts;
import io.vanillabp.integration.adapter.migration.delivery.ExpiredWorkflowStarts;
import io.vanillabp.integration.adapter.migration.mongo.MongoSchema;
import io.vanillabp.integration.adapter.migration.processservice.PhaseTwoRouter;
import io.vanillabp.integration.config.VanillaBpConfigurationProperties;
import io.vanillabp.integration.mongo.MongoIndexes;
import io.vanillabp.integration.spi.TaskDeliveryLog;

/**
 * Auto-configuration of the default {@link TaskDeliveryLog} for aggregates persisted in
 * MongoDB. It lives side by side with the JDBC default
 * ({@link JdbcTaskDeliveryLogAutoConfiguration}). Each workflow aggregate is served by the
 * log which matches its persistence.
 * <p>
 * The records live in the collection which
 * <code>vanillabp.outbox.mongo.delivery-collection</code> names. Their key is the delivery
 * key. So the document ID makes them unique, and no unique index is needed. Unless
 * <code>vanillabp.outbox.create-schema</code> is disabled, the indexes of
 * {@link MongoSchema#DELIVERY_INDEXES} are created at startup. Where the application
 * manages its schema itself, the startup reads what the collection carries instead. It
 * names every index which is missing, with the statement which creates it.
 */
@AutoConfiguration(
    after = JdbcTaskDeliveryLogAutoConfiguration.class,
    afterName = "org.springframework.boot.data.mongodb.autoconfigure.DataMongoAutoConfiguration")
@ConditionalOnClass(MongoRepository.class)
@ConditionalOnBean({
    MongoDatabaseFactory.class, MongoTemplate.class
})
@ConditionalOnBooleanProperty(name = "vanillabp.outbox.mongo.enabled", matchIfMissing = true)
@EnableConfigurationProperties(VanillaBpConfigurationProperties.class)
public class MongoTaskDeliveryLogAutoConfiguration {

  /**
   * The name of the default MongoDB delivery-log bean. When several log beans exist, the
   * resolver uses it to assign aggregates persisted in MongoDB to THE default.
   */
  public static final String DEFAULT_DELIVERY_LOG_BEAN_NAME = "vanillaBpMongoTaskDeliveryLog";

  /**
   * Built by Spring Boot while it applies its auto-configurations, and only where the
   * conditions above hold. Nothing in VanillaBP builds it.
   */
  public MongoTaskDeliveryLogAutoConfiguration() {
  }

  /**
   * The collection the records go into, as
   * <code>vanillabp.outbox.mongo.delivery-collection</code> says. The indexes are created
   * on the same name the log writes to. That is why both beans below ask this method and
   * do not keep a name of their own.
   *
   * @param vanillaBpProperties The bound <code>vanillabp.*</code> tree
   * @return The name of the delivery-log collection
   */
  private static String collectionOf(
      final VanillaBpConfigurationProperties vanillaBpProperties) {

    return vanillaBpProperties
        .getOutbox()
        .getMongo()
        .getDeliveryCollection();

  }

  /**
   * The delivery log of every workflow aggregate this application persists in MongoDB.
   * Spring builds it where Spring Data MongoDB is on the classpath, a
   * {@link MongoDatabaseFactory} and a {@link MongoTemplate} exist and
   * <code>vanillabp.outbox.mongo.enabled</code> is not <code>false</code>. The other
   * default beside it serves an aggregate which lives in a relational database.
   *
   * @param mongoTemplate The template writing the records within the current transaction
   * @param vanillaBpProperties The bound <code>vanillabp.*</code> tree. It is asked for the
   *          retention of delivery records (<code>vanillabp.delivery.retention</code>,
   *          falling back to <code>vanillabp.outbox.retention</code>), and for the retention
   *          of the documents about started workflows
   * @param phaseTwoRouter Where the process services are collected. The cleanup of the
   *          workflow-start documents asks it whether a workflow still runs. It is a provider and not the bean itself, because the router is built
   *          from the process-service beans
   * @return The {@link TaskDeliveryLog} used for MongoDB-persisted aggregates
   */
  @Bean(name = DEFAULT_DELIVERY_LOG_BEAN_NAME, destroyMethod = "stop")
  public MongoTaskDeliveryLog vanillaBpMongoTaskDeliveryLog(
      final MongoTemplate mongoTemplate,
      final VanillaBpConfigurationProperties vanillaBpProperties,
      final ObjectProvider<PhaseTwoRouter> phaseTwoRouter) {

    final var collection = collectionOf(vanillaBpProperties);
    return new MongoTaskDeliveryLog(
        mongoTemplate, collection, vanillaBpProperties.resolvedDeliveryRetention(), vanillaBpProperties
            .resolvedWorkflowStartRetention(), new ExpiredWorkflowStarts(
                phaseTwoRouter::getIfAvailable, vanillaBpProperties.keepsWorkflowStartWhileAggregateExists()
                    ? new AggregateBoundWorkflowStarts(phaseTwoRouter::getIfAvailable, collection)
                    : null));

  }

  /**
   * Creates the indexes of the delivery log, or reports the missing ones where the
   * application manages its own schema. Then it starts the cleanup. All of this happens
   * once all singletons exist. The startup checks of the process services read the
   * collection, so they run this hook before they ask, see {@link TaskDeliveryLogStartup}.
   *
   * @param mongoTemplate The template creating the indexes
   * @param deliveryLog The delivery log to start
   * @param vanillaBpProperties The bound <code>vanillabp.*</code> tree
   * @return The startup hook
   */
  @Bean
  public TaskDeliveryLogStartup vanillaBpMongoTaskDeliveryLogStartup(
      final MongoTemplate mongoTemplate,
      final MongoTaskDeliveryLog deliveryLog,
      final VanillaBpConfigurationProperties vanillaBpProperties) {

    return new TaskDeliveryLogStartup(() -> {
      // what each index is read by is described once, in the core, because the Quarkus
      // extension creates the same ones
      if (vanillaBpProperties.getOutbox().isCreateSchema()) {
        MongoIndexes
            .createOn(mongoTemplate, collectionOf(vanillaBpProperties), MongoSchema.DELIVERY_INDEXES);
      } else {
        // the collection itself needs no check, because MongoDB creates it with the first
        // document. So an application which manages its own schema only owes the indexes
        MongoIndexes
            .reportMissingOn(mongoTemplate, collectionOf(vanillaBpProperties), MongoSchema.DELIVERY_INDEXES);
      }
      deliveryLog.start();
    });

  }

}
