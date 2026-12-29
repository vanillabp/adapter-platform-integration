package io.vanillabp.integration.test.multiinstance;

import java.io.IOException;
import java.util.List;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Service;

import io.vanillabp.bpmsdouble.DummyTaskWiringSource;
import io.vanillabp.bpmsdouble.springboot.DummyAdapterConfiguration;
import io.vanillabp.bpmsdouble.springboot.DummyAdapterProcessServiceConfiguration;
import io.vanillabp.integration.adapter.spi.workflowtask.BpmnTaskSpec;
import io.vanillabp.integration.processservice.SpringBootMigrationAdapterAutoConfiguration;
import io.vanillabp.integration.test.TestPersistenceConfiguration;
import io.vanillabp.integration.test.TestPhaseTwoOutboxConfiguration;
import io.vanillabp.integration.test.TestTransactionRunnerConfiguration;
import io.vanillabp.integration.test.WorkflowModuleConfiguration;
import io.vanillabp.integration.test.deployment.DeploymentTest;
import io.vanillabp.integration.test.utils.CapturedOutput;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.integration.test.utils.springboot.SpringBootTestApplication;
import io.vanillabp.integration.workflowmodule.WorkflowModuleAutoConfiguration;
import io.vanillabp.spi.service.BpmnProcess;
import io.vanillabp.spi.service.MultiInstanceElement;
import io.vanillabp.spi.service.WorkflowService;
import io.vanillabp.spi.service.WorkflowTask;
import lombok.Getter;

/**
 * A method names a multi-instance element which its task does not run in. The application
 * starts, and the start says so. The adapter reports the chain of the task it wires, and the
 * core compares. {@code AHandlerNamesAnElementItNeverRunsInTest} of the core holds the cases, and
 * the twin of this class in the Quarkus deployment tests boots the other platform.
 */
@ExtendWith(SuppressOutputExtension.class)
public class AHandlerNamesAnElementItNeverRunsInTest {

  private static final String PROCESS = "ShippingProcess";

  /** What the adapter reads from the model: one task, which runs in the element 'Parcels'. */
  @Configuration
  static class ShippingWiringConfiguration {

    @Bean
    DummyTaskWiringSource shippingWiringSource() {

      return (
          adapterId,
          workflowModuleId,
          bpmnProcessId) -> List
              .of(new BpmnTaskSpec("Activity_Pack", "packItems").withMultiInstanceElements(List.of("Parcels")));

    }

  }

  @Getter
  public static class ShippingAggregate {

    private String id;

  }

  @Service
  @WorkflowService(
      workflowAggregateClass = ShippingAggregate.class,
      bpmnProcess = @BpmnProcess(bpmnProcessId = PROCESS))
  public static class ShippingWorkflowService {

    @WorkflowTask(taskDefinition = "packItems")
    public void packItems(
        final ShippingAggregate aggregate,
        @MultiInstanceElement("Parcels") final String parcel,
        @MultiInstanceElement("Orders") final String order) {

    }

  }

  private static final String APPLICATION_YAML = """
      vanillabp:
        prioritized-adapters:
          - test
        adapters:
          test:
            type: dummy
        workflow-modules:
          test-module:
            adapters:
              test:
                resources-location: classpath*:test-module/processes/expressions
            workflows:
              ShippingProcess:
                allow-full-sync-with-bpms: true
      """;

  private SpringBootTestApplication buildTestApp() throws IOException {

    return SpringBootTestApplication
        .builder()
        .addResource("META-INF/workflow-module")
        .addResource("application.yaml", APPLICATION_YAML)
        .addResource("test-module/processes/expressions/ShippingProcess.bpmn")
        .hideResource("META-INF/workflow-module")
        .hideResource("application.yaml")
        .build();

  }

  private ConfigurableApplicationContext runTestApplication(
      final SpringBootTestApplication testApp) {

    return testApp
        .applicationBuilder(
            DummyAdapterConfiguration.class,
            DummyAdapterProcessServiceConfiguration.class,
            WorkflowModuleAutoConfiguration.class,
            SpringBootMigrationAdapterAutoConfiguration.class,
            TestPersistenceConfiguration.class,
            TestPhaseTwoOutboxConfiguration.class,
            TestTransactionRunnerConfiguration.class,
            WorkflowModuleConfiguration.class,
            DeploymentTest.TestConfig.class,
            ShippingWiringConfiguration.class,
            ShippingWorkflowService.class)
        .run();

  }

  @Test
  @DisplayName("The start names the element the task never runs in, and goes on")
  public void theElementIsNamed(
      final CapturedOutput output) throws IOException {

    try (var testApp = buildTestApp(); var context = runTestApplication(testApp)) {

      final var captured = output.getAll();
      Assertions.assertTrue(
          captured.contains("reads the item of multi-instance element 'Orders', but none of its tasks runs in"),
          captured);
      Assertions.assertTrue(captured.contains("process 'ShippingProcess'"), captured);
      Assertions.assertTrue(captured.contains("in 'Parcels'"), captured);

    }

  }

}
