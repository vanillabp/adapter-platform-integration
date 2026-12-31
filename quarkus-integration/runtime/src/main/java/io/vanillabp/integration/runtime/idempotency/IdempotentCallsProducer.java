package io.vanillabp.integration.runtime.idempotency;

import java.util.EnumSet;
import java.util.Set;

import org.eclipse.microprofile.config.ConfigProvider;

import io.quarkus.arc.Arc;
import io.quarkus.arc.ClientProxy;
import io.quarkus.arc.DefaultBean;
import io.quarkus.arc.InjectableBean;
import io.quarkus.runtime.StartupEvent;
import io.smallrye.common.annotation.Identifier;
import io.smallrye.config.SmallRyeConfig;
import io.vanillabp.integration.adapter.migration.config.IdempotencyProperties.Store;
import io.vanillabp.integration.adapter.migration.idempotency.IdempotentCallStoreChoice;
import io.vanillabp.integration.adapter.migration.idempotency.StoredIdempotentCalls;
import io.vanillabp.integration.runtime.config.QuarkusMigrationAdapterProperties;
import io.vanillabp.integration.runtime.config.QuarkusMigrationAdapterPropertiesMapper;
import io.vanillabp.integration.runtime.deployment.VanillaBpDeploymentRunner;
import io.vanillabp.integration.runtime.processservice.QuarkusPersistenceTechnology;
import io.vanillabp.integration.spi.IdempotentCalls;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Produces {@link IdempotentCalls}: one bean per database, and one without a name for the
 * injection ({@link IdempotentCallStoreChoice}). An application which brings a bean of its own
 * replaces the one without a name.
 * <p>
 * Quarkus removes a bean which nobody injects while it builds the application. The startup below
 * only looks at the beans which are left. So an application which never injects one gets no table,
 * no line in its log and no statement.
 */
@Singleton
public class IdempotentCallsProducer {

  /**
   * After the delivery logs, because their cleanup is joined, and before the first task is
   * delivered.
   */
  private static final int STARTUP_PRIORITY = VanillaBpDeploymentRunner.DELIVERY_LOG_STARTUP_PRIORITY + 50;

  @Inject
  @Any
  Instance<QuarkusIdempotentCallStore> stores;

  /**
   * The CDI container creates it.
   */
  public IdempotentCallsProducer() {
  }

  /**
   * What an application gets which names no bean.
   *
   * @return The bean of the one database, or of the one which the application chose
   */
  @Produces
  @ApplicationScoped
  @DefaultBean
  public IdempotentCalls idempotentCalls() {

    return callsOn(IdempotentCallStoreChoice.of(defaultStore(), availableStores()));

  }

  /**
   * The bean of the relational database.
   *
   * @return The bean
   */
  @Produces
  @ApplicationScoped
  @Identifier(IdempotentCallStoreChoice.JDBC_BEAN)
  public IdempotentCalls jdbcIdempotentCalls() {

    return callsOn(IdempotentCallStoreChoice.of(Store.JDBC, availableStores()));

  }

  /**
   * The bean of MongoDB.
   *
   * @return The bean
   */
  @Produces
  @ApplicationScoped
  @Identifier(IdempotentCallStoreChoice.MONGO_BEAN)
  public IdempotentCalls mongoIdempotentCalls() {

    return callsOn(IdempotentCallStoreChoice.of(Store.MONGO, availableStores()));

  }

  /**
   * Checks the choice of the application, and makes the beans ready which somebody injects.
   *
   * @param event The startup event observed
   */
  void onStart(
      @Observes
      @Priority(STARTUP_PRIORITY) final StartupEvent event) {

    IdempotentCallStoreChoice.validate(defaultStore(), availableStores());
    // not 'select' and not 'instance': both write a warning about beans which were removed
    Arc
        .container()
        .beanManager()
        .getBeans(IdempotentCalls.class, Any.Literal.INSTANCE)
        .stream()
        .map(bean -> Arc
            .container()
            .instance((InjectableBean<?>) bean)
            .get())
        .map(ClientProxy::unwrap)
        .filter(StoredIdempotentCalls.class::isInstance)
        .map(StoredIdempotentCalls.class::cast)
        .forEach(StoredIdempotentCalls::start);

  }

  private StoredIdempotentCalls callsOn(
      final Store wanted) {

    final var store = stores
        .stream()
        .filter(candidate -> kindOf(candidate) == wanted)
        .findFirst()
        .orElseThrow();
    return new StoredIdempotentCalls(
        store.create(configuration().idempotency()), QuarkusMigrationAdapterPropertiesMapper.INSTANCE
            .toCore(configuration().idempotency()), configuration()
                .outbox()
                .createSchema(), store::cleanup);

  }

  private Store defaultStore() {

    return configuration()
        .idempotency()
        .defaultStore()
        .orElse(null);

  }

  private Set<Store> availableStores() {

    final var outbox = configuration().outbox();
    final var available = EnumSet.noneOf(Store.class);
    stores
        .stream()
        .filter(QuarkusIdempotentCallStore::isAvailable)
        .map(IdempotentCallsProducer::kindOf)
        .filter(kind -> kind == Store.JDBC
            ? outbox.jdbc().enabled()
            : outbox.mongo().enabled())
        .forEach(available::add);
    return available;

  }

  private static Store kindOf(
      final QuarkusIdempotentCallStore store) {

    return store.technology() == QuarkusPersistenceTechnology.Technology.MONGO
        ? Store.MONGO
        : Store.JDBC;

  }

  /**
   * The configuration is read and not injected. An injected mapping is checked before the
   * extensions of the adapters added their keys.
   */
  private static QuarkusMigrationAdapterProperties configuration() {

    return ConfigProvider
        .getConfig()
        .unwrap(SmallRyeConfig.class)
        .getConfigMapping(QuarkusMigrationAdapterProperties.class);

  }

}
