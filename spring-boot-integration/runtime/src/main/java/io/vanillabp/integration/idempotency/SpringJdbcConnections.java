package io.vanillabp.integration.idempotency;

import java.sql.Connection;
import java.sql.SQLException;

import javax.sql.DataSource;

import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import io.vanillabp.integration.adapter.migration.idempotency.IdempotentCallStore;
import io.vanillabp.integration.adapter.migration.idempotency.JdbcIdempotentCallConnections;

/**
 * The connections of a Spring Boot application, in its transaction and outside of it.
 */
class SpringJdbcConnections implements JdbcIdempotentCallConnections {

  private final DataSource dataSource;

  private final DataSource withoutTransactions;

  private final PlatformTransactionManager transactionManager;

  /**
   * @param dataSource The data source of the application
   * @param transactionManager The transaction manager of the application, or <code>null</code>
   *          where it has more than one
   */
  SpringJdbcConnections(
      final DataSource dataSource,
      final PlatformTransactionManager transactionManager) {

    this.dataSource = dataSource;
    this.transactionManager = transactionManager;
    var target = dataSource;
    while ((target instanceof final TransactionAwareDataSourceProxy proxy) && (proxy.getTargetDataSource() != null)) {
      // the proxy would hand out the connection of the running transaction
      target = proxy.getTargetDataSource();
    }
    this.withoutTransactions = target;

  }

  @Override
  public Connection acquire() throws SQLException {

    if (!TransactionSynchronizationManager.isActualTransactionActive()) {
      throw IdempotentCallStore.noTransactionToJoin("No transaction is active!");
    }
    return DataSourceUtils.getConnection(dataSource);

  }

  @Override
  public void release(
      final Connection connection) {

    DataSourceUtils.releaseConnection(connection, dataSource);

  }

  @Override
  public <T> T outsideOfTheTransaction(
      final Work<T> work) throws SQLException {

    if ((transactionManager == null) || !TransactionSynchronizationManager.isActualTransactionActive()) {
      return onAConnectionOfItsOwn(work);
    }
    // a JTA transaction would take in every connection opened while it runs, so it is suspended
    final var suspended = new TransactionTemplate(transactionManager);
    suspended.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
    final var failure = new SQLException[1];
    final var result = suspended.execute(status -> {
      try {
        return onAConnectionOfItsOwn(work);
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

  private <T> T onAConnectionOfItsOwn(
      final Work<T> work) throws SQLException {

    try (var connection = withoutTransactions.getConnection()) {
      return work.on(connection);
    }

  }

}
