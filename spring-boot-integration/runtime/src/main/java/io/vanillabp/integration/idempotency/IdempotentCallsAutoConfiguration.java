package io.vanillabp.integration.idempotency;

import java.util.EnumSet;
import java.util.Set;

import javax.sql.DataSource;

import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.Primary;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import io.vanillabp.integration.adapter.migration.config.IdempotencyProperties;
import io.vanillabp.integration.adapter.migration.config.IdempotencyProperties.Store;
import io.vanillabp.integration.adapter.migration.idempotency.IdempotentCallStoreChoice;
import io.vanillabp.integration.adapter.migration.idempotency.JdbcIdempotentCallStore;
import io.vanillabp.integration.config.VanillaBpConfigurationProperties;
import io.vanillabp.integration.delivery.JdbcTaskDeliveryLog;
import io.vanillabp.integration.delivery.JdbcTaskDeliveryLogAutoConfiguration;
import io.vanillabp.integration.delivery.MongoTaskDeliveryLog;
import io.vanillabp.integration.delivery.MongoTaskDeliveryLogAutoConfiguration;
import io.vanillabp.integration.spi.IdempotentCalls;

/**
 * Auto-configuration of {@link IdempotentCalls}. There is one bean per database next to the default
 * delivery log of that database, and one without a name for the injection
 * ({@link IdempotentCallStoreChoice}).
 * <p>
 * All of them are lazy. So an application which never injects one gets no table, no line in its
 * log and no statement. An application which brings a bean of its own replaces all of them.
 */
@AutoConfiguration(after = {
    JdbcTaskDeliveryLogAutoConfiguration.class, MongoTaskDeliveryLogAutoConfiguration.class
})
@EnableConfigurationProperties(VanillaBpConfigurationProperties.class)
public class IdempotentCallsAutoConfiguration {

  /**
   * Built by Spring Boot while it applies its auto-configurations.
   */
  public IdempotentCallsAutoConfiguration() {
  }

  /**
   * The bean of the relational database.
   */
  @Configuration(proxyBeanMethods = false)
  @ConditionalOnBean(JdbcTaskDeliveryLog.class)
  static class Jdbc {

    @Bean(name = IdempotentCallStoreChoice.JDBC_BEAN)
    @Lazy
    @ConditionalOnMissingBean(value = IdempotentCalls.class, ignored = SpringIdempotentCalls.class)
    SpringIdempotentCalls vanillaBpJdbcIdempotentCalls(
        final DataSource dataSource,
        final ObjectProvider<PlatformTransactionManager> transactionManager,
        final JdbcTaskDeliveryLog deliveryLog,
        final VanillaBpConfigurationProperties properties) {

      return new SpringIdempotentCalls(
          new JdbcIdempotentCallStore(
              new SpringJdbcConnections(dataSource, transactionManager.getIfUnique()), properties
                  .getIdempotency()
                  .getTable()), properties.getIdempotency(), properties
                      .getOutbox()
                      .isCreateSchema(), deliveryLog::getRetentionCleanup);

    }

  }

  /**
   * The bean of MongoDB.
   */
  @Configuration(proxyBeanMethods = false)
  @ConditionalOnClass(MongoTemplate.class)
  @ConditionalOnBean(MongoTaskDeliveryLog.class)
  static class Mongo {

    @Bean(name = IdempotentCallStoreChoice.MONGO_BEAN)
    @Lazy
    @ConditionalOnMissingBean(value = IdempotentCalls.class, ignored = SpringIdempotentCalls.class)
    SpringIdempotentCalls vanillaBpMongoIdempotentCalls(
        final MongoTemplate mongoTemplate,
        final MongoTaskDeliveryLog deliveryLog,
        final VanillaBpConfigurationProperties properties) {

      return new SpringIdempotentCalls(
          new MongoIdempotentCallStore(
              mongoTemplate, properties
                  .getIdempotency()
                  .getCollection()), properties.getIdempotency(), properties
                      .getOutbox()
                      .isCreateSchema(), deliveryLog::getRetentionCleanup);

    }

  }

  /**
   * What an application gets which injects {@link IdempotentCalls} and names no bean.
   *
   * @param beanFactory Where the beans of the two databases are looked up
   * @param properties The bound <code>vanillabp.*</code> tree
   * @return The bean of the one database, or of the one which the application chose
   */
  @Bean
  @Lazy
  @Primary
  @ConditionalOnMissingBean(value = IdempotentCalls.class, ignored = SpringIdempotentCalls.class)
  public SpringIdempotentCalls vanillaBpIdempotentCalls(
      final BeanFactory beanFactory,
      final VanillaBpConfigurationProperties properties) {

    final var store = IdempotentCallStoreChoice
        .of(
            properties
                .getIdempotency()
                .getDefaultStore(),
            storesOf(beanFactory));
    return beanFactory
        .getBean(
            store == Store.JDBC
                ? IdempotentCallStoreChoice.JDBC_BEAN
                : IdempotentCallStoreChoice.MONGO_BEAN,
            SpringIdempotentCalls.class);

  }

  /**
   * Checks the choice of the application at the start, also where nobody injects the bean.
   *
   * @param beanFactory Where the beans of the two databases are looked up
   * @param properties The bound <code>vanillabp.*</code> tree
   * @return The startup hook
   */
  @Bean
  @ConditionalOnProperty(IdempotencyProperties.DEFAULT_STORE_PROPERTY)
  public SmartInitializingSingleton vanillaBpIdempotentCallsDefaultStoreCheck(
      final BeanFactory beanFactory,
      final VanillaBpConfigurationProperties properties) {

    return () -> IdempotentCallStoreChoice
        .validate(
            properties
                .getIdempotency()
                .getDefaultStore(),
            storesOf(beanFactory));

  }

  private static Set<Store> storesOf(
      final BeanFactory beanFactory) {

    final var stores = EnumSet.noneOf(Store.class);
    if (beanFactory.containsBean(IdempotentCallStoreChoice.JDBC_BEAN)) {
      stores.add(Store.JDBC);
    }
    if (beanFactory.containsBean(IdempotentCallStoreChoice.MONGO_BEAN)) {
      stores.add(Store.MONGO);
    }
    return stores;

  }

}
