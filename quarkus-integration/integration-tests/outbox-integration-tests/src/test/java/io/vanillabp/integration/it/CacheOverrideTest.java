package io.vanillabp.integration.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;
import io.vanillabp.integration.adapter.migration.processservice.WorkflowAdapterCacheStatistics;
import io.vanillabp.integration.adapter.spi.WorkflowAwareness;
import io.vanillabp.integration.test.Aggregate;
import io.vanillabp.integration.test.AggregatePersistence;
import io.vanillabp.integration.test.PerAdapterAwarenessSource;
import io.vanillabp.integration.test.RecordingPhaseTwoListener;
import io.vanillabp.integration.test.RecordingWorkflowAdapterCache;
import io.vanillabp.integration.test.WorkflowService;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import jakarta.inject.Inject;
import jakarta.transaction.UserTransaction;

/**
 * The SPI to override the cache. A {@code WorkflowAdapterCache} bean which the application
 * provides replaces VanillaBP's {@code @Reserve} bean in memory. The election reads from
 * AND writes into the application's bean. That is how a cluster shares elections through
 * its own cache infrastructure. The lookups of this bean are counted like those of every
 * other cache.
 */
@ExtendWith(SuppressOutputExtension.class)
public class CacheOverrideTest {

  @RegisterExtension
  static final QuarkusExtensionTest extensionTest = new QuarkusExtensionTest()
      .setArchiveProducer(() -> ShrinkWrap
          .create(JavaArchive.class)
          .addAsResource("cache-override.yaml", "application.yaml")
          .addClass(Aggregate.class)
          .addClass(AggregatePersistence.class)
          .addClass(WorkflowService.class)
          .addClass(RecordingPhaseTwoListener.class)
          .addClass(PerAdapterAwarenessSource.class)
          .addClass(RecordingWorkflowAdapterCache.class)
          .addAsResource("workflow-module-descriptor/workflow-module", "META-INF/workflow-module"))
      .overrideRuntimeConfigKey("quarkus.datasource.jdbc.url", "jdbc:h2:mem:cache-override-it;DB_CLOSE_DELAY=-1");

  @Inject
  WorkflowService workflowService;

  @Inject
  RecordingWorkflowAdapterCache cache;

  @Inject
  PerAdapterAwarenessSource awareness;

  @Inject
  WorkflowAdapterCacheStatistics statistics;

  @Inject
  UserTransaction userTransaction;

  @Test
  @DisplayName("An application-provided cache bean replaces the in-memory default")
  public void applicationProvidedCacheReplacesTheDefault() throws Exception {

    awareness.answerFor("test", WorkflowAwareness.ACTIVE);

    userTransaction.begin();
    final Aggregate aggregate;
    try {
      aggregate = workflowService.startWorkflow("cache-override");
      workflowService.completeTask(aggregate, "task-cache");
      userTransaction.commit();
    } catch (final Exception e) {
      userTransaction.rollback();
      throw e;
    }

    // the election consulted AND populated the application's bean
    assertFalse(cache.getGets().isEmpty(), "the election must consult the application's cache");
    assertEquals(1, cache.getPuts().size(), "one successful election, one put");
    assertTrue(
        cache
            .getPuts()
            .getFirst()
            .endsWith("|"
                + aggregate.getId()
                + "->test"),
        "the successful election must be stored in the application's cache but got: "
            + cache.getPuts());

    // its lookups are counted like those of every other cache. A metric which disappeared
    // once an application plugs in its own cache would surprise exactly the operator who
    // needs it
    assertTrue(
        (statistics.getHits() + statistics.getMisses()) > 0,
        "the lookups of an application-provided cache are counted, too");
    // a size and an eviction belong to an implementation, so they are not among the
    // numbers of the election at all. See InMemoryWorkflowAdapterCacheStatistics
    assertTrue(
        java.util.Arrays
            .stream(WorkflowAdapterCacheStatistics.class.getMethods())
            .noneMatch(method -> method.getName().contains("Size") || method.getName().contains("Eviction")),
        "the numbers of the election must not promise what only an implementation can know");

  }

}
