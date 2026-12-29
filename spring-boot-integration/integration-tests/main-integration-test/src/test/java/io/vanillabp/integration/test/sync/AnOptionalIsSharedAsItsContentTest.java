package io.vanillabp.integration.test.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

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
import io.vanillabp.integration.adapter.spi.AggregateSyncMode;
import io.vanillabp.integration.adapter.spi.workflowtask.BpmnTaskSpec;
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
import io.vanillabp.spi.service.WorkflowService;
import io.vanillabp.spi.service.WorkflowTask;

/**
 * A getter which returns an <code>Optional</code> inside a shared value. The BPMS gets the
 * content, and nothing for an empty one, never the text <code>Optional[...]</code>. The core has
 * the cases, and this class starts an application.
 */
@ExtendWith(SuppressOutputExtension.class)
public class AnOptionalIsSharedAsItsContentTest {

  public static class Order {

    public Optional<LocalDate> getDueLater() {

      return Optional.of(LocalDate.parse("2027-03-04"));

    }

    public Optional<LocalDate> getNeverDue() {

      return Optional.empty();

    }

    public OptionalInt getParcels() {

      return OptionalInt.of(3);

    }

  }

  public record OrderAggregate(
                               String id) {

    public String getId() {

      return id;

    }

    public Order getOrder() {

      return new Order();

    }

  }

  @Service
  @WorkflowService(
      workflowAggregateClass = OrderAggregate.class,
      bpmnProcess = @BpmnProcess(bpmnProcessId = "ShippingProcess"))
  public static class OrderWorkflowService {

    @WorkflowTask(taskDefinition = "packItems")
    public void packItems(
        final OrderAggregate aggregate) {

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
                declared-aggregate-values:
                  - order.*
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

  @Test
  @DisplayName("The BPMS gets the content of an Optional, and null for an empty one")
  public void theContentIsShared() throws IOException {

    try (var testApp = buildTestApp(); var context = runTestApplication(testApp)) {

      final var shared = context.getBean(WorkflowTaskInvoker.class).syncedWorkflowAggregateValues("test-module",
          "ShippingProcess", "1", AggregateSyncMode.FULL);

      final var expected = new HashMap<String, Object>();
      expected.put("dueLater", "2027-03-04");
      expected.put("neverDue", null);
      expected.put("parcels", 3);
      assertEquals(expected, shared.get("order"));

    }

  }

}
