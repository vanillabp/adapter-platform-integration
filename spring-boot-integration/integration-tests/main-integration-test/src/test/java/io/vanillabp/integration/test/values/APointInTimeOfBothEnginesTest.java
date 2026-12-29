package io.vanillabp.integration.test.values;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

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
import io.vanillabp.integration.adapter.spi.workflowtask.TaskInvocationContext;
import io.vanillabp.integration.adapter.spi.workflowtask.WorkflowTaskInvoker;
import io.vanillabp.integration.processservice.SpringBootMigrationAdapterAutoConfiguration;
import io.vanillabp.integration.spi.AggregatePersistenceAware;
import io.vanillabp.integration.test.TestPersistenceConfiguration;
import io.vanillabp.integration.test.TestPhaseTwoOutboxConfiguration;
import io.vanillabp.integration.test.TestTransactionRunnerConfiguration;
import io.vanillabp.integration.test.WorkflowModuleConfiguration;
import io.vanillabp.integration.test.deployment.DeploymentTest;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.integration.test.utils.springboot.SpringBootTestApplication;
import io.vanillabp.integration.workflowmodule.WorkflowModuleAutoConfiguration;
import io.vanillabp.spi.service.BpmnProcess;
import io.vanillabp.spi.service.TaskParam;
import io.vanillabp.spi.service.WorkflowService;
import io.vanillabp.spi.service.WorkflowTask;

/**
 * One handler declares a point in time and serves the same model on two engines. Each engine
 * writes the value in a text of its own, as measured with <code>now()</code>. The handler gets a
 * point in time from both. The core has the cases, and this class starts an application.
 */
@ExtendWith(SuppressOutputExtension.class)
public class APointInTimeOfBothEnginesTest {

  /** What the handler got, in the order of the deliveries. */
  static final List<Instant> SEEN = new CopyOnWriteArrayList<>();

  public record OrderAggregate(
                               String id) {

    public String getId() {

      return id;

    }

  }

  @Service
  @WorkflowService(
      workflowAggregateClass = OrderAggregate.class,
      bpmnProcess = @BpmnProcess(bpmnProcessId = "ShippingProcess"))
  public static class OrderWorkflowService {

    @WorkflowTask(taskDefinition = "packItems")
    public void packItems(
        final OrderAggregate aggregate,
        @TaskParam("packedAt") final Instant packedAt) {

      SEEN.add(packedAt);

    }

  }

  /** Every id is one of an aggregate. */
  static class OrderPersistence implements AggregatePersistenceAware<OrderAggregate> {

    @Override
    public Class<OrderAggregate> getAggregateClass() {

      return OrderAggregate.class;

    }

    @Override
    public OrderAggregate save(
        final OrderAggregate aggregate) {

      return aggregate;

    }

    @Override
    public Object getAggregateId(
        final OrderAggregate aggregate) {

      return aggregate.id();

    }

    @Override
    public Class<?> getAggregateIdType() {

      return String.class;

    }

    @Override
    public String getAggregateIdName() {

      return "id";

    }

    @Override
    public OrderAggregate loadById(
        final Object aggregateId) {

      return new OrderAggregate(String.valueOf(aggregateId));

    }

  }

  @Configuration
  static class OrderConfiguration {

    @Bean
    AggregatePersistenceAware<OrderAggregate> orders() {

      return new OrderPersistence();

    }

    @Bean
    DummyTaskWiringSource tasks() {

      return (
          adapterId,
          workflowModuleId,
          bpmnProcessId) -> List.of(new BpmnTaskSpec("Activity_Pack", "packItems"));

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
            OrderConfiguration.class,
            OrderWorkflowService.class)
        .run();

  }

  /** The delivery of the task, with the text one engine writes for the moment. */
  private static TaskInvocationContext packedAt(
      final String text) {

    return new TaskInvocationContext() {

      @Override
      public String getTaskDefinition() {

        return "packItems";

      }

      @Override
      public String getWorkflowAggregateId() {

        return "1";

      }

      @Override
      public Object getTaskParameter(
          final String name) {

        return "packedAt".equals(name)
            ? text
            : null;

      }

    };

  }

  @Test
  @DisplayName("The text of each engine arrives as the same type of value")
  public void bothTextsArriveAsAPointInTime() throws IOException {

    try (var testApp = buildTestApp(); var context = runTestApplication(testApp)) {

      SEEN.clear();

      // ${now().toInstant().toString()} on Camunda 7
      context.getBean(WorkflowTaskInvoker.class).invokeWorkflowTask("test-module", "ShippingProcess",
          packedAt("2026-09-26T08:08:29.728Z"));
      // =string(now()) on Camunda 8
      context.getBean(WorkflowTaskInvoker.class).invokeWorkflowTask("test-module", "ShippingProcess",
          packedAt("2026-09-26T08:12:21.785@GMT"));

      assertEquals(
          List.of(Instant.parse("2026-09-26T08:08:29.728Z"), Instant.parse("2026-09-26T08:12:21.785Z")),
          SEEN);

    }

  }

}
