package io.vanillabp.integration.it;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;
import io.vanillabp.bpmsdouble.DummyTaskWiringSource;
import io.vanillabp.integration.adapter.spi.workflowtask.BpmnTaskSpec;
import io.vanillabp.integration.adapter.spi.workflowtask.TaskInvocationContext;
import io.vanillabp.integration.adapter.spi.workflowtask.WorkflowTaskInvoker;
import io.vanillabp.integration.spi.AggregatePersistenceAware;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.spi.service.BpmnProcess;
import io.vanillabp.spi.service.TaskParam;
import io.vanillabp.spi.service.WorkflowService;
import io.vanillabp.spi.service.WorkflowTask;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * One handler declares a point in time and serves the same model on two engines. Each engine
 * writes the value in a text of its own, as measured with <code>now()</code>. The handler gets a
 * point in time from both. The core has the cases, and this class starts an application.
 */
@ExtendWith(SuppressOutputExtension.class)
public class APointInTimeOfBothEnginesTest {

  @RegisterExtension
  static final QuarkusExtensionTest extensionTest = new QuarkusExtensionTest()
      .withApplicationRoot(jar -> jar
          .addAsResource("expressions/application.yaml", "application.yaml")
          .addAsResource(new StringAsset("not parsed by the dummy adapter"), "processes/dummy/ShippingProcess.bpmn")
          .addAsResource("workflow-module-descriptor/workflow-module", "META-INF/workflow-module"));

  /** What the handler got, in the order of the deliveries. */
  static final List<Instant> SEEN = new CopyOnWriteArrayList<>();

  public record OrderAggregate(
                               String id) {

    public String getId() {

      return id;

    }

  }

  @ApplicationScoped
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
  @ApplicationScoped
  public static class OrderPersistence implements AggregatePersistenceAware<OrderAggregate> {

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

  @ApplicationScoped
  public static class Tasks implements DummyTaskWiringSource {

    @Override
    public List<BpmnTaskSpec> tasksOf(
        final String adapterId,
        final String workflowModuleId,
        final String bpmnProcessId) {

      return List.of(new BpmnTaskSpec("Activity_Pack", "packItems"));

    }

  }

  @Inject
  WorkflowTaskInvoker tasks;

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
  public void bothTextsArriveAsAPointInTime() {

    SEEN.clear();

    // ${now().toInstant().toString()} on Camunda 7
    tasks.invokeWorkflowTask("test-module", "ShippingProcess", packedAt("2026-09-26T08:08:29.728Z"));
    // =string(now()) on Camunda 8
    tasks.invokeWorkflowTask("test-module", "ShippingProcess", packedAt("2026-09-26T08:12:21.785@GMT"));

    assertEquals(
        List.of(Instant.parse("2026-09-26T08:08:29.728Z"), Instant.parse("2026-09-26T08:12:21.785Z")),
        SEEN);

  }

}
