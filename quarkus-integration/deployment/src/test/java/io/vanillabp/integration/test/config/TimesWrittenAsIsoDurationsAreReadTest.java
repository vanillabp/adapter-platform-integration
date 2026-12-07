package io.vanillabp.integration.test.config;

import java.time.Duration;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;
import io.vanillabp.integration.adapter.migration.config.MigrationAdapterProperties;
import io.vanillabp.integration.runtime.workflowmodule.WorkflowModule;
import io.vanillabp.integration.test.adapter.DummyAdapters;
import io.vanillabp.integration.test.adapter.TestAdapterDeploymentService;
import io.vanillabp.integration.test.adapter.TestAdapterDeploymentServiceProducer;
import io.vanillabp.integration.test.adapter.TestMigratableProcessService;
import io.vanillabp.integration.test.adapter.TestPhaseTwoOutbox;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import jakarta.inject.Inject;

/**
 * The keys of the platform which hold a time are bound as text on Quarkus. Written as ISO-8601
 * durations, they reach the core model as the durations they say.
 */
@ExtendWith(SuppressOutputExtension.class)
public class TimesWrittenAsIsoDurationsAreReadTest {

  @RegisterExtension
  static final QuarkusExtensionTest extensionTest = new QuarkusExtensionTest()
      .setArchiveProducer(() -> ShrinkWrap
          .create(JavaArchive.class)
          .addPackage("io.vanillabp.integration.test.samples.sample")
          .addAsResource("times-written-as-iso-durations/application.yaml", "application.yaml")
          .addAsResource("workflow-module-descriptor/workflow-module", WorkflowModule.METAINF_WORKFLOWMODULE)
          .addClass(DummyAdapters.class)
          .addClass(TestPhaseTwoOutbox.class)
          .addClass(TestAdapterDeploymentService.class)
          .addClass(TestAdapterDeploymentServiceProducer.class)
          .addClass(TestMigratableProcessService.class))
      .addBuildChainCustomizer(DummyAdapters.oneDummyAdapter());

  @Inject
  MigrationAdapterProperties properties;

  @Test
  @DisplayName("Times written as ISO-8601 durations reach the core model")
  public void timesWrittenAsIsoDurationsReachTheCoreModel() {

    final var outbox = properties.getOutbox();
    Assertions.assertEquals(Duration.ofMillis(1500), outbox.getPollInterval());
    Assertions.assertEquals(Duration.ofSeconds(20), outbox.getAttemptFrequency());
    Assertions.assertEquals(Duration.ofMinutes(10), outbox.getMaxAttemptFrequency());
    Assertions.assertEquals(Duration.ofHours(4), outbox.getWaitForVisibilityAtMost());
    Assertions.assertEquals(Duration.ofDays(3), outbox.getRetention());
    Assertions.assertEquals(Duration.ofDays(10), properties
        .getDelivery()
        .getMaxTaskAge());
    Assertions.assertEquals(Duration.ofDays(14), properties.resolvedDeliveryRetention());
    Assertions.assertEquals(Duration.ZERO, properties.resolvedWorkflowStartRetention());
    Assertions.assertEquals(Duration.ofHours(2), properties
        .getWorkflowAdapterCache()
        .getTimeToLive());
    Assertions.assertEquals(Duration.ofMinutes(1), properties
        .getWorkflowAdapterCache()
        .getEndedTimeToLive());
    Assertions.assertEquals(Duration.ZERO, properties
        .getMetrics()
        .resolvedGaugeCache());
    Assertions.assertEquals(Duration.ofMinutes(2), properties.messageTimeToLive("test-module", "TestProcess",
        "ContractSigned"));

  }

}
