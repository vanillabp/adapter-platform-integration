package io.vanillabp.integration.runtime.idempotency;

import java.sql.Connection;
import java.sql.SQLException;

import javax.sql.DataSource;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.vanillabp.integration.adapter.migration.delivery.TaskDeliveryRetentionCleanup;
import io.vanillabp.integration.adapter.migration.idempotency.IdempotentCallStore;
import io.vanillabp.integration.adapter.migration.idempotency.JdbcIdempotentCallConnections;
import io.vanillabp.integration.adapter.migration.idempotency.JdbcIdempotentCallStore;
import io.vanillabp.integration.runtime.config.QuarkusMigrationAdapterProperties;
import io.vanillabp.integration.runtime.delivery.JdbcTaskDeliveryLog;
import io.vanillabp.integration.runtime.processservice.QuarkusPersistenceTechnology;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.transaction.Status;
import jakarta.transaction.TransactionSynchronizationRegistry;

/**
 * The store on the data source of a Quarkus application. Agroal puts a connection into the JTA
 * transaction which runs when the connection is taken. So a connection outside of it is taken while
 * the transaction is suspended.
 */
@ApplicationScoped
public class QuarkusJdbcIdempotentCallStore implements QuarkusIdempotentCallStore, JdbcIdempotentCallConnections {

  @Inject
  Instance<DataSource> dataSource;

  @Inject
  TransactionSynchronizationRegistry transactionRegistry;

  @Inject
  JdbcTaskDeliveryLog deliveryLog;

  /**
   * The CDI container creates it.
   */
  public QuarkusJdbcIdempotentCallStore() {
  }

  @Override
  public QuarkusPersistenceTechnology.Technology technology() {

    return QuarkusPersistenceTechnology.Technology.JPA;

  }

  @Override
  public boolean isAvailable() {

    return dataSource.isResolvable();

  }

  @Override
  public IdempotentCallStore create(
      final QuarkusMigrationAdapterProperties.IdempotencyProperties properties) {

    return new JdbcIdempotentCallStore(this, properties.table());

  }

  @Override
  public TaskDeliveryRetentionCleanup cleanup() {

    return deliveryLog.getRetentionCleanup();

  }

  @Override
  public Connection acquire() throws SQLException {

    if (transactionRegistry.getTransactionStatus() == Status.STATUS_NO_TRANSACTION) {
      throw IdempotentCallStore.noTransactionToJoin("No transaction is active!");
    }
    return dataSource
        .get()
        .getConnection();

  }

  @Override
  public <T> T outsideOfTheTransaction(
      final Work<T> work) throws SQLException {

    final var failure = new SQLException[1];
    final var result = QuarkusTransaction
        .suspendingExisting()
        .call(() -> {
          try (var connection = dataSource.get().getConnection()) {
            return work.on(connection);
          } catch (final SQLException e) {
            failure[0] = e;
            return null;
          }
        });
    if (failure[0] != null) {
      throw failure[0];
    }
    return result;

  }

}
