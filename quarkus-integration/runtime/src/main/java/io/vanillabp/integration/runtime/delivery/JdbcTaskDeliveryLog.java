package io.vanillabp.integration.runtime.delivery;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;

import javax.sql.DataSource;

import org.eclipse.microprofile.config.ConfigProvider;

import io.quarkus.runtime.StartupEvent;
import io.smallrye.config.SmallRyeConfig;
import io.vanillabp.integration.adapter.migration.config.PhaseTwoOutboxProperties;
import io.vanillabp.integration.adapter.migration.delivery.JdbcConnectionAccess;
import io.vanillabp.integration.adapter.migration.delivery.JdbcTaskDeliveryStore;
import io.vanillabp.integration.adapter.migration.delivery.TaskDeliveryRetentionCleanup;
import io.vanillabp.integration.runtime.config.QuarkusMigrationAdapterProperties;
import io.vanillabp.integration.runtime.config.QuarkusMigrationAdapterPropertiesMapper;
import io.vanillabp.integration.runtime.deployment.VanillaBpDeploymentRunner;
import io.vanillabp.integration.runtime.processservice.PlatformDefaultStore;
import io.vanillabp.integration.runtime.processservice.QuarkusPersistenceTechnology;
import io.vanillabp.integration.spi.TaskDelivery;
import io.vanillabp.integration.spi.TaskDeliveryLog;
import jakarta.annotation.PreDestroy;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.transaction.TransactionSynchronizationRegistry;
import lombok.extern.slf4j.Slf4j;

/**
 * The default {@link TaskDeliveryLog} for Quarkus applications which persist their workflow
 * aggregates in a relational database. The records are written through a JDBC connection of
 * the Agroal data source. The connection is taken inside the JTA transaction which is still
 * running. So it joins that transaction by itself, and a record and the aggregate changes of
 * the same delivery commit together. This is the recording contract of
 * {@link TaskDeliveryLog}.
 * <p>
 * The table (<code>vanillabp.outbox.jdbc.delivery-table</code>, by default
 * {@link JdbcTaskDeliveryStore#DEFAULT_TABLE_NAME}) is created at startup, unless
 * <code>vanillabp.outbox.create-schema</code> is switched off. Records are deleted once
 * <code>vanillabp.delivery.retention</code> has passed. The delivery log shares the STORE
 * settings of the outbox, but not its retention. The two numbers mean different things. For
 * a record, the retention decides whether a late repeated delivery runs the business code
 * again. For a dispatched outbox entry, it only decides how long support can read it.
 */
@ApplicationScoped
@Slf4j
public class JdbcTaskDeliveryLog implements TaskDeliveryLog, JdbcConnectionAccess, PlatformDefaultStore {

  @Inject
  Instance<DataSource> dataSource;

  @Inject
  TransactionSynchronizationRegistry txRegistry;

  /**
   * Where the process services are collected. The sieve of the workflow-start rows asks it, and
   * only where the application switched that sieve on. It is an {@link Instance} and not the
   * bean itself. The router is built from the process-service beans, and this log must not
   * pull them in while it is created.
   */
  @Inject
  Instance<io.vanillabp.integration.adapter.migration.processservice.PhaseTwoRouter> phaseTwoRouter;

  private volatile PhaseTwoOutboxProperties properties;

  private volatile java.time.Duration deliveryRetention;

  private volatile java.time.Duration workflowStartRetention;

  private volatile io.vanillabp.integration.adapter.migration.delivery.ExpiredWorkflowStarts expiredWorkflowStarts;

  private volatile JdbcTaskDeliveryStore store;

  private volatile TaskDeliveryRetentionCleanup retentionCleanup;

  /**
   * The CDI container creates it. The extension registers this bean whether or not the
   * application has a datasource. So nothing may be read or opened here.
   * {@link #isAvailable()} decides later whether the bean is used at all.
   */
  public JdbcTaskDeliveryLog() {
  }

  @Override
  public QuarkusPersistenceTechnology.Technology technology() {

    return QuarkusPersistenceTechnology.Technology.JPA;

  }

  /**
   * Whether this default log can be used. The extension registers the bean at build time.
   * But without a configured datasource, it cannot store anything. A default which cannot be
   * used must not be chosen for an aggregate. The startup check then reports that deliveries
   * are not deduplicated, and it names the fixes.
   *
   * @return Whether a datasource is available
   */
  @Override
  public boolean isAvailable() {

    return dataSource.isResolvable();

  }

  /**
   * The outbox configuration (<code>vanillabp.outbox.*</code>), loaded lazily. The log may be
   * asked for a record before the startup event was observed.
   *
   * @return The configuration
   */
  PhaseTwoOutboxProperties getProperties() {

    if (properties == null) {
      properties = QuarkusMigrationAdapterPropertiesMapper.INSTANCE.toCore(
          ConfigProvider
              .getConfig()
              .unwrap(SmallRyeConfig.class)
              .getConfigMapping(QuarkusMigrationAdapterProperties.class)
              .outbox());
    }
    return properties;

  }

  /**
   * How long a record is kept. It is <code>vanillabp.delivery.retention</code> where the
   * application sets it, and <code>vanillabp.outbox.retention</code> otherwise. The number
   * lived there before the two windows were told apart. It is loaded lazily, like the outbox
   * configuration next to it.
   *
   * Public, because it answers the first question of a support case about a handler which
   * ran twice. And the tests of this wiring assert it.
   *
   * @return The retention of delivery records
   */
  public java.time.Duration getDeliveryRetention() {

    if (deliveryRetention == null) {
      deliveryRetention = io.vanillabp.integration.adapter.migration.config.DeliveryProperties
          .resolveRetention(
              QuarkusMigrationAdapterPropertiesMapper.INSTANCE
                  .toCore(
                      ConfigProvider
                          .getConfig()
                          .unwrap(SmallRyeConfig.class)
                          .getConfigMapping(QuarkusMigrationAdapterProperties.class)
                          .delivery()),
              getProperties().getRetention());
    }
    return deliveryRetention;

  }

  /**
   * How long the row about a started workflow is kept, counted from the end of the workflow. It is
   * <code>vanillabp.delivery.workflow-start-retention</code>, or thirty days where nobody says
   * anything. It is a period of its own. That row is read as long as somebody may ask which
   * workflow an aggregate belongs to, and that is longer than the workflow lives.
   *
   * Public, because the tests of this wiring assert it.
   *
   * @return The period a workflow-start row is kept
   */
  public java.time.Duration getWorkflowStartRetention() {

    if (workflowStartRetention == null) {
      workflowStartRetention = io.vanillabp.integration.adapter.migration.config.DeliveryProperties
          .resolveWorkflowStartRetention(deliverySection());
    }
    return workflowStartRetention;

  }

  /**
   * What decides which rows about started workflows may go once their period passed.
   *
   * @return The one instance of this store
   */
  private io.vanillabp.integration.adapter.migration.delivery.ExpiredWorkflowStarts getExpiredWorkflowStarts() {

    if (expiredWorkflowStarts == null) {
      final java.util.function.Supplier<io.vanillabp.integration.adapter.migration.processservice.PhaseTwoRouter> router = () -> phaseTwoRouter
          .isResolvable()
              ? phaseTwoRouter.get()
              : null;
      expiredWorkflowStarts = new io.vanillabp.integration.adapter.migration.delivery.ExpiredWorkflowStarts(
          router, io.vanillabp.integration.adapter.migration.config.DeliveryProperties
              .resolveKeepWorkflowStartWhileAggregateExists(deliverySection())
                  ? new io.vanillabp.integration.adapter.migration.delivery.AggregateBoundWorkflowStarts(
                      router, getStore().getTableName())
                  : null);
    }
    return expiredWorkflowStarts;

  }

  /**
   * The <code>vanillabp.delivery</code> section of the whole application, as the core reads
   * it. The two settings about the rows of started workflows are read there and nowhere else,
   * like the retention next to them.
   *
   * @return The bound section. This log asks it only for these settings
   */
  private io.vanillabp.integration.adapter.migration.config.DeliveryProperties deliverySection() {

    return QuarkusMigrationAdapterPropertiesMapper.INSTANCE
        .toCore(
            ConfigProvider
                .getConfig()
                .unwrap(SmallRyeConfig.class)
                .getConfigMapping(QuarkusMigrationAdapterProperties.class)
                .delivery());

  }

  private JdbcTaskDeliveryStore getStore() {

    if (store == null) {
      store = new JdbcTaskDeliveryStore(this, JdbcTaskDeliveryStore.tableName(getProperties()));
    }
    return store;

  }

  /**
   * Creates the table (unless disabled) and starts the retention cleanup. It runs before the
   * startup checks of the process services, because they read the table, see
   * {@link VanillaBpDeploymentRunner#DELIVERY_LOG_STARTUP_PRIORITY}.
   *
   * @param event The startup event observed
   */
  void onStart(
      @Observes
      @Priority(VanillaBpDeploymentRunner.DELIVERY_LOG_STARTUP_PRIORITY) final StartupEvent event) {

    if (!isAvailable()) {
      log.debug("No datasource available - the JDBC-based task delivery log stays inactive");
      return;
    }
    if (!getProperties().getJdbc().isEnabled()) {
      log.debug("'vanillabp.outbox.jdbc.enabled' is false - the JDBC-based task delivery log stays inactive");
      return;
    }
    if (getProperties().isCreateSchema()) {
      getStore().createSchemaIfNotExists();
    } else {
      // The application creates its schema itself. Then a missing table means that a
      // deployment forgot to apply the migration, and the startup says so.
      getStore().validateSchemaExists();
    }
    retentionCleanup = new TaskDeliveryRetentionCleanup(
        getStore()
            .getTableName(), getDeliveryRetention(), getWorkflowStartRetention(), this::cleanUpExpiredRecords, this::cleanUpWhatNeedsNoBpms);
    retentionCleanup.start();

  }

  /**
   * The part of {@link #cleanUpExpiredRecords()} which asks no BPMS. It runs while the
   * application starts.
   */
  private void cleanUpWhatNeedsNoBpms() {

    getStore().deleteExpired(getDeliveryRetention());
    getExpiredWorkflowStarts().cleanUpEnded(getStore(), getWorkflowStartRetention());

  }

  /**
   * Refreshes the records of the open tasks which were delivered again since the last run.
   * Then it deletes the records whose retention period has passed. The cleanup in the
   * background runs it, and others (e.g. tests) may call it when they need it. Both steps are
   * the store's business and happen in that order.
   *
   * @return The number of records deleted
   */
  public int cleanUpExpiredRecords() {

    final var expiredDeliveries = getStore().deleteExpired(getDeliveryRetention());
    return expiredDeliveries + getExpiredWorkflowStarts().cleanUp(getStore(), getWorkflowStartRetention());

  }


  /**
   * Tells the retention cleanup that this store was written to. So its next hourly run has
   * something to delete. It is null-safe. The cleanup is created when the store starts, and
   * a store which never started was never written to either.
   */
  private void aDeliveryWasRecorded() {

    final var cleanup = retentionCleanup;
    if (cleanup != null) {
      cleanup.aDeliveryWasRecorded();
    }

  }

  @Override
  public void stillOpen(
      final String deliveryKey) {

    aDeliveryWasRecorded();
    getStore().stillOpen(deliveryKey);

  }

  /**
   * The cleanup of this log. The store of the calls which come twice lets it delete its keys too,
   * so there is one timer per database.
   *
   * @return The cleanup, <code>null</code> where this log did not start
   */
  public TaskDeliveryRetentionCleanup getRetentionCleanup() {

    return retentionCleanup;

  }

  @PreDestroy
  void shutdown() {

    if (retentionCleanup != null) {
      retentionCleanup.stop();
      retentionCleanup = null;
    }

  }

  @Override
  public Optional<TaskDelivery> recordedDelivery(
      final String deliveryKey) {

    return getStore().recordedDelivery(deliveryKey);

  }

  @Override
  public boolean recordWorkflowStart(
      final TaskDelivery workflowStart) {

    aDeliveryWasRecorded();
    return getStore().recordWorkflowStart(workflowStart);

  }

  @Override
  public boolean recordWorkflowEnd(
      final String workflowModuleId,
      final String bpmnProcessId,
      final String workflowAggregateId,
      final String workflowId,
      final java.time.Instant endedAt) {

    aDeliveryWasRecorded();
    return getStore().recordWorkflowEnd(workflowModuleId, bpmnProcessId, workflowAggregateId, workflowId, endedAt);

  }

  @Override
  public boolean record(
      final TaskDelivery delivery) {

    if (txRegistry.getTransactionKey() == null) {
      throw new IllegalStateException(
          """
              No transaction active! A task delivery has to be recorded within the still-running \
              transaction persisting the workflow aggregate - a record committed on its own would \
              skip the @WorkflowTask method of a redelivery although nothing was persisted.""");
    }
    // This gives the hourly cleanup something to do. If nobody wrote to a store, an
    // earlier run already deleted everything there is to delete.
    aDeliveryWasRecorded();
    return getStore().record(delivery);

  }

  /**
   * The adapter ids which the OPEN records of one BPMN process belong to. The shared store
   * answers with one query over the columns it indexes anyway.
   */
  @Override
  public java.util.Set<String> adapterIdsOfOpenTasks(
      final String workflowModuleId,
      final String bpmnProcessId) {

    return isAvailable()
        ? getStore().adapterIdsOfOpenTasks(workflowModuleId, bpmnProcessId)
        : java.util.Set.of();

  }

  @Override
  public Boolean hasOpenRecords(
      final String workflowModuleId,
      final String bpmnProcessId) {

    return isAvailable()
        ? getStore().hasOpenRecords(workflowModuleId, bpmnProcessId)
        : null;

  }

  @Override
  public Boolean holdsRecordsOf(
      final String adapterId,
      final String workflowModuleId,
      final String bpmnProcessId) {

    return isAvailable()
        ? getStore().holdsRecordsOf(adapterId, workflowModuleId, bpmnProcessId)
        : null;

  }

  @Override
  public boolean replaceBpmsIdentity(
      final TaskDelivery identity) {

    return isAvailable() && getStore().replaceBpmsIdentity(identity);

  }

  /**
   * The record which left one task open. It is read inside the caller's JTA transaction,
   * through a connection which Agroal enlists there. So it sees what that transaction has
   * written itself.
   */
  @Override
  public Optional<TaskDelivery> recordOfTask(
      final String workflowModuleId,
      final String bpmnProcessId,
      final String workflowAggregateId,
      final String taskId) {

    return isAvailable()
        ? getStore().recordOfTask(workflowModuleId, bpmnProcessId, workflowAggregateId, taskId)
        : Optional.empty();

  }

  /**
   * The open tasks of one workflow aggregate. They are read inside the caller's JTA
   * transaction, through a connection which Agroal enlists there.
   */
  @Override
  public java.util.List<TaskDelivery> openTasksOfAggregate(
      final String workflowModuleId,
      final String bpmnProcessId,
      final String workflowAggregateId) {

    return isAvailable()
        ? getStore().openTasksOfAggregate(workflowModuleId, bpmnProcessId, workflowAggregateId)
        : java.util.List.of();

  }

  /**
   * The open tasks of one workflow of the BPMS. They are read inside the caller's JTA
   * transaction, through a connection which Agroal enlists there.
   */
  @Override
  public java.util.List<TaskDelivery> openTasksOfWorkflow(
      final String workflowModuleId,
      final String workflowId) {

    return isAvailable()
        ? getStore().openTasksOfWorkflow(workflowModuleId, workflowId)
        : java.util.List.of();

  }

  @Override
  public int markTaskClosed(
      final String workflowModuleId,
      final String bpmnProcessId,
      final String workflowAggregateId,
      final String taskId) {

    return isAvailable()
        ? getStore().markTaskClosed(workflowModuleId, bpmnProcessId, workflowAggregateId, taskId)
        : 0;

  }

  @Override
  public int releaseRecordsOf(
      final String workflowModuleId,
      final String bpmnProcessId,
      final String workflowAggregateId,
      final java.time.Instant recordedBefore) {

    return getStore()
        .deleteRecordsOf(workflowModuleId, bpmnProcessId, workflowAggregateId, recordedBefore);

  }

  @Override
  public Connection acquire() throws SQLException {

    if (!dataSource.isResolvable()) {
      throw new IllegalStateException(
          """
              No datasource available! The JDBC-based task delivery log requires a configured default \
              datasource (quarkus-agroal).""");
    }
    // Taken inside the running JTA transaction, so Agroal enlists it there.
    return dataSource.get().getConnection();

  }

}
