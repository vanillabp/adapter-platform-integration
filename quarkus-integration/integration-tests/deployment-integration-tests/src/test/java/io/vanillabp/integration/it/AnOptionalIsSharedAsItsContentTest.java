package io.vanillabp.integration.it;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;
import io.vanillabp.bpmsdouble.DummyTaskWiringSource;
import io.vanillabp.integration.adapter.spi.AggregateSyncMode;
import io.vanillabp.integration.adapter.spi.workflowtask.BpmnTaskSpec;
import io.vanillabp.integration.adapter.spi.workflowtask.WorkflowTaskInvoker;
import io.vanillabp.integration.spi.AggregatePersistenceAware;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.spi.service.BpmnProcess;
import io.vanillabp.spi.service.WorkflowService;
import io.vanillabp.spi.service.WorkflowTask;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * A getter which returns an <code>Optional</code> inside a shared value. The BPMS gets the
 * content, and nothing for an empty one, never the text <code>Optional[...]</code>. The core has
 * the cases, and this class starts an application.
 */
@ExtendWith(SuppressOutputExtension.class)
public class AnOptionalIsSharedAsItsContentTest {

  @RegisterExtension
  static final QuarkusExtensionTest extensionTest = new QuarkusExtensionTest()
      .withApplicationRoot(jar -> jar
          .addAsResource("optional-values/application.yaml", "application.yaml")
          .addAsResource(new StringAsset("not parsed by the dummy adapter"), "processes/dummy/ShippingProcess.bpmn")
          .addAsResource("workflow-module-descriptor/workflow-module", "META-INF/workflow-module"));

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

  @ApplicationScoped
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

  @Test
  @DisplayName("The BPMS gets the content of an Optional, and null for an empty one")
  public void theContentIsShared() {

    final var shared = tasks.syncedWorkflowAggregateValues("test-module", "ShippingProcess", "1",
        AggregateSyncMode.FULL);

    final var expected = new HashMap<String, Object>();
    expected.put("dueLater", "2027-03-04");
    expected.put("neverDue", null);
    expected.put("parcels", 3);
    assertEquals(expected, shared.get("order"));

  }

}
