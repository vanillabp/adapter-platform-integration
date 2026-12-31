package io.vanillabp.integration.runtime.test.config;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrowsExactly;

import java.util.Map;

import org.eclipse.microprofile.config.spi.ConfigSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import io.smallrye.config.EnvConfigSource;
import io.smallrye.config.PropertiesConfigSource;
import io.smallrye.config.SmallRyeConfig;
import io.smallrye.config.SmallRyeConfigBuilder;
import io.smallrye.config.source.yaml.YamlConfigSource;
import io.vanillabp.integration.runtime.config.QuarkusMigrationAdapterProperties;
import io.vanillabp.integration.runtime.config.TimesWrittenAsIsoDurations;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * SmallRye drops an empty value, so the mapping cannot tell it from a key which is not written.
 * The check asks the configuration for the value as it was written, and refuses an empty time
 * in the words of Spring Boot. This test shows what SmallRye lets the check see: an empty value
 * in a properties file, in an environment variable and in YAML as <code>""</code>, at a key with
 * a default of the core and at a key without one.
 */
@ExtendWith(SuppressOutputExtension.class)
public class QuarkusEmptyTimesAreRefusedTest {

  private static final String INTRODUCTION = """
      A key which holds a time takes an ISO-8601 duration only, such as 'PT10S', 'PT5M' or 'P7D'. \
      Spring Boot and Quarkus read the other forms differently, so VanillaBP reads none of them. \
      Change these values:
      """
      + "  ";

  @Test
  @DisplayName("An empty time in a properties file ends the start and names the default")
  public void anEmptyTimeInAPropertiesFileIsRefused() {

    final var refusal = refusalOf(new PropertiesConfigSource(Map.of(
        "vanillabp.outbox.poll-interval", "",
        "vanillabp.outbox.retention", " ",
        "vanillabp.metrics.gauge-cache", "",
        "vanillabp.idempotency.retention", "",
        "vanillabp.idempotency.task-retention", "",
        "vanillabp.delivery.workflow-start-retention", "",
        "vanillabp.workflow-modules.loans.message-time-to-live", "",
        "vanillabp.workflow-modules.loans.workflows.LoanApproval.tasks.sign.delivery.max-task-age",
        ""), "application.properties", 250));

    assertEquals(
        INTRODUCTION + """
            'vanillabp.delivery.workflow-start-retention' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key to keep the default 'P30D'.
              'vanillabp.idempotency.retention' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key to keep the default 'P1D'.
              'vanillabp.idempotency.task-retention' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key to keep the default 'P30D'.
              'vanillabp.metrics.gauge-cache' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key to keep the default 'PT10S'.
              'vanillabp.outbox.poll-interval' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key to keep the default 'PT10S'.
              'vanillabp.outbox.retention' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key to keep the default 'P7D'.
              'vanillabp.workflow-modules.loans.message-time-to-live' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key.
              'vanillabp.workflow-modules.loans.workflows.LoanApproval.tasks.sign.delivery.max-task-age' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key.""",
        refusal.getMessage());

  }

  @Test
  @DisplayName("An empty environment variable for a time ends the start")
  public void anEmptyEnvironmentVariableIsRefused() {

    final var refusal = refusalOf(
        new PropertiesConfigSource(Map.of(
            "vanillabp.workflow-modules.loans.message-time-to-live", "PT1M"), "application.properties", 250),
        new EnvConfigSource(Map.of(
            "VANILLABP_WORKFLOW_ADAPTER_CACHE_TIME_TO_LIVE", "",
            "VANILLABP_WORKFLOW_MODULES_LOANS_MESSAGE_TIME_TO_LIVE", ""), 300));

    assertEquals(
        INTRODUCTION + """
            'vanillabp.workflow-adapter-cache.time-to-live' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key to keep the default 'PT1H'.
              'vanillabp.workflow-modules.loans.message-time-to-live' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key.""",
        refusal.getMessage());

  }

  @Test
  @DisplayName("An empty text in YAML ends the start, a key without a value counts as not written")
  public void anEmptyTextInYamlIsRefused() {

    final var refusal = refusalOf(new YamlConfigSource("application.yaml", """
        vanillabp:
          outbox:
            max-attempt-frequency: ""
            attempt-frequency:
          workflow-adapter-cache:
            ended-time-to-live: ''
        """, 255));

    assertEquals(
        INTRODUCTION + """
            'vanillabp.outbox.max-attempt-frequency' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key to keep the default 'PT5M'.
              'vanillabp.workflow-adapter-cache.ended-time-to-live' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key to keep the default 'PT5M'.""",
        refusal.getMessage());

  }

  @Test
  @DisplayName("Without any time written, nothing is refused")
  public void nothingWrittenIsNotRefused() {

    final var config = configOf(new PropertiesConfigSource(Map.of(
        "vanillabp.workflow-modules.loans.message-time-to-live", "PT1M"), "application.properties", 250));

    assertDoesNotThrow(() -> TimesWrittenAsIsoDurations.check(config
        .getConfigMapping(QuarkusMigrationAdapterProperties.class), config));

  }

  private static IllegalStateException refusalOf(
      final ConfigSource... sources) {

    final var config = configOf(sources);
    return assertThrowsExactly(IllegalStateException.class, () -> TimesWrittenAsIsoDurations.check(config
        .getConfigMapping(QuarkusMigrationAdapterProperties.class), config));

  }

  private static SmallRyeConfig configOf(
      final ConfigSource... sources) {

    return new SmallRyeConfigBuilder()
        .withSources(sources)
        .withMapping(QuarkusMigrationAdapterProperties.class)
        .build();

  }

}
