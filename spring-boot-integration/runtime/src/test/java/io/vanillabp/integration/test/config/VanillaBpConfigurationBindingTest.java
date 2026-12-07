package io.vanillabp.integration.test.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;

import io.vanillabp.integration.adapter.AdapterConfigurationBase;
import io.vanillabp.integration.adapter.migration.config.AdapterProperties;
import io.vanillabp.integration.adapter.migration.config.DeploymentFailurePolicy;
import io.vanillabp.integration.adapter.migration.config.MigrationAdapterProperties;
import io.vanillabp.integration.processservice.SpringBootMigrationAdapterAutoConfiguration;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.integration.workflowmodule.WorkflowModule;
import io.vanillabp.integration.workflowmodule.WorkflowModules;
import lombok.Getter;
import lombok.Setter;

/**
 * Tests how the user-facing <code>vanillabp.*</code> tree binds directly onto the core model
 * ({@link MigrationAdapterProperties}). The tree is modeled exactly once, in the core. The
 * test also covers the Spring-specific parts which stay in the platform:
 * <ul>
 * <li>the "adapters found in classpath" check,</li>
 * <li>the case-insensitive conversion of <code>deployment-failure</code> into its enum, with a
 * guiding failure,</li>
 * <li>the check for environment variables which bind to the wrong place, and</li>
 * <li>an overlay class of an adapter, bound to the same <code>vanillabp</code> prefix next to
 * the core model.</li>
 * </ul>
 */
@ExtendWith(SuppressOutputExtension.class)
public class VanillaBpConfigurationBindingTest {

  private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
      .withUserConfiguration(ClasspathFactsConfiguration.class)
      .withConfiguration(
          AutoConfigurations.of(SpringBootMigrationAdapterAutoConfiguration.class));

  /**
   * Provides the classpath facts (workflow modules, adapters found). Usually a scan finds
   * them. The binding under test does not depend on the scan.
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

  /**
   * An overlay of the shared <code>vanillabp.*</code> tree, owned by an adapter. It holds
   * adapter-specific keys which the core model does not know. BPMS adapters use this overlay
   * pattern for their connection settings, and this class shows its reference shape.
   */
  @Getter
  @Setter
  @ConfigurationProperties(MigrationAdapterProperties.PREFIX)
  static class TestAdapterOverlayProperties {

    private Map<String, TestAdapterConfig> adapters = Map.of();

    @Getter
    @Setter
    static class TestAdapterConfig {

      private String restAddress;

      private Duration jobTimeout;

    }

  }

  @Configuration
  @EnableConfigurationProperties(TestAdapterOverlayProperties.class)
  static class OverlayConfiguration {
  }

  @Test
  @DisplayName("The user-facing vanillabp.* tree binds directly onto the core model")
  public void bindsUserFacingTreeOntoCoreModel() {

    contextRunner
        .withPropertyValues(
            "vanillabp.resources-location=classpath*:vanillabp-processes",
            "vanillabp.prioritized-adapters=test,test2",
            "vanillabp.adapters.test.type=dummy",
            "vanillabp.adapters.test.deployment-failure=warn",
            "vanillabp.adapters.test2.type=dummy",
            "vanillabp.workflow-modules.test-module.prioritized-adapters=test",
            "vanillabp.workflow-modules.test-module.adapters.test.resources-location=classpath:bpms-specific")
        .run(context -> {

          final var properties = context.getBean(MigrationAdapterProperties.class);

          assertEquals("classpath*:vanillabp-processes", properties.getResourcesLocation());
          assertEquals(List.of("test", "test2"), properties.getPrioritizedAdapters());
          assertEquals(
              Map.of(
                  "test", "dummy",
                  "test2", "dummy"),
              properties.adapterTypes());
          assertEquals(DeploymentFailurePolicy.WARN, properties.getDeploymentFailureFor("test"));
          assertEquals(DeploymentFailurePolicy.FAIL, properties.getDeploymentFailureFor("test2"));
          assertEquals(
              List.of("test"),
              properties.getPrioritizedAdaptersFor("test-module"));
          final var resourcesLocation = properties
              .getAdapterResourcesLocationsFor("test-module", "test")
              .getFirst();
          assertEquals("classpath:bpms-specific", resourcesLocation.location());
          assertFalse(resourcesLocation.vanillaBpBpmn());

        });

  }

  @Test
  @DisplayName("A single configured adapter defaults vanillabp.prioritized-adapters (core normalize)")
  public void singleAdapterDefaultsPrioritizedAdapters() {

    contextRunner
        .withPropertyValues(
            "vanillabp.resources-location=classpath*:vanillabp-processes",
            "vanillabp.adapters.test.type=dummy",
            "vanillabp.workflow-modules.test-module.prioritized-adapters=test")
        .run(context -> {

          final var properties = context.getBean(MigrationAdapterProperties.class);
          assertEquals(List.of("test"), properties.getPrioritizedAdapters());

        });

  }

  @Test
  @DisplayName("Missing adapters in the classpath fail with the Spring-specific guiding message")
  public void noAdaptersInClasspathIsRejected() {

    new ApplicationContextRunner()
        .withUserConfiguration(NoAdaptersConfiguration.class)
        .withConfiguration(
            AutoConfigurations.of(SpringBootMigrationAdapterAutoConfiguration.class))
        .withPropertyValues("vanillabp.adapters.test.type=dummy")
        .run(context -> {

          assertNotNull(context.getStartupFailure());
          assertTrue(rootMessage(context.getStartupFailure())
              .contains("No VanillaBP BPMS adapter found in classpath!"));

        });

  }

  @Configuration
  static class NoAdaptersConfiguration {

    @Bean
    WorkflowModules workflowModules() {
      return new WorkflowModules(List.of(WorkflowModule
          .builder()
          .id("test-module")
          .sourceUri("file:/test")
          .build()));
    }

  }

  @Test
  @DisplayName("An invalid deployment-failure value fails naming the key and the allowed values")
  public void invalidDeploymentFailureIsRejected() {

    contextRunner
        .withPropertyValues(
            "vanillabp.resources-location=classpath*:vanillabp-processes",
            "vanillabp.adapters.test.type=dummy",
            "vanillabp.adapters.test.deployment-failure=sometimes")
        .run(context -> {

          assertNotNull(context.getStartupFailure());
          final var message = fullFailureText(context.getStartupFailure());
          assertTrue(message.contains("vanillabp.adapters.test.deployment-failure"));
          assertTrue(message.contains("must be one of 'fail' or 'warn'"));

        });

  }

  @Test
  @DisplayName("Workflow-level configuration binds and is resolved (formerly rejected)")
  public void workflowLevelConfigurationIsAccepted() {

    // regression for the former "not yet supported" rejection
    contextRunner
        .withPropertyValues(
            "vanillabp.resources-location=classpath*:vanillabp-processes",
            "vanillabp.prioritized-adapters=test,test2",
            "vanillabp.adapters.test.type=dummy",
            "vanillabp.adapters.test2.type=dummy",
            "vanillabp.workflow-modules.test-module.prioritized-adapters=test,test2",
            "vanillabp.workflow-modules.test-module.workflows.MyProcess.prioritized-adapters=test2,test",
            "vanillabp.workflow-modules.test-module.workflows.MyProcess.adapters.test2.deduplicate-deliveries=false")
        .run(context -> {

          assertNotNull(context.getBean(MigrationAdapterProperties.class));
          final var properties = context.getBean(MigrationAdapterProperties.class);

          // the workflow-level prioritized-adapters override wins for MyProcess...
          assertEquals(
              List.of("test2", "test"),
              properties.getPrioritizedAdaptersFor("test-module", "MyProcess"));
          // ...while other workflows use the module-level list
          assertEquals(
              List.of("test", "test2"),
              properties.getPrioritizedAdaptersFor("test-module", "OtherProcess"));

          // adapter-scoped keys bind at the workflow level and resolve most-specific-wins
          assertEquals(
              Boolean.FALSE,
              properties.resolveForAdapter(
                  "test-module",
                  "MyProcess",
                  null,
                  "test2",
                  AdapterProperties::getDeduplicateDeliveries));

        });

  }

  @Test
  @DisplayName("The review of a workflow's concurrent branches binds at the workflow, and only there")
  public void reviewedConcurrentBranchesBindAtTheWorkflow() {

    contextRunner
        .withPropertyValues(
            "vanillabp.resources-location=classpath*:vanillabp-processes",
            "vanillabp.adapters.test.type=dummy",
            "vanillabp.workflow-modules.test-module.workflows.MyProcess.concurrent-branches-reviewed=true")
        .run(context -> {

          final var properties = context.getBean(MigrationAdapterProperties.class);
          assertEquals(true, properties.concurrentBranchesReviewed("test-module", "MyProcess"));
          assertEquals(false, properties.concurrentBranchesReviewed("test-module", "OtherProcess"));

        });

  }

  @Test
  @DisplayName("A resources location below the workflow module ends the startup")
  public void aResourcesLocationBelowTheWorkflowModuleIsRejected() {

    contextRunner
        .withPropertyValues(
            "vanillabp.adapters.test.type=dummy",
            "vanillabp.workflow-modules.test-module.prioritized-adapters=test",
            "vanillabp.workflow-modules.test-module.adapters.test.resources-location=classpath:bpms-specific",
            "vanillabp.workflow-modules.test-module.workflows.MyProcess.adapters.test.resources-location=classpath:wf-specific")
        .run(context -> {

          assertNotNull(context.getStartupFailure());
          final var message = rootMessage(context.getStartupFailure());
          assertTrue(message.contains(
              "vanillabp.workflow-modules.test-module.workflows.MyProcess.adapters.test.resources-location"));
          assertTrue(message.contains(
              "vanillabp.workflow-modules.<workflow-module>.adapters.<adapter>.resources-location"));

        });

  }

  @Test
  @DisplayName("An environment variable overriding a configured id is accepted")
  public void environmentVariableOverridingConfiguredIdIsAccepted() {

    // the check for misbound keys sees the raw key, shaped like an environment variable, the
    // same way as a variable of the systemEnvironment property source
    contextRunner
        .withPropertyValues(
            "vanillabp.resources-location=classpath*:vanillabp-processes",
            "vanillabp.adapters.test.type=dummy",
            "vanillabp.workflow-modules.test-module.prioritized-adapters=test",
            "VANILLABP_ADAPTERS_TEST_DEPLOYMENT_FAILURE=warn")
        .run(context -> assertNotNull(context.getBean(MigrationAdapterProperties.class)));

  }

  @Test
  @DisplayName("An environment variable introducing an unknown adapter id fails with a guiding message")
  public void environmentVariableIntroducingUnknownIdIsRejected() {

    contextRunner
        .withPropertyValues(
            "vanillabp.resources-location=classpath*:vanillabp-processes",
            "vanillabp.adapters.test.type=dummy",
            "vanillabp.workflow-modules.test-module.prioritized-adapters=test",
            "VANILLABP_ADAPTERS_C8_CLOUD_TYPE=dummy")
        .run(context -> {

          assertNotNull(context.getStartupFailure());
          final var message = rootMessage(context.getStartupFailure());
          assertTrue(message.contains("VANILLABP_ADAPTERS_C8_CLOUD_TYPE"));
          assertTrue(message.contains("'test'"));
          assertTrue(message.contains("cannot introduce a new adapter or workflow module"));

        });

  }

  @Test
  @DisplayName("A setting about a whole process binds at a task and ends the startup there")
  public void aSettingOfAWholeProcessIsBoundAtATaskAndRefused() {

    contextRunner
        .withPropertyValues(
            "vanillabp.adapters.test.type=dummy",
            "vanillabp.workflow-modules.test-module.prioritized-adapters=test",
            "vanillabp.workflow-modules.test-module.workflows.MyProcess.tasks.scoreApplicant"
                + ".adapters.test.name-clash-avoidance=use-prefix",
            "vanillabp.workflow-modules.test-module.workflows.MyProcess.tasks.scoreApplicant"
                + ".adapters.test.prefix-task-definitions-per-process=false",
            "vanillabp.workflow-modules.test-module.workflows.MyProcess.tasks.scoreApplicant"
                + ".adapters.test.outfaded-versions=<4",
            "vanillabp.workflow-modules.test-module.workflows.MyProcess.tasks.scoreApplicant"
                + ".adapters.test.outfaded-versions-in-use=fail")
        .run(context -> {

          assertNotNull(context.getStartupFailure());
          // the binder really wrote all four keys into the task's adapter section. That is
          // why the message names all four
          assertEquals(
              """
                  A setting about a whole BPMN process is read at the workflow, at the workflow module and at the adapter, but it is configured at:
                    vanillabp.workflow-modules.test-module.workflows.MyProcess.tasks.scoreApplicant.adapters.test.name-clash-avoidance
                    vanillabp.workflow-modules.test-module.workflows.MyProcess.tasks.scoreApplicant.adapters.test.outfaded-versions
                    vanillabp.workflow-modules.test-module.workflows.MyProcess.tasks.scoreApplicant.adapters.test.outfaded-versions-in-use
                    vanillabp.workflow-modules.test-module.workflows.MyProcess.tasks.scoreApplicant.adapters.test.prefix-task-definitions-per-process
                  Move each of them to the workflow, to its workflow module or to the adapter:
                    vanillabp.workflow-modules.<workflow-module>.workflows.<bpmn-process-id>.adapters.<adapter>.<setting>
                    vanillabp.workflow-modules.<workflow-module>.adapters.<adapter>.<setting>
                    vanillabp.adapters.<adapter>.<setting>
                  VanillaBP scopes the identifiers of a whole process at once, and a version belongs to a process as well, so neither is ever asked for a single task.""",
              rootMessage(context.getStartupFailure()));

        });

  }

  @Test
  @DisplayName("The line a message hands over for a job type with a colon binds as it is printed")
  public void theProtectedLineOfImplementedExternallyBinds() {

    // for a name with a dot or a colon, the message prints one line per platform. A developer
    // pastes the Spring Boot line into a properties file. So the test reads it the way a
    // properties file does
    final var printed = io.vanillabp.integration.adapter.spi.workflowtask.ImplementedExternally
        .propertyLine("test-module", "MyProcess", "io.camunda:http-json:1");
    final var springBootLine = printed
        .lines()
        .dropWhile(line -> !line.equals("# Spring Boot"))
        .skip(1)
        .findFirst()
        .orElseThrow();
    final var fromTheFile = new java.util.Properties();
    try {
      fromTheFile.load(new java.io.StringReader(springBootLine));
    } catch (final java.io.IOException e) {
      throw new IllegalStateException(e);
    }

    contextRunner
        .withPropertyValues(
            "vanillabp.resources-location=classpath*:vanillabp-processes",
            "vanillabp.adapters.test.type=dummy",
            "vanillabp.workflow-modules.test-module.workflows.MyProcess.tasks.Activity_Review.adapters.test.implemented-externally=true")
        .withInitializer(context -> context
            .getEnvironment()
            .getPropertySources()
            .addFirst(new org.springframework.core.env.PropertiesPropertySource("pasted", fromTheFile)))
        .run(context -> {

          final var properties = context.getBean(MigrationAdapterProperties.class);
          assertEquals(
              Boolean.TRUE,
              properties.implementedExternally("test-module", "MyProcess", List.of("io.camunda:http-json:1"), "test"),
              () -> "the key as printed: "
                  + springBootLine);
          assertEquals(
              Boolean.TRUE,
              properties.implementedExternally("test-module", "MyProcess", List.of("Activity_Review"), "test"));
          assertEquals(
              null,
              properties.implementedExternally("test-module", "MyProcess", List.of("Activity_Review"), "other"),
              "a line for one adapter says nothing about another one");

        });

  }

  @Test
  @DisplayName("The maximum age of an open task binds at all four levels")
  public void maxTaskAgeBindsAtEveryLevel() {

    contextRunner
        .withPropertyValues(
            "vanillabp.resources-location=classpath*:vanillabp-processes",
            "vanillabp.adapters.test.type=dummy",
            "vanillabp.workflow-modules.test-module.prioritized-adapters=test",
            "vanillabp.delivery.max-task-age=P10D",
            "vanillabp.workflow-modules.test-module.delivery.max-task-age=P20D",
            "vanillabp.workflow-modules.test-module.workflows.TestProcess.delivery.max-task-age=P30D",
            "vanillabp.workflow-modules.test-module.workflows.TestProcess.tasks.awaitSignature.delivery.max-task-age=P40D")
        .run(context -> {

          final var properties = context.getBean(MigrationAdapterProperties.class);
          assertEquals(Duration.ofDays(10), properties.maxTaskAge("other-module", null, null));
          assertEquals(Duration.ofDays(20), properties.maxTaskAge("test-module", "OtherProcess", null));
          assertEquals(Duration.ofDays(30), properties.maxTaskAge("test-module", "TestProcess", "otherTask"));
          assertEquals(
              Duration.ofDays(40),
              properties.maxTaskAge("test-module", "TestProcess", "awaitSignature"));

        });

  }

  @Test
  @DisplayName("The message time-to-live binds at its three levels without an adapter id, the message most specific")
  public void messageTimeToLiveBindsAtEveryLevel() {

    contextRunner
        .withPropertyValues(
            "vanillabp.resources-location=classpath*:vanillabp-processes",
            "vanillabp.adapters.test.type=dummy",
            "vanillabp.workflow-modules.test-module.prioritized-adapters=test",
            "vanillabp.workflow-modules.test-module.message-time-to-live=PT2M",
            "vanillabp.workflow-modules.test-module.workflows.TestProcess.message-time-to-live=PT3M",
            "vanillabp.workflow-modules.test-module.workflows.TestProcess.messages.ContractSigned.message-time-to-live=PT4M")
        .run(context -> {

          final var properties = context.getBean(MigrationAdapterProperties.class);
          assertNull(properties.messageTimeToLive("other-module", "P", "M"));
          assertEquals(Duration.ofMinutes(2), properties.messageTimeToLive("test-module", "OtherProcess", "M"));
          assertEquals(Duration.ofMinutes(3), properties.messageTimeToLive("test-module", "TestProcess", "M"));
          assertEquals(
              Duration.ofMinutes(4),
              properties.messageTimeToLive("test-module", "TestProcess", "ContractSigned"));

        });

  }

  @Test
  @DisplayName("A message time-to-live at a misplaced key binds and ends the startup, naming the key")
  public void aMisplacedMessageTimeToLiveIsBoundAndRefused() {

    for (final var key : List.of(
        "vanillabp.message-time-to-live",
        "vanillabp.adapters.test.message-time-to-live",
        "vanillabp.workflow-modules.test-module.adapters.test.message-time-to-live",
        "vanillabp.workflow-modules.test-module.workflows.TestProcess.adapters.test.message-time-to-live",
        "vanillabp.workflow-modules.test-module.workflows.TestProcess.tasks.sign.message-time-to-live",
        "vanillabp.workflow-modules.test-module.workflows.TestProcess.tasks.sign.adapters.test.message-time-to-live",
        "vanillabp.workflow-modules.test-module.workflows.TestProcess.messages.ContractSigned.adapters.test.message-time-to-live")) {
      contextRunner
          .withPropertyValues(
              "vanillabp.resources-location=classpath*:vanillabp-processes",
              "vanillabp.adapters.test.type=dummy",
              "vanillabp.workflow-modules.test-module.prioritized-adapters=test",
              key
                  + "=PT1M")
          .run(context -> {

            assertNotNull(context.getStartupFailure(), key);
            final var message = rootMessage(context.getStartupFailure());
            assertTrue(message.contains("\n  "
                + key
                + "\n"), message);
            assertTrue(message.contains("vanillabp.workflow-modules.<workflow-module>.message-time-to-live: PT10M"),
                message);

          });
    }

  }

  @Test
  @DisplayName("The settings of an extension bind at all four levels and merge key by key")
  public void extensionSettingsBindAtEveryLevel() {

    contextRunner
        .withPropertyValues(
            "vanillabp.resources-location=classpath*:vanillabp-processes",
            "vanillabp.adapters.test.type=dummy",
            "vanillabp.workflow-modules.test-module.prioritized-adapters=test",
            "vanillabp.extensions.cockpit.title=of the application",
            "vanillabp.extensions.cockpit.base-url=http://cockpit",
            "vanillabp.workflow-modules.test-module.extensions.cockpit.title=of the module",
            "vanillabp.workflow-modules.test-module.workflows.TestProcess.extensions.cockpit.title=of the workflow",
            "vanillabp.workflow-modules.test-module.workflows.TestProcess.tasks.awaitSignature.extensions.cockpit.title=of the task")
        .run(context -> {

          final var properties = context.getBean(MigrationAdapterProperties.class);
          assertEquals(
              "of the application",
              properties.resolveForExtension(null, null, null, "cockpit", "title"));
          assertEquals(
              "of the module",
              properties.resolveForExtension("test-module", "OtherProcess", null, "cockpit", "title"));
          assertEquals(
              "of the workflow",
              properties.resolveForExtension("test-module", "TestProcess", "otherTask", "cockpit", "title"));
          assertEquals(
              "of the task",
              properties.resolveForExtension("test-module", "TestProcess", "awaitSignature", "cockpit", "title"));
          // what the more specific levels say nothing about stays what the root says
          assertEquals(
              "http://cockpit",
              properties.resolveForExtension("test-module", "TestProcess", "awaitSignature", "cockpit", "base-url"));

        });

  }

  @Test
  @DisplayName("The settings of an extension bind at the adapter section of every level")
  public void extensionSettingsBindAtEveryAdapterSection() {

    contextRunner
        .withPropertyValues(
            "vanillabp.resources-location=classpath*:vanillabp-processes",
            "vanillabp.adapters.saas.type=dummy",
            "vanillabp.adapters.on-premise.type=dummy",
            "vanillabp.prioritized-adapters=saas,on-premise",
            "vanillabp.workflow-modules.test-module.prioritized-adapters=saas,on-premise",
            "vanillabp.extensions.cockpit.title=of the application",
            "vanillabp.adapters.saas.extensions.cockpit.title=of the application, on saas",
            "vanillabp.workflow-modules.test-module.adapters.saas.extensions.cockpit.title=of the module, on saas",
            "vanillabp.workflow-modules.test-module.workflows.TestProcess.adapters.saas.extensions.cockpit.title=of the workflow, on saas",
            "vanillabp.workflow-modules.test-module.workflows.TestProcess.tasks.awaitSignature.adapters.saas.extensions.cockpit.title=of the task, on saas")
        .run(context -> {

          final var properties = context.getBean(MigrationAdapterProperties.class);
          assertEquals(
              "of the application, on saas",
              properties.resolveForExtension(null, null, null, "saas", "cockpit", "title"));
          assertEquals(
              "of the module, on saas",
              properties.resolveForExtension("test-module", "OtherProcess", null, "saas", "cockpit", "title"));
          assertEquals(
              "of the workflow, on saas",
              properties
                  .resolveForExtension("test-module", "TestProcess", "otherTask", "saas", "cockpit", "title"));
          assertEquals(
              "of the task, on saas",
              properties
                  .resolveForExtension("test-module", "TestProcess", "awaitSignature", "saas", "cockpit", "title"));
          // the second adapter of the same type was told none of this
          assertEquals(
              "of the application",
              properties
                  .resolveForExtension(
                      "test-module",
                      "TestProcess",
                      "awaitSignature",
                      "on-premise",
                      "cockpit",
                      "title"));

        });

  }

  @Test
  @DisplayName("An adapter-owned overlay of the same prefix coexists with the platform binding")
  public void adapterOverlayCoexistsWithPlatformBinding() {

    contextRunner
        .withUserConfiguration(OverlayConfiguration.class)
        .withPropertyValues(
            "vanillabp.resources-location=classpath*:vanillabp-processes",
            "vanillabp.adapters.test.type=dummy",
            "vanillabp.adapters.test.deployment-failure=warn",
            "vanillabp.workflow-modules.test-module.prioritized-adapters=test",
            // adapter-specific keys which the core model does not know. They must not break
            // the platform binding, and they have to reach the overlay with their types
            "vanillabp.adapters.test.rest-address=http://localhost:26500",
            "vanillabp.adapters.test.job-timeout=PT5M")
        .run(context -> {

          final var properties = context.getBean(MigrationAdapterProperties.class);
          assertEquals(Map.of("test", "dummy"), properties.adapterTypes());
          assertEquals(DeploymentFailurePolicy.WARN, properties.getDeploymentFailureFor("test"));

          final var overlay = context.getBean(TestAdapterOverlayProperties.class);
          final var overlayAdapter = overlay.getAdapters().get("test");
          assertNotNull(overlayAdapter);
          assertEquals("http://localhost:26500", overlayAdapter.getRestAddress());
          assertEquals(Duration.ofMinutes(5), overlayAdapter.getJobTimeout());

        });

  }

  @Test
  @DisplayName("An adapter section consisting of nothing but the id configures that adapter")
  public void bareAdapterIdIsBoundAndDefaultsToItsType() {

    // 'withPropertyValues' cannot express a key WITHOUT children. So the test loads the YAML
    // as a property source. A real application uses exactly this shape. Quarkus' binding
    // drops this shape, see QuarkusMigrationAdapterTransformer.QUARKUS_EMPTY_SECTION_NOTE
    contextRunner
        .withInitializer(VanillaBpConfigurationBindingTest::loadBareAdapterIdYaml)
        .run(context -> {

          final var properties = context.getBean(MigrationAdapterProperties.class);

          // the type defaults to the adapter id ...
          assertEquals(Map.of("dummy", "dummy"), properties.adapterTypes());
          // ... and the single adapter configured is the prioritized one
          assertEquals(List.of("dummy"), properties.getPrioritizedAdapters());
          assertEquals(DeploymentFailurePolicy.FAIL, properties.getDeploymentFailureFor("dummy"));

        });

  }

  private static void loadBareAdapterIdYaml(
      final ConfigurableApplicationContext context) {

    try {
      new YamlPropertySourceLoader()
          .load("bare-adapter-id", new ClassPathResource("bare-adapter-id/vanillabp.yaml"))
          .forEach(propertySource -> context
              .getEnvironment()
              .getPropertySources()
              .addFirst(propertySource));
    } catch (Exception e) {
      throw new IllegalStateException("Could not load the test's YAML", e);
    }

  }

  private static String rootMessage(
      final Throwable throwable) {

    var cause = throwable;
    while (cause.getCause() != null) {
      cause = cause.getCause();
    }
    return cause.getMessage();

  }

  private static String fullFailureText(
      final Throwable throwable) {

    final var builder = new StringBuilder();
    for (var cause = throwable; cause != null; cause = cause.getCause()) {
      builder
          .append(cause.getMessage())
          .append('\n');
    }
    return builder.toString();

  }

}
