package io.vanillabp.integration.test.adapter;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.vanillabp.bpmsdouble.springboot.DummyAdapterConfiguration;
import io.vanillabp.bpmsdouble.springboot.DummyAdapterProcessServiceConfiguration;
import io.vanillabp.integration.adapter.AdapterConfigurationBase;
import io.vanillabp.integration.adapter.spi.AdapterConfigurationKeys;
import io.vanillabp.integration.processservice.SpringBootMigrationAdapterAutoConfiguration;
import io.vanillabp.integration.test.TestPersistenceConfiguration;
import io.vanillabp.integration.test.TestPhaseTwoOutboxConfiguration;
import io.vanillabp.integration.test.TestTransactionRunnerConfiguration;
import io.vanillabp.integration.test.WorkflowModuleConfiguration;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.integration.workflowmodule.WorkflowModuleAutoConfiguration;
import lombok.Getter;
import lombok.Setter;

/**
 * Three adapter types run in one application: the BPMS double, an engine and a type derived from
 * that engine, which reads the same key. A key of one type below the id of another type ends the
 * start, also where a third type reads that key.
 */
@ExtendWith(SuppressOutputExtension.class)
public class AKeyBelowAnotherAdapterTypeEndsTheStartTest {

  private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
      .withUserConfiguration(
          WorkflowModuleConfiguration.class, TestPersistenceConfiguration.class,
          TestPhaseTwoOutboxConfiguration.class, TestTransactionRunnerConfiguration.class,
          EngineAndDerivedEngine.class)
      .withConfiguration(
          AutoConfigurations.of(
              DummyAdapterConfiguration.class, DummyAdapterProcessServiceConfiguration.class,
              WorkflowModuleAutoConfiguration.class,
              SpringBootMigrationAdapterAutoConfiguration.class))
      .withPropertyValues(
          "vanillabp.prioritized-adapters=double,e1,d1",
          "vanillabp.adapters.double.type=dummy",
          "vanillabp.adapters.e1.type=engine",
          "vanillabp.adapters.d1.type=derived",
          "vanillabp.workflow-modules.test-module.adapters.double.resources-location=classpath:nothing",
          "vanillabp.workflow-modules.test-module.adapters.e1.resources-location=classpath:nothing",
          "vanillabp.workflow-modules.test-module.adapters.d1.resources-location=classpath:nothing");

  /** The keys both engine types bind, below every adapter id. */
  @Getter
  @Setter
  @ConfigurationProperties("vanillabp")
  static class EngineOverlay {

    private Map<String, EngineKeys> adapters = Map.of();

  }

  /** What an engine reads in its own section. */
  @Getter
  @Setter
  static class EngineKeys {

    private JobExecutor jobExecutor;

  }

  /** A section below the adapter id. */
  @Getter
  @Setter
  static class JobExecutor {

    private Integer lockTime;

  }

  @Configuration
  @EnableConfigurationProperties(EngineOverlay.class)
  static class EngineAndDerivedEngine {

    @Bean
    static AdapterConfigurationBase engine() {

      return ofType("engine");

    }

    @Bean
    static AdapterConfigurationBase derived() {

      return ofType("derived");

    }

    @Bean
    static AdapterConfigurationKeys keysOfTheEngine() {

      return AdapterConfigurationKeys.of("engine", AdapterConfigurationKeys.atTheAdapter("job-executor.lock-time"));

    }

    @Bean
    static AdapterConfigurationKeys keysOfTheDerivedEngine() {

      return AdapterConfigurationKeys.of("derived", AdapterConfigurationKeys.atTheAdapter("job-executor.lock-time"));

    }

    private static AdapterConfigurationBase ofType(
        final String type) {

      return new AdapterConfigurationBase() {

        @Override
        public String getAdapterType() {

          return type;

        }

      };

    }

  }

  private static String failureOf(
      final AssertableApplicationContext context) {

    Assertions.assertNotNull(context.getStartupFailure(), "the start should end");
    return Stream
        .iterate(context.getStartupFailure(), cause -> cause != null, Throwable::getCause)
        .map(Throwable::getMessage)
        .reduce("", "%s\n%s"::formatted);

  }

  @Test
  @DisplayName("A key two engine types read ends the start below the id of the double")
  public void aKeyOfTheEnginesBelowTheDouble() {

    contextRunner
        .withPropertyValues("vanillabp.adapters.double.job-executor.lock-time=5")
        .run(context -> {
          final var message = failureOf(context);
          List
              .of(
                  "vanillabp.adapters.double.job-executor.lock-time (",
                  "Adapter 'double' has the type 'dummy', and that type does not read 'job-executor.lock-time' there.",
                  "At this level, only an adapter of type 'derived' or 'engine' reads it.",
                  "Write it below 'd1' or 'e1', or remove it.")
              .forEach(expected -> Assertions.assertTrue(message.contains(expected), message));
        });

  }

  @Test
  @DisplayName("A key of the double below the id of an engine ends the start, at a task as well")
  public void aKeyOfTheDoubleBelowAnEngine() {

    contextRunner
        .withPropertyValues(
            "vanillabp.workflow-modules.test-module.workflows.w.tasks.t.adapters.e1.test=5")
        .run(context -> {
          final var message = failureOf(context);
          Assertions.assertTrue(
              message.contains("Adapter 'e1' has the type 'engine', and that type does not read 'test' there."),
              message);
        });

  }

  @Test
  @DisplayName("Every key below the id of its own type starts")
  public void everyKeyAtItsPlace() {

    contextRunner
        .withPropertyValues(
            "vanillabp.adapters.double.test=1",
            "vanillabp.adapters.e1.job-executor.lock-time=5",
            "vanillabp.adapters.d1.job-executor.lock-time=5")
        .run(context -> Assertions.assertNull(context.getStartupFailure()));

  }

}
