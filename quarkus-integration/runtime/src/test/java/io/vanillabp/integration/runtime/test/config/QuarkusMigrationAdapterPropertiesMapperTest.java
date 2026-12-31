package io.vanillabp.integration.runtime.test.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import io.smallrye.config.SmallRyeConfigBuilder;
import io.vanillabp.integration.adapter.migration.config.DeploymentFailurePolicy;
import io.vanillabp.integration.adapter.migration.config.OutfadedVersionsInUsePolicy;
import io.vanillabp.integration.adapter.migration.config.PhaseTwoOutboxProperties;
import io.vanillabp.integration.runtime.config.QuarkusMigrationAdapterProperties;
import io.vanillabp.integration.runtime.config.QuarkusMigrationAdapterPropertiesMapper;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * A round-trip test of the hand-written {@code toCore()} mapping. Every property of the
 * Quarkus {@code @ConfigMapping} interface has to arrive in the core model.
 * {@link QuarkusMigrationAdapterPropertiesMapperGuardTest} checks that a property is copied
 * at all. This test holds what the copied value MEANS (Optional unwrapping, empty-list
 * defaults, nested maps).
 */
@ExtendWith(SuppressOutputExtension.class)
public class QuarkusMigrationAdapterPropertiesMapperTest {

  private record AdapterConfiguration(
                                      Optional<String> type,
                                      Optional<DeploymentFailurePolicy> deploymentFailure,
                                      Optional<String> resourcesLocation,
                                      Optional<io.vanillabp.integration.adapter.spi.NameClashAvoidance> nameClashAvoidance,
                                      Optional<Boolean> prefixTaskDefinitionsPerProcess,
                                      Optional<Boolean> deduplicateDeliveries,
                                      Optional<List<String>> outfadedVersions,
                                      Optional<OutfadedVersionsInUsePolicy> outfadedVersionsInUse,
                                      Map<String, Map<String, String>> extensions) implements QuarkusMigrationAdapterProperties.AdapterConfiguration {

    /**
     * None of these fixtures configures a message time-to-live.
     * {@code QuarkusMessageTimeToLiveMappingTest} holds the one which does.
     */
    @Override
    public Optional<String> messageTimeToLive() {

      return Optional.empty();

    }

    /**
     * None of these fixtures says that something else serves a task.
     *
     * @return Nothing
     */
    @Override
    public Optional<Boolean> implementedExternally() {

      return Optional.empty();

    }

    /**
     * None of these fixtures writes the permission to share a whole aggregate. It belongs
     * to a workflow anyway, and the core refuses it at every other level.
     */
    @Override
    public Optional<Boolean> allowFullSyncWithBpms() {

      return Optional.empty();

    }


    /**
     * Without extension settings, which is what most of these fixtures need.
     */
    private AdapterConfiguration(
        final Optional<String> type,
        final Optional<DeploymentFailurePolicy> deploymentFailure,
        final Optional<String> resourcesLocation,
        final Optional<io.vanillabp.integration.adapter.spi.NameClashAvoidance> nameClashAvoidance,
        final Optional<Boolean> prefixTaskDefinitionsPerProcess,
        final Optional<Boolean> deduplicateDeliveries,
        final Optional<List<String>> outfadedVersions,
        final Optional<OutfadedVersionsInUsePolicy> outfadedVersionsInUse) {

      this(
          type, deploymentFailure, resourcesLocation, nameClashAvoidance, prefixTaskDefinitionsPerProcess, deduplicateDeliveries, outfadedVersions, outfadedVersionsInUse, Map
              .of());

    }

  }

  private record AdapterProperties(
                                   Optional<String> resourcesLocation,
                                   Optional<io.vanillabp.integration.adapter.spi.NameClashAvoidance> nameClashAvoidance,
                                   Optional<Boolean> prefixTaskDefinitionsPerProcess,
                                   Optional<Boolean> deduplicateDeliveries,
                                   Optional<List<String>> outfadedVersions,
                                   Optional<OutfadedVersionsInUsePolicy> outfadedVersionsInUse,
                                   Map<String, Map<String, String>> extensions) implements QuarkusMigrationAdapterProperties.AdapterProperties {

    /**
     * None of these fixtures configures a message time-to-live.
     * {@code QuarkusMessageTimeToLiveMappingTest} holds the one which does.
     */
    @Override
    public Optional<String> messageTimeToLive() {

      return Optional.empty();

    }

    /**
     * None of these fixtures says that something else serves a task.
     *
     * @return Nothing
     */
    @Override
    public Optional<Boolean> implementedExternally() {

      return Optional.empty();

    }

    /**
     * None of these fixtures writes the permission to share a whole aggregate. It belongs
     * to a workflow anyway, and the core refuses it at every other level.
     */
    @Override
    public Optional<Boolean> allowFullSyncWithBpms() {

      return Optional.empty();

    }


    /**
     * Without extension settings, which is what most of these fixtures need.
     */
    private AdapterProperties(
        final Optional<String> resourcesLocation,
        final Optional<io.vanillabp.integration.adapter.spi.NameClashAvoidance> nameClashAvoidance,
        final Optional<Boolean> prefixTaskDefinitionsPerProcess,
        final Optional<Boolean> deduplicateDeliveries,
        final Optional<List<String>> outfadedVersions,
        final Optional<OutfadedVersionsInUsePolicy> outfadedVersionsInUse) {

      this(
          resourcesLocation, nameClashAvoidance, prefixTaskDefinitionsPerProcess, deduplicateDeliveries, outfadedVersions, outfadedVersionsInUse, Map
              .of());

    }

  }

  private record TaskProperties(
                                Map<String, QuarkusMigrationAdapterProperties.AdapterProperties> adapters,
                                QuarkusMigrationAdapterProperties.DeliveryProperties delivery,
                                Map<String, Map<String, String>> extensions) implements QuarkusMigrationAdapterProperties.TaskProperties {

    /**
     * None of these fixtures says that something else serves a task.
     *
     * @return Nothing
     */
    @Override
    public Optional<Boolean> implementedExternally() {

      return Optional.empty();

    }

    /**
     * Without extension settings, which is what most of these fixtures need.
     */
    private TaskProperties(
        final Map<String, QuarkusMigrationAdapterProperties.AdapterProperties> adapters,
        final QuarkusMigrationAdapterProperties.DeliveryProperties delivery) {

      this(adapters, delivery, Map.of());

    }

    /**
     * Without a delivery section, which is what most of these fixtures need.
     */
    private TaskProperties(
        final Map<String, QuarkusMigrationAdapterProperties.AdapterProperties> adapters) {

      this(adapters, null);

    }

    /**
     * None of these fixtures declares a task parameter either.
     */
    @Override
    public Optional<List<String>> declaredTaskParams() {

      return Optional.empty();

    }

    /**
     * None of these fixtures configures a message time-to-live.
     * {@code QuarkusMessageTimeToLiveMappingTest} holds the one which does.
     */
    @Override
    public Optional<String> messageTimeToLive() {

      return Optional.empty();

    }

  }

  private record WorkflowProperties(
                                    Optional<List<String>> prioritizedAdapters,
                                    Map<String, QuarkusMigrationAdapterProperties.AdapterProperties> adapters,
                                    Map<String, QuarkusMigrationAdapterProperties.TaskProperties> tasks,
                                    QuarkusMigrationAdapterProperties.DeliveryProperties delivery,
                                    Map<String, Map<String, String>> extensions) implements QuarkusMigrationAdapterProperties.WorkflowProperties {

    /**
     * None of these fixtures configures a message either.
     * {@code QuarkusMessageTimeToLiveMappingTest} holds the one which does.
     */
    @Override
    public Map<String, QuarkusMigrationAdapterProperties.MessageProperties> messages() {

      return Map.of();

    }

    /**
     * None of these fixtures says that something else serves a task.
     *
     * @return Nothing
     */
    @Override
    public Optional<Boolean> implementedExternally() {

      return Optional.empty();

    }

    /**
     * None of these fixtures writes the permission to share a whole aggregate. It belongs
     * to a workflow anyway, and the core refuses it at every other level.
     */
    @Override
    public Optional<Boolean> allowFullSyncWithBpms() {

      return Optional.empty();

    }

    /**
     * None of these fixtures accepts the expressions of a model either. What the mapper does
     * with that answer is asserted where the level it belongs to is built.
     */
    @Override
    public Optional<Boolean> acceptExpressionsInTheModel() {

      return Optional.empty();

    }

    /**
     * None of these fixtures reviewed the branches of a workflow.
     * {@code reviewedBranchesTravelToTheCore} holds the one which did.
     */
    @Override
    public Optional<Boolean> concurrentBranchesReviewed() {

      return Optional.empty();

    }


    /**
     * Without extension settings, which is what most of these fixtures need.
     */
    private WorkflowProperties(
        final Optional<List<String>> prioritizedAdapters,
        final Map<String, QuarkusMigrationAdapterProperties.AdapterProperties> adapters,
        final Map<String, QuarkusMigrationAdapterProperties.TaskProperties> tasks,
        final QuarkusMigrationAdapterProperties.DeliveryProperties delivery) {

      this(prioritizedAdapters, adapters, tasks, delivery, Map.of());

    }

    /**
     * Without a delivery section, which is what most of these fixtures need.
     */
    private WorkflowProperties(
        final Optional<List<String>> prioritizedAdapters,
        final Map<String, QuarkusMigrationAdapterProperties.AdapterProperties> adapters,
        final Map<String, QuarkusMigrationAdapterProperties.TaskProperties> tasks) {

      this(prioritizedAdapters, adapters, tasks, null);

    }

    /**
     * None of these fixtures declares an aggregate value. What a value is declared as
     * belongs to a workflow, and the mapping is held by the fixtures which write one.
     */
    @Override
    public Optional<List<String>> declaredAggregateValues() {

      return Optional.empty();

    }

    /**
     * None of these fixtures declares a task parameter either.
     */
    @Override
    public Optional<List<String>> declaredTaskParams() {

      return Optional.empty();

    }

    /**
     * None of these fixtures configures a message time-to-live.
     * {@code QuarkusMessageTimeToLiveMappingTest} holds the one which does.
     */
    @Override
    public Optional<String> messageTimeToLive() {

      return Optional.empty();

    }

  }

  private record WorkflowModuleProperties(
                                          Optional<List<String>> prioritizedAdapters,
                                          Map<String, QuarkusMigrationAdapterProperties.AdapterProperties> adapters,
                                          Map<String, QuarkusMigrationAdapterProperties.WorkflowProperties> workflows,
                                          QuarkusMigrationAdapterProperties.TransactionsProperties transactions,
                                          QuarkusMigrationAdapterProperties.DeliveryProperties delivery) implements QuarkusMigrationAdapterProperties.WorkflowModuleProperties {

    /**
     * None of these fixtures says that something else serves a task.
     *
     * @return Nothing
     */
    @Override
    public Optional<Boolean> implementedExternally() {

      return Optional.empty();

    }

    /**
     * None of these fixtures writes the permission to share a whole aggregate. It belongs
     * to a workflow anyway, and the core refuses it at every other level.
     */
    @Override
    public Optional<Boolean> allowFullSyncWithBpms() {

      return Optional.empty();

    }

    /**
     * None of these fixtures accepts the expressions of a model either. What the mapper does
     * with that answer is asserted where the level it belongs to is built.
     */
    @Override
    public Optional<Boolean> acceptExpressionsInTheModel() {

      return Optional.empty();

    }


    /**
     * None of these fixtures configures the election. So the module inherits whatever applies
     * globally.
     */
    @Override
    public QuarkusMigrationAdapterProperties.ElectionProperties election() {

      return null;

    }

    /**
     * None of these fixtures overrides an extension's settings for one module.
     */
    @Override
    public Map<String, Map<String, String>> extensions() {

      return Map.of();

    }

    /**
     * Without a transaction and without a delivery section, which is what most of these
     * fixtures need.
     */
    private WorkflowModuleProperties(
        final Optional<List<String>> prioritizedAdapters,
        final Map<String, QuarkusMigrationAdapterProperties.AdapterProperties> adapters,
        final Map<String, QuarkusMigrationAdapterProperties.WorkflowProperties> workflows) {

      this(prioritizedAdapters, adapters, workflows, null, null);

    }

    /**
     * Without a delivery section.
     */
    private WorkflowModuleProperties(
        final Optional<List<String>> prioritizedAdapters,
        final Map<String, QuarkusMigrationAdapterProperties.AdapterProperties> adapters,
        final Map<String, QuarkusMigrationAdapterProperties.WorkflowProperties> workflows,
        final QuarkusMigrationAdapterProperties.TransactionsProperties transactions) {

      this(prioritizedAdapters, adapters, workflows, transactions, null);

    }

    /**
     * None of these fixtures declares a task parameter either.
     */
    @Override
    public Optional<List<String>> declaredTaskParams() {

      return Optional.empty();

    }

    /**
     * None of these fixtures configures a message time-to-live.
     * {@code QuarkusMessageTimeToLiveMappingTest} holds the one which does.
     */
    @Override
    public Optional<String> messageTimeToLive() {

      return Optional.empty();

    }

  }

  private record TransactionsProperties(
                                        Optional<io.vanillabp.integration.adapter.migration.config.TransactionsProperties.UnguardedAggregateWrites> unguardedAggregateWrites) implements QuarkusMigrationAdapterProperties.TransactionsProperties {
  }

  private record DeliveryProperties(
                                    Optional<Boolean> releaseOnWorkflowEnd,
                                    Optional<String> maxTaskAge,
                                    Optional<Boolean> checkOpenTasksOnDelivery,
                                    Optional<Integer> maxOpenTasksChecked,
                                    Optional<String> retention,
                                    Optional<String> workflowStartRetention,
                                    Optional<Boolean> keepWorkflowStartWhileAggregateExists) implements QuarkusMigrationAdapterProperties.DeliveryProperties {

    /**
     * Only the release setting. The fixtures which were written before the maximum age
     * existed need only this.
     */
    private DeliveryProperties(
        final Optional<Boolean> releaseOnWorkflowEnd) {

      this(releaseOnWorkflowEnd, Optional.empty(), Optional.empty());

    }

    /**
     * The release setting and the maximum age. The fixtures which were written before the
     * retention was split from the outbox retention need only these.
     */
    private DeliveryProperties(
        final Optional<Boolean> releaseOnWorkflowEnd,
        final Optional<String> maxTaskAge) {

      this(releaseOnWorkflowEnd, maxTaskAge, Optional.empty());

    }

    /**
     * The three settings which existed before a delivery looked at the other tasks of its
     * workflow.
     */
    private DeliveryProperties(
        final Optional<Boolean> releaseOnWorkflowEnd,
        final Optional<String> maxTaskAge,
        final Optional<String> retention) {

      this(
          releaseOnWorkflowEnd, maxTaskAge, Optional.empty(), Optional.empty(), retention, Optional.empty(), Optional
              .empty());

    }

  }

  private record JdbcOutboxProperties(
                                      boolean enabled,
                                      Optional<String> table,
                                      Optional<String> payloadTable,
                                      Optional<String> deliveryTable,
                                      Optional<String> housekeepingTable) implements QuarkusMigrationAdapterProperties.JdbcOutboxProperties {
  }

  private record MongoOutboxProperties(
                                       boolean enabled,
                                       String collection,
                                       Optional<String> payloadCollection,
                                       String deliveryCollection,
                                       String housekeepingCollection) implements QuarkusMigrationAdapterProperties.MongoOutboxProperties {
  }

  private record HousekeepingProperties(
                                        java.time.LocalTime start,
                                        java.time.LocalTime end,
                                        Optional<String> zone) implements QuarkusMigrationAdapterProperties.HousekeepingProperties {
  }

  private record OutboxProperties(
                                  Optional<String> pollInterval,
                                  Optional<String> attemptFrequency,
                                  Optional<String> maxAttemptFrequency,
                                  int blockAfterAttempts,
                                  Optional<String> waitForVisibilityAtMost,
                                  int dispatchThreads,
                                  boolean createSchema,
                                  Optional<String> retention,
                                  QuarkusMigrationAdapterProperties.HousekeepingProperties housekeeping,
                                  QuarkusMigrationAdapterProperties.JdbcOutboxProperties jdbc,
                                  QuarkusMigrationAdapterProperties.MongoOutboxProperties mongo) implements QuarkusMigrationAdapterProperties.PhaseTwoOutboxProperties {
  }

  private record WorkflowAdapterCacheProperties(
                                                int maxEntries,
                                                Optional<String> timeToLive,
                                                Optional<String> endedTimeToLive,
                                                boolean releaseOnWorkflowEnd) implements QuarkusMigrationAdapterProperties.WorkflowAdapterCacheProperties {
  }

  private record MetricsProperties(
                                   Optional<String> gaugeCache) implements QuarkusMigrationAdapterProperties.MetricsProperties {
  }

  private record Properties(
                            Optional<List<String>> prioritizedAdapters,
                            Optional<String> resourcesLocation,
                            Map<String, QuarkusMigrationAdapterProperties.AdapterConfiguration> adapters,
                            Map<String, QuarkusMigrationAdapterProperties.WorkflowModuleProperties> workflowModules,
                            QuarkusMigrationAdapterProperties.PhaseTwoOutboxProperties outbox,
                            QuarkusMigrationAdapterProperties.WorkflowAdapterCacheProperties workflowAdapterCache,
                            QuarkusMigrationAdapterProperties.TransactionsProperties transactions,
                            QuarkusMigrationAdapterProperties.DeliveryProperties delivery,
                            QuarkusMigrationAdapterProperties.MetricsProperties metrics) implements QuarkusMigrationAdapterProperties {

    /**
     * None of these fixtures says anything about calls which come twice.
     *
     * @return Nothing
     */
    @Override
    public QuarkusMigrationAdapterProperties.IdempotencyProperties idempotency() {

      return null;

    }

    /**
     * None of these fixtures says that something else serves a task.
     *
     * @return Nothing
     */
    @Override
    public Optional<Boolean> implementedExternally() {

      return Optional.empty();

    }

    /**
     * None of these fixtures writes the permission to share a whole aggregate. It belongs
     * to a workflow anyway, and the core refuses it at every other level.
     */
    @Override
    public Optional<Boolean> allowFullSyncWithBpms() {

      return Optional.empty();

    }

    /**
     * None of these fixtures accepts the expressions of a model either. What the mapper does
     * with that answer is asserted where the level it belongs to is built.
     */
    @Override
    public Optional<Boolean> acceptExpressionsInTheModel() {

      return Optional.empty();

    }


    /**
     * None of these fixtures configures the election. Here the mapper's job is the rest of the
     * tree.
     */
    @Override
    public QuarkusMigrationAdapterProperties.ElectionProperties election() {

      return null;

    }

    /**
     * The adapter ids which were retired on purpose. None of these fixtures names any. So the
     * mapper's list is empty, and the startup check has nothing to keep quiet about.
     */
    @Override
    public Optional<List<String>> retiredAdapters() {

      return Optional.empty();

    }

    /**
     * None of these fixtures configures an extension.
     */
    @Override
    public Map<String, Map<String, String>> extensions() {

      return Map.of();

    }

    /**
     * Without a transaction and without a delivery section.
     */
    private Properties(
        final Optional<List<String>> prioritizedAdapters,
        final Optional<String> resourcesLocation,
        final Map<String, QuarkusMigrationAdapterProperties.AdapterConfiguration> adapters,
        final Map<String, QuarkusMigrationAdapterProperties.WorkflowModuleProperties> workflowModules,
        final QuarkusMigrationAdapterProperties.PhaseTwoOutboxProperties outbox,
        final QuarkusMigrationAdapterProperties.WorkflowAdapterCacheProperties workflowAdapterCache) {

      this(
          prioritizedAdapters, resourcesLocation, adapters, workflowModules, outbox, workflowAdapterCache, null, null, null);

    }

    /**
     * Without a delivery section.
     */
    private Properties(
        final Optional<List<String>> prioritizedAdapters,
        final Optional<String> resourcesLocation,
        final Map<String, QuarkusMigrationAdapterProperties.AdapterConfiguration> adapters,
        final Map<String, QuarkusMigrationAdapterProperties.WorkflowModuleProperties> workflowModules,
        final QuarkusMigrationAdapterProperties.PhaseTwoOutboxProperties outbox,
        final QuarkusMigrationAdapterProperties.WorkflowAdapterCacheProperties workflowAdapterCache,
        final QuarkusMigrationAdapterProperties.TransactionsProperties transactions) {

      this(
          prioritizedAdapters, resourcesLocation, adapters, workflowModules, outbox, workflowAdapterCache, transactions, null, null);

    }

    /**
     * Without a metrics section.
     */
    private Properties(
        final Optional<List<String>> prioritizedAdapters,
        final Optional<String> resourcesLocation,
        final Map<String, QuarkusMigrationAdapterProperties.AdapterConfiguration> adapters,
        final Map<String, QuarkusMigrationAdapterProperties.WorkflowModuleProperties> workflowModules,
        final QuarkusMigrationAdapterProperties.PhaseTwoOutboxProperties outbox,
        final QuarkusMigrationAdapterProperties.WorkflowAdapterCacheProperties workflowAdapterCache,
        final QuarkusMigrationAdapterProperties.TransactionsProperties transactions,
        final QuarkusMigrationAdapterProperties.DeliveryProperties delivery) {

      this(
          prioritizedAdapters, resourcesLocation, adapters, workflowModules, outbox, workflowAdapterCache, transactions, delivery, null);

    }

    /**
     * None of these fixtures declares a task parameter either.
     */
    @Override
    public Optional<List<String>> declaredTaskParams() {

      return Optional.empty();

    }

    /**
     * None of these fixtures configures a message time-to-live.
     * {@code QuarkusMessageTimeToLiveMappingTest} holds the one which does.
     */
    @Override
    public Optional<String> messageTimeToLive() {

      return Optional.empty();

    }

  }

  @Test
  @DisplayName("Every interface property arrives in the core model")
  public void fullTreeArrivesInCoreModel() {

    final var properties = new Properties(
        Optional.of(List.of("c8-cloud", "c7")), Optional.of("classpath*:vanillabp-processes"), Map.of(
            "c8-cloud", new AdapterConfiguration(
                Optional.of("camunda8"), Optional.of(DeploymentFailurePolicy.WARN), Optional
                    .of("adapter-level"), Optional
                        .of(io.vanillabp.integration.adapter.spi.NameClashAvoidance.USE_PREFIX), Optional
                            .of(false), Optional.of(false), Optional.of(List.of("<3")), Optional
                                .of(OutfadedVersionsInUsePolicy.FAIL)),
            "c7", new AdapterConfiguration(
                Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional
                    .empty(), Optional.empty(), Optional.empty(), Map
                        .of("cockpit", Map.of("title", "what c7 is called")))), Map.of(
                            "loan-approval", new WorkflowModuleProperties(
                                Optional.of(List.of("c7")), Map.of("c7",
                                    new AdapterProperties(Optional.of("classpath:c7-bpmn"), Optional
                                        .of(io.vanillabp.integration.adapter.spi.NameClashAvoidance.NONE), Optional
                                            .empty(), Optional.empty(), Optional.empty(), Optional
                                                .empty())), Map
                                                    .of("LoanApproval",
                                                        new WorkflowProperties(
                                                            Optional.of(List.of("c8-cloud")), Map
                                                                .of("c8-cloud", new AdapterProperties(Optional
                                                                    .of("workflow-level"), Optional
                                                                        .empty(), Optional.of(true), Optional
                                                                            .of(true), Optional
                                                                                .of(List.of("1-2", "legacy")), Optional
                                                                                    .empty())), Map
                                                                                        .of("assessRisk",
                                                                                            new TaskProperties(Map
                                                                                                .of("c8-cloud",
                                                                                                    new AdapterProperties(Optional
                                                                                                        .of("task-level"), Optional
                                                                                                            .empty(), Optional
                                                                                                                .empty(), Optional
                                                                                                                    .of(false), Optional
                                                                                                                        .empty(), Optional
                                                                                                                            .empty())))))))), new OutboxProperties(
                                                                                                                                Optional
                                                                                                                                    .of("PT1S"), Optional
                                                                                                                                        .of("PT2S"), Optional
                                                                                                                                            .of("PT20S"), 3, Optional
                                                                                                                                                .of("PT2H"), 2, false, Optional
                                                                                                                                                    .of("P1D"), new HousekeepingProperties(
                                                                                                                                                        java.time.LocalTime
                                                                                                                                                            .of(
                                                                                                                                                                1,
                                                                                                                                                                30), java.time.LocalTime
                                                                                                                                                                    .of(
                                                                                                                                                                        2,
                                                                                                                                                                        45), Optional
                                                                                                                                                                            .of("Europe/Vienna")), new JdbcOutboxProperties(false, Optional
                                                                                                                                                                                .of("HOT_OUTBOX"), Optional
                                                                                                                                                                                    .of(
                                                                                                                                                                                        "HOT_PAYLOAD"), Optional
                                                                                                                                                                                            .of("HOT_DELIVERY"), Optional
                                                                                                                                                                                                .of("HOT_HOUSEKEEPING")), new MongoOutboxProperties(
                                                                                                                                                                                                    false, "hot-outbox", Optional
                                                                                                                                                                                                        .of(
                                                                                                                                                                                                            "hot-payloads"), "hot-deliveries", "hot-housekeeping")), new WorkflowAdapterCacheProperties(
                                                                                                                                                                                                                50_000, Optional
                                                                                                                                                                                                                    .of("PT30M"), Optional
                                                                                                                                                                                                                        .of("PT2M"), true));

    final var core = QuarkusMigrationAdapterPropertiesMapper.INSTANCE.toCore(properties);

    assertEquals(List.of("c8-cloud", "c7"), core.getPrioritizedAdapters());
    assertEquals("classpath*:vanillabp-processes", core.getResourcesLocation());
    assertEquals(
        Map.of(
            "c8-cloud", "camunda8",
            "c7", "c7"),
        core.adapterTypes());
    assertEquals(DeploymentFailurePolicy.WARN, core.getDeploymentFailureFor("c8-cloud"));
    assertEquals(DeploymentFailurePolicy.FAIL, core.getDeploymentFailureFor("c7"));

    final var module = core.getWorkflowModules().get("loan-approval");
    assertEquals(List.of("c7"), module.getPrioritizedAdapters());
    assertEquals("classpath:c7-bpmn", module.getAdapters().get("c7").getResourcesLocation());
    final var workflow = module.getWorkflows().get("LoanApproval");
    assertEquals(List.of("c8-cloud"), workflow.getPrioritizedAdapters());
    assertEquals("workflow-level", workflow.getAdapters().get("c8-cloud").getResourcesLocation());
    assertEquals(
        "task-level",
        workflow.getTasks().get("assessRisk").getAdapters().get("c8-cloud").getResourcesLocation());
    assertEquals("adapter-level", core.getAdapters().get("c8-cloud").getResourcesLocation());
    // What an extension gets for ONE adapter is bound too. Otherwise the resolution would
    // offer a position which nothing ever fills.
    assertEquals(
        Map.of("cockpit", Map.of("title", "what c7 is called")),
        core.getAdapters().get("c7").getExtensions());
    // The switch travels through the same four levels as every adapter-scoped key.
    assertEquals(
        Boolean.FALSE,
        core.getAdapters().get("c8-cloud").getDeduplicateDeliveries());
    assertEquals(
        Boolean.TRUE,
        workflow.getAdapters().get("c8-cloud").getDeduplicateDeliveries());
    assertEquals(
        Boolean.FALSE,
        workflow.getTasks().get("assessRisk").getAdapters().get("c8-cloud").getDeduplicateDeliveries());
    // The outfaded versions and their policy travel through the same levels. An empty
    // Optional has to arrive as null, so that the next level decides.
    assertEquals(
        List.of("<3"),
        core.getAdapters().get("c8-cloud").getOutfadedVersions());
    assertEquals(
        OutfadedVersionsInUsePolicy.FAIL,
        core.getAdapters().get("c8-cloud").getOutfadedVersionsInUse());
    assertEquals(
        List.of("1-2", "legacy"),
        workflow.getAdapters().get("c8-cloud").getOutfadedVersions());
    assertNull(workflow.getAdapters().get("c8-cloud").getOutfadedVersionsInUse());
    assertNull(workflow.getTasks().get("assessRisk").getAdapters().get("c8-cloud").getOutfadedVersions());

    assertEquals(Duration.ofSeconds(1), core.getOutbox().getPollInterval());
    assertEquals(Duration.ofSeconds(2), core.getOutbox().getAttemptFrequency());
    assertEquals(Duration.ofSeconds(20), core.getOutbox().getMaxAttemptFrequency());
    assertEquals(3, core.getOutbox().getBlockAfterAttempts());
    assertEquals(Duration.ofHours(2), core.getOutbox().getWaitForVisibilityAtMost());
    assertFalse(core.getOutbox().isCreateSchema());
    assertEquals(Duration.ofDays(1), core.getOutbox().getRetention());
    assertFalse(core.getOutbox().getJdbc().isEnabled());
    assertEquals("HOT_OUTBOX", core.getOutbox().getJdbc().getTable());
    assertEquals("HOT_PAYLOAD", core.getOutbox().getJdbc().getPayloadTable());
    assertEquals("HOT_DELIVERY", core.getOutbox().getJdbc().getDeliveryTable());
    assertFalse(core.getOutbox().getMongo().isEnabled());
    assertEquals("hot-outbox", core.getOutbox().getMongo().getCollection());
    assertEquals("hot-payloads", core.getOutbox().getMongo().getPayloadCollection());
    assertEquals("hot-deliveries", core.getOutbox().getMongo().getDeliveryCollection());

    assertEquals(50_000, core.getWorkflowAdapterCache().getMaxEntries());
    assertEquals(Duration.ofMinutes(30), core.getWorkflowAdapterCache().getTimeToLive());
    assertEquals(Duration.ofMinutes(2), core.getWorkflowAdapterCache().getEndedTimeToLive());
    assertTrue(core.getWorkflowAdapterCache().isReleaseOnWorkflowEnd());

  }

  @Test
  @DisplayName("Without a key, the election-cache values are the core defaults")
  public void workflowAdapterCacheDefaultsMatchCoreDefaults() {

    final var config = new SmallRyeConfigBuilder()
        .withMapping(QuarkusMigrationAdapterProperties.class)
        .build();
    final var mappedDefaults = QuarkusMigrationAdapterPropertiesMapper.INSTANCE.toCore(
        config
            .getConfigMapping(QuarkusMigrationAdapterProperties.class)
            .workflowAdapterCache());

    final var coreDefaults = new io.vanillabp.integration.adapter.migration.config.WorkflowAdapterCacheProperties();
    assertEquals(coreDefaults.getMaxEntries(), mappedDefaults.getMaxEntries());
    assertEquals(coreDefaults.getTimeToLive(), mappedDefaults.getTimeToLive());
    assertEquals(coreDefaults.getEndedTimeToLive(), mappedDefaults.getEndedTimeToLive());
    assertEquals(coreDefaults.isReleaseOnWorkflowEnd(), mappedDefaults.isReleaseOnWorkflowEnd());

  }

  @Test
  @DisplayName("Without a key, the gauge-cache is the core default")
  public void metricsDefaultsMatchCoreDefaults() {

    final var config = new SmallRyeConfigBuilder()
        .withMapping(QuarkusMigrationAdapterProperties.class)
        .build();
    final var mappedDefaults = QuarkusMigrationAdapterPropertiesMapper.INSTANCE
        .toCore(
            config
                .getConfigMapping(QuarkusMigrationAdapterProperties.class)
                .metrics());

    final var coreDefaults = new io.vanillabp.integration.adapter.migration.config.MetricsProperties();
    assertEquals(coreDefaults.getGaugeCache(), mappedDefaults.getGaugeCache());

  }

  @Test
  @DisplayName("A configured gauge-cache travels into the core model")
  public void configuredGaugeCacheTravels() {

    final var properties = new Properties(
        Optional.empty(), Optional.empty(), Map.of(), Map
            .of(), null, null, null, null, new MetricsProperties(Optional.of("PT30S")));

    final var core = QuarkusMigrationAdapterPropertiesMapper.INSTANCE.toCore(properties);

    assertEquals(Duration.ofSeconds(30), core.getMetrics().getGaugeCache());

  }

  @Test
  @DisplayName("The section about calls which come twice has the core defaults, and its keys travel")
  public void theIdempotencySectionTravels() {

    final var defaults = QuarkusMigrationAdapterPropertiesMapper.INSTANCE
        .toCore(
            new SmallRyeConfigBuilder()
                .withMapping(QuarkusMigrationAdapterProperties.class)
                .build()
                .getConfigMapping(QuarkusMigrationAdapterProperties.class))
        .getIdempotency();
    final var coreDefaults = new io.vanillabp.integration.adapter.migration.config.IdempotencyProperties();
    assertEquals(coreDefaults.getRetention(), defaults.getRetention());
    assertEquals(coreDefaults.getTaskRetention(), defaults.getTaskRetention());
    assertEquals(coreDefaults.getTable(), defaults.getTable());
    assertEquals(coreDefaults.getCollection(), defaults.getCollection());
    assertNull(defaults.getDefaultStore());

    final var configured = QuarkusMigrationAdapterPropertiesMapper.INSTANCE
        .toCore(
            new SmallRyeConfigBuilder()
                .withMapping(QuarkusMigrationAdapterProperties.class)
                .withDefaultValue("vanillabp.idempotency.retention", "PT2H")
                .withDefaultValue("vanillabp.idempotency.task-retention", "P60D")
                .withDefaultValue("vanillabp.idempotency.default-store", "mongo")
                .withDefaultValue("vanillabp.idempotency.table", "MY_CALLS")
                .withDefaultValue("vanillabp.idempotency.collection", "my-calls")
                .build()
                .getConfigMapping(QuarkusMigrationAdapterProperties.class))
        .getIdempotency();
    assertEquals(Duration.ofHours(2), configured.getRetention());
    assertEquals(Duration.ofDays(60), configured.getTaskRetention());
    assertEquals(
        io.vanillabp.integration.adapter.migration.config.IdempotencyProperties.Store.MONGO,
        configured.getDefaultStore());
    assertEquals("MY_CALLS", configured.getTable());
    assertEquals("my-calls", configured.getCollection());

  }

  @Test
  @DisplayName("The interface's @WithDefault outbox values equal the core defaults")
  public void outboxDefaultsMatchCoreDefaults() {

    // instantiate the REAL mapping with an empty configuration so SmallRye fills
    // the @WithDefault values, map onto the core and compare against the core's
    // field initializers - pins the necessarily duplicated defaults against drift
    final var config = new SmallRyeConfigBuilder()
        .withMapping(QuarkusMigrationAdapterProperties.class)
        .build();
    final var mappedDefaults = QuarkusMigrationAdapterPropertiesMapper.INSTANCE.toCore(
        config
            .getConfigMapping(QuarkusMigrationAdapterProperties.class)
            .outbox());

    final var coreDefaults = new PhaseTwoOutboxProperties();
    assertEquals(coreDefaults.getPollInterval(), mappedDefaults.getPollInterval());
    assertEquals(coreDefaults.getAttemptFrequency(), mappedDefaults.getAttemptFrequency());
    assertEquals(coreDefaults.getMaxAttemptFrequency(), mappedDefaults.getMaxAttemptFrequency());
    assertEquals(coreDefaults.getBlockAfterAttempts(), mappedDefaults.getBlockAfterAttempts());
    // Not set on either side. That makes both read the time which the attempts take.
    assertEquals(coreDefaults.getWaitForVisibilityAtMost(), mappedDefaults.getWaitForVisibilityAtMost());
    assertEquals(coreDefaults.getDispatchThreads(), mappedDefaults.getDispatchThreads());
    assertEquals(coreDefaults.isCreateSchema(), mappedDefaults.isCreateSchema());
    assertEquals(coreDefaults.getRetention(), mappedDefaults.getRetention());
    assertEquals(coreDefaults.getJdbc().isEnabled(), mappedDefaults.getJdbc().isEnabled());
    assertEquals(coreDefaults.getJdbc().getTable(), mappedDefaults.getJdbc().getTable());
    assertEquals(coreDefaults.getJdbc().getPayloadTable(), mappedDefaults.getJdbc().getPayloadTable());
    assertEquals(coreDefaults.getMongo().isEnabled(), mappedDefaults.getMongo().isEnabled());
    assertEquals(coreDefaults.getMongo().getCollection(), mappedDefaults.getMongo().getCollection());
    // Both sides leave it unset. So the comparison is about the name which the core
    // builds from the outbox collection, and not about two null values.
    assertEquals(
        coreDefaults.getMongo().payloadCollectionName(),
        mappedDefaults.getMongo().payloadCollectionName());
    assertEquals(
        coreDefaults.getMongo().getDeliveryCollection(),
        mappedDefaults.getMongo().getDeliveryCollection());

  }

  @Test
  @DisplayName("The delivery retention travels, and is absent where it is not configured")
  public void theDeliveryRetentionTravels() {

    // The delivery log resolves this against the outbox retention. So "not configured"
    // has to arrive as null, not as a zero or as a default of its own.
    final var configured = QuarkusMigrationAdapterPropertiesMapper.INSTANCE
        .toCore(new DeliveryProperties(Optional.empty(), Optional.empty(), Optional.of("P30D")));
    assertEquals(Duration.ofDays(30), configured.getRetention());

    final var unconfigured = QuarkusMigrationAdapterPropertiesMapper.INSTANCE
        .toCore(new DeliveryProperties(Optional.empty(), Optional.empty(), Optional.empty()));
    assertEquals(null, unconfigured.getRetention());
    assertEquals(
        Duration.ofDays(7),
        io.vanillabp.integration.adapter.migration.config.DeliveryProperties
            .resolveRetention(unconfigured, Duration.ofDays(7)),
        "and the resolution then answers the outbox number");

  }

  @Test
  @DisplayName("The unguarded-writes setting travels globally and per workflow module")
  public void transactionsSettingTravelsGloballyAndPerModule() {

    final var accepted = io.vanillabp.integration.adapter.migration.config.TransactionsProperties.UnguardedAggregateWrites.ACCEPTED;
    final var rejected = io.vanillabp.integration.adapter.migration.config.TransactionsProperties.UnguardedAggregateWrites.REJECTED;

    final var properties = new Properties(
        Optional.empty(), Optional.empty(), Map.of(), Map
            .of(
                "loan-approval",
                new WorkflowModuleProperties(
                    Optional.empty(), Map.of(), Map.of(), new TransactionsProperties(Optional.of(accepted))),
                "payments",
                new WorkflowModuleProperties(
                    Optional.empty(), Map.of(), Map.of(), new TransactionsProperties(Optional
                        .empty()))), null, null, new TransactionsProperties(Optional.of(rejected)));

    final var core = QuarkusMigrationAdapterPropertiesMapper.INSTANCE.toCore(properties);

    assertEquals(rejected, core.getTransactions().getUnguardedAggregateWrites());
    // The module's own value wins. A module which says nothing, and a module without any
    // section at all, inherit what the application configured globally.
    assertTrue(core.acceptsUnguardedAggregateWrites("loan-approval"));
    assertFalse(core.acceptsUnguardedAggregateWrites("payments"));
    assertFalse(core.acceptsUnguardedAggregateWrites("unconfigured-module"));

  }

  @Test
  @DisplayName("The release-on-workflow-end setting travels globally and per workflow module")
  public void deliverySettingTravelsGloballyAndPerModule() {

    final var properties = new Properties(
        Optional.empty(), Optional.empty(), Map.of(), Map
            .of(
                "loan-approval",
                new WorkflowModuleProperties(
                    Optional.empty(), Map.of(), Map.of(), null, new DeliveryProperties(Optional.of(true))),
                "payments",
                new WorkflowModuleProperties(
                    Optional.empty(), Map.of(), Map.of(), null, new DeliveryProperties(Optional
                        .empty()))), null, null, null, new DeliveryProperties(Optional.of(false)));

    final var core = QuarkusMigrationAdapterPropertiesMapper.INSTANCE.toCore(properties);

    assertEquals(Boolean.FALSE, core.getDelivery().getReleaseOnWorkflowEnd());
    // The module's own value wins. A module which says nothing, and a module without any
    // section at all, inherit what the application configured globally.
    assertTrue(core.releasesDeliveryRecordsOnWorkflowEnd("loan-approval"));
    assertFalse(core.releasesDeliveryRecordsOnWorkflowEnd("payments"));
    assertFalse(core.releasesDeliveryRecordsOnWorkflowEnd("unconfigured-module"));

  }

  @Test
  @DisplayName("The maximum age of an open task travels through all four levels")
  public void maxTaskAgeTravelsThroughEveryLevel() {

    final var task = new TaskProperties(
        Map.of(), new DeliveryProperties(Optional.empty(), Optional.of("P40D")));
    final var workflow = new WorkflowProperties(
        Optional.empty(), Map.of(), Map.of("awaitSignature", task), new DeliveryProperties(
            Optional.empty(), Optional.of("P30D")));
    final var module = new WorkflowModuleProperties(
        Optional.empty(), Map.of(), Map.of("LoanApproval", workflow), null, new DeliveryProperties(
            Optional.empty(), Optional.of("P20D")));
    final var properties = new Properties(
        Optional.empty(), Optional.empty(), Map.of(), Map.of("loan-approval",
            module), null, null, null, new DeliveryProperties(Optional.empty(), Optional.of("P10D")));

    final var core = QuarkusMigrationAdapterPropertiesMapper.INSTANCE.toCore(properties);
    core.validateAndLink();

    assertEquals(Duration.ofDays(10), core.maxTaskAge("payments", null, null));
    assertEquals(Duration.ofDays(20), core.maxTaskAge("loan-approval", "OtherProcess", null));
    assertEquals(Duration.ofDays(30), core.maxTaskAge("loan-approval", "LoanApproval", "otherTask"));
    assertEquals(Duration.ofDays(40), core.maxTaskAge("loan-approval", "LoanApproval", "awaitSignature"));

  }

  @Test
  @DisplayName("The review of a workflow's concurrent branches reaches the core at the workflow")
  public void reviewedBranchesTravelToTheCore() {

    final var workflow = org.mockito.Mockito
        .mock(QuarkusMigrationAdapterProperties.WorkflowProperties.class);
    // every other answer is Mockito's empty one: an empty Optional, an empty map
    org.mockito.Mockito.when(workflow.concurrentBranchesReviewed()).thenReturn(Optional.of(Boolean.TRUE));

    final var core = QuarkusMigrationAdapterPropertiesMapper.INSTANCE.toCore(workflow);

    assertEquals(Boolean.TRUE, core.getConcurrentBranchesReviewed());

  }

  @Test
  @DisplayName("Empty optionals map to the core model's defaults")
  public void emptyOptionalsMapToDefaults() {

    final var properties = new Properties(
        Optional.empty(), Optional.empty(), Map.of(), Map.of(), null, null);

    final var core = QuarkusMigrationAdapterPropertiesMapper.INSTANCE.toCore(properties);

    assertTrue(core.getPrioritizedAdapters().isEmpty());
    assertNull(core.getResourcesLocation());
    assertTrue(core.getAdapters().isEmpty());
    assertTrue(core.getWorkflowModules().isEmpty());

  }

}
