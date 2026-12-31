package io.vanillabp.integration.test.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.vanillabp.integration.adapter.AdapterConfigurationBase;
import io.vanillabp.integration.adapter.migration.config.DeliveryProperties;
import io.vanillabp.integration.adapter.migration.config.MetricsProperties;
import io.vanillabp.integration.adapter.migration.config.MigrationAdapterProperties;
import io.vanillabp.integration.adapter.migration.config.PhaseTwoOutboxProperties;
import io.vanillabp.integration.adapter.migration.config.WorkflowAdapterCacheProperties;
import io.vanillabp.integration.processservice.SpringBootMigrationAdapterAutoConfiguration;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.integration.workflowmodule.WorkflowModule;
import io.vanillabp.integration.workflowmodule.WorkflowModules;
import lombok.Getter;
import lombok.Setter;

/**
 * A key of the core model which holds a time takes an ISO-8601 duration only on Spring Boot. A
 * number without a unit and Spring Boot's short form end the start, with a message which says
 * what to write instead. Every other binding of the application, an adapter's overlay included,
 * keeps Spring Boot's own conversion.
 */
@ExtendWith(SuppressOutputExtension.class)
public class AKeyWhichHoldsATimeTakesAnIsoDurationTest {

  private static final String MODULE = "vanillabp.workflow-modules.test-module";

  private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
      .withUserConfiguration(ClasspathFactsConfiguration.class)
      .withConfiguration(
          AutoConfigurations.of(SpringBootMigrationAdapterAutoConfiguration.class))
      .withPropertyValues(
          "vanillabp.adapters.test.type=dummy",
          MODULE
              + ".prioritized-adapters=test");

  /**
   * The classpath facts which a scan would find. The binding under test does not depend on the
   * scan.
   */
  @Configuration
  static class ClasspathFactsConfiguration {

    @Bean
    WorkflowModules workflowModules() {
      return new WorkflowModules(List.of(WorkflowModule
          .builder()
          .id("test-module")
          .sourceUri("file:/test")
          .build()));
    }

    @Bean
    AdapterConfigurationBase testAdapterConfiguration() {
      return new AdapterConfigurationBase() {
        @Override
        public String getAdapterType() {
          return "dummy";
        }
      };
    }

  }

  /** An adapter's overlay with a time of its own, which the platform leaves alone. */
  @Getter
  @Setter
  @ConfigurationProperties(MigrationAdapterProperties.PREFIX)
  static class AdapterOverlayWithATime {

    private Map<String, AdapterSection> adapters = Map.of();

    @Getter
    @Setter
    static class AdapterSection {

      private Duration jobTimeout;

    }

  }

  @Configuration
  @EnableConfigurationProperties(AdapterOverlayWithATime.class)
  static class OverlayConfiguration {
  }

  @Test
  @DisplayName("A number without a unit and a short form end the start, all in one message")
  public void aNumberWithoutAUnitAndAShortFormEndTheStart() {

    contextRunner
        .withPropertyValues(
            "vanillabp.outbox.poll-interval=1500",
            "vanillabp.delivery.retention=7d",
            "vanillabp.workflow-adapter-cache.time-to-live=PT0S",
            MODULE
                + ".workflows.TestProcess.messages.ContractSigned.message-time-to-live=10m",
            MODULE
                + ".workflows.TestProcess.tasks.sign.delivery.max-task-age=-PT1H")
        .run(context -> {

          assertNotNull(context.getStartupFailure());
          assertEquals(
              """
                  A key which holds a time takes an ISO-8601 duration only, such as 'PT10S', 'PT5M' or 'P7D'. \
                  Spring Boot and Quarkus read the other forms differently, so VanillaBP reads none of them. \
                  Change these values:
                    'vanillabp.delivery.retention' is '7d'. Write it as an ISO-8601 duration: 'P7D'.
                    'vanillabp.outbox.poll-interval' is 1500, a number without a unit. Spring Boot reads such a number as milliseconds and Quarkus as seconds, so VanillaBP reads neither. Write an ISO-8601 duration: 'PT1.5S' if you meant 1500 milliseconds, or 'PT25M' if you meant 1500 seconds.
                    'vanillabp.workflow-adapter-cache.time-to-live' is 'PT0S', which is zero. Write one millisecond or longer, such as 'PT5S'.
                    'vanillabp.workflow-modules.test-module.workflows.TestProcess.messages.ContractSigned.message-time-to-live' is '10m'. Write it as an ISO-8601 duration: 'PT10M'.
                    'vanillabp.workflow-modules.test-module.workflows.TestProcess.tasks.sign.delivery.max-task-age' is '-PT1H', which is negative. Write 'PT0S' or more.""",
              rootMessage(context.getStartupFailure()));

        });

  }

  @Test
  @DisplayName("An empty time ends the start and names the default which removing the key keeps")
  public void anEmptyTimeEndsTheStart() {

    contextRunner
        .withPropertyValues(
            "vanillabp.outbox.poll-interval=",
            "vanillabp.outbox.retention= ",
            "vanillabp.outbox.wait-for-visibility-at-most=",
            "vanillabp.delivery.max-task-age=",
            "vanillabp.delivery.retention=",
            "vanillabp.workflow-adapter-cache.ended-time-to-live=",
            MODULE
                + ".message-time-to-live=",
            MODULE
                + ".workflows.TestProcess.tasks.sign.delivery.max-task-age=")
        .run(context -> {

          assertNotNull(context.getStartupFailure());
          assertEquals(
              """
                  A key which holds a time takes an ISO-8601 duration only, such as 'PT10S', 'PT5M' or 'P7D'. \
                  Spring Boot and Quarkus read the other forms differently, so VanillaBP reads none of them. \
                  Change these values:
                    'vanillabp.delivery.max-task-age' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key to keep the default 'P30D'.
                    'vanillabp.delivery.retention' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key.
                    'vanillabp.outbox.poll-interval' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key to keep the default 'PT10S'.
                    'vanillabp.outbox.retention' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key to keep the default 'P7D'.
                    'vanillabp.outbox.wait-for-visibility-at-most' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key.
                    'vanillabp.workflow-adapter-cache.ended-time-to-live' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key to keep the default 'PT5M'.
                    'vanillabp.workflow-modules.test-module.message-time-to-live' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key.
                    'vanillabp.workflow-modules.test-module.workflows.TestProcess.tasks.sign.delivery.max-task-age' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key.""",
              rootMessage(context.getStartupFailure()));

        });

  }

  @Test
  @DisplayName("Times written as ISO-8601 durations are bound at every level")
  public void timesWrittenAsIsoDurationsAreBound() {

    contextRunner
        .withPropertyValues(
            "vanillabp.outbox.poll-interval=PT1.5S",
            "vanillabp.outbox.attempt-frequency=PT20S",
            "vanillabp.outbox.max-attempt-frequency=PT10M",
            "vanillabp.outbox.wait-for-visibility-at-most=PT4H",
            "vanillabp.outbox.retention=P3D",
            "vanillabp.delivery.max-task-age=P10D",
            "vanillabp.delivery.retention=P14D",
            "vanillabp.delivery.workflow-start-retention=PT0S",
            "vanillabp.workflow-adapter-cache.time-to-live=PT2H",
            "vanillabp.workflow-adapter-cache.ended-time-to-live=PT1M",
            "vanillabp.metrics.gauge-cache=PT0S",
            "vanillabp.idempotency.retention=PT2H",
            "vanillabp.idempotency.task-retention=P60D",
            MODULE
                + ".message-time-to-live=PT2M",
            MODULE
                + ".workflows.TestProcess.messages.ContractSigned.message-time-to-live=PT4M",
            MODULE
                + ".workflows.TestProcess.tasks.sign.delivery.max-task-age=PT0S")
        .run(context -> {

          assertNull(context.getStartupFailure());
          final var properties = context.getBean(MigrationAdapterProperties.class);
          final var outbox = properties.getOutbox();
          assertEquals(Duration.ofMillis(1500), outbox.getPollInterval());
          assertEquals(Duration.ofSeconds(20), outbox.getAttemptFrequency());
          assertEquals(Duration.ofMinutes(10), outbox.getMaxAttemptFrequency());
          assertEquals(Duration.ofHours(4), outbox.getWaitForVisibilityAtMost());
          assertEquals(Duration.ofDays(3), outbox.getRetention());
          assertEquals(Duration.ofDays(10), properties
              .getDelivery()
              .getMaxTaskAge());
          assertEquals(Duration.ofDays(14), properties.resolvedDeliveryRetention());
          assertEquals(Duration.ZERO, properties.resolvedWorkflowStartRetention());
          assertEquals(Duration.ofHours(2), properties
              .getWorkflowAdapterCache()
              .getTimeToLive());
          assertEquals(Duration.ofMinutes(1), properties
              .getWorkflowAdapterCache()
              .getEndedTimeToLive());
          assertEquals(Duration.ZERO, properties
              .getMetrics()
              .resolvedGaugeCache());
          assertEquals(Duration.ofHours(2), properties
              .getIdempotency()
              .getRetention());
          assertEquals(Duration.ofDays(60), properties
              .getIdempotency()
              .getTaskRetention());
          assertEquals(Duration.ofMinutes(2), properties.messageTimeToLive("test-module", "OtherProcess", "M"));
          assertEquals(Duration.ofMinutes(4), properties.messageTimeToLive("test-module", "TestProcess",
              "ContractSigned"));

        });

  }

  @Test
  @DisplayName("Without any time written, the defaults stay as they were")
  public void theDefaultsStayAsTheyWere() {

    contextRunner.run(context -> {

      assertNull(context.getStartupFailure());
      final var properties = context.getBean(MigrationAdapterProperties.class);
      final var outbox = properties.getOutbox();
      assertEquals(PhaseTwoOutboxProperties.DEFAULT_POLL_INTERVAL, outbox.getPollInterval());
      assertEquals(Duration.parse("PT10S"), outbox.getPollInterval());
      assertEquals(Duration.parse("PT30S"), outbox.getAttemptFrequency());
      assertEquals(Duration.parse("PT5M"), outbox.getMaxAttemptFrequency());
      assertNull(outbox.getWaitForVisibilityAtMost());
      assertEquals(Duration.parse("P7D"), outbox.getRetention());
      assertEquals(DeliveryProperties.DEFAULT_MAX_TASK_AGE, properties.maxTaskAge("test-module", "TestProcess",
          "sign"));
      assertEquals(Duration.parse("P30D"), DeliveryProperties.DEFAULT_MAX_TASK_AGE);
      assertEquals(Duration.parse("P7D"), properties.resolvedDeliveryRetention());
      assertEquals(Duration.parse("P30D"), properties.resolvedWorkflowStartRetention());
      assertEquals(WorkflowAdapterCacheProperties.DEFAULT_TIME_TO_LIVE, properties
          .getWorkflowAdapterCache()
          .getTimeToLive());
      assertEquals(Duration.parse("PT1H"), WorkflowAdapterCacheProperties.DEFAULT_TIME_TO_LIVE);
      assertEquals(Duration.parse("PT5M"), properties
          .getWorkflowAdapterCache()
          .getEndedTimeToLive());
      assertEquals(MetricsProperties.DEFAULT_GAUGE_CACHE, properties
          .getMetrics()
          .resolvedGaugeCache());
      assertEquals(Duration.parse("PT10S"), MetricsProperties.DEFAULT_GAUGE_CACHE);
      assertNull(properties.messageTimeToLive("test-module", "TestProcess", "M"));

    });

  }

  @Test
  @DisplayName("A time of an adapter's own overlay keeps Spring Boot's conversion")
  public void aTimeOfAnAdaptersOverlayIsLeftAlone() {

    contextRunner
        .withUserConfiguration(OverlayConfiguration.class)
        .withPropertyValues("vanillabp.adapters.test.job-timeout=5s")
        .run(context -> {

          assertNull(context.getStartupFailure());
          assertEquals(Duration.ofSeconds(5), context
              .getBean(AdapterOverlayWithATime.class)
              .getAdapters()
              .get("test")
              .getJobTimeout());

        });

  }

  @Test
  @DisplayName("A refused time is no key nobody reads")
  public void aRefusedTimeIsNoKeyNobodyReads() {

    contextRunner
        .withPropertyValues("vanillabp.outbox.retention=7d")
        .run(context -> {

          // the message would be the one about a key nobody reads, if the refused key counted as
          // unread
          assertEquals(
              """
                  A key which holds a time takes an ISO-8601 duration only, such as 'PT10S', 'PT5M' or 'P7D'. \
                  Spring Boot and Quarkus read the other forms differently, so VanillaBP reads none of them. \
                  Change these values:
                    'vanillabp.outbox.retention' is '7d'. Write it as an ISO-8601 duration: 'P7D'.""",
              rootMessage(context.getStartupFailure()));

        });

  }

  private static String rootMessage(
      final Throwable failure) {

    var cause = failure;
    while ((cause.getCause() != null) && (cause.getCause() != cause)) {
      cause = cause.getCause();
    }
    return cause.getMessage();

  }

}
