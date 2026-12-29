package io.vanillabp.integration.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collection;
import java.util.List;
import java.util.logging.Level;

import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;
import io.vanillabp.bpmsdouble.DummyTaskWiringSource;
import io.vanillabp.integration.adapter.spi.workflowtask.BpmnTaskSpec;
import io.vanillabp.integration.spi.AggregatePersistenceAware;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.spi.service.BpmnProcess;
import io.vanillabp.spi.service.MultiInstanceElement;
import io.vanillabp.spi.service.WorkflowService;
import io.vanillabp.spi.service.WorkflowTask;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import lombok.Getter;
import lombok.Setter;

/**
 * A method names a multi-instance element which its task does not run in. The application
 * starts, and the start says so. {@code AHandlerNamesAnElementItNeverRunsInTest} of the core
 * holds the cases, and the Spring Boot twin of this class boots the other platform.
 */
@ExtendWith(SuppressOutputExtension.class)
public class AHandlerNamesAnElementItNeverRunsInTest {

  @RegisterExtension
  static final QuarkusExtensionTest extensionTest = new QuarkusExtensionTest()
      .withApplicationRoot(jar -> jar
          .addAsResource("expressions/application.yaml", "application.yaml")
          .addClass(ShippingAggregate.class)
          .addClass(ShippingAggregatePersistence.class)
          .addClass(ShippingWorkflowService.class)
          .addClass(ShippingWiringSource.class)
          .addAsResource(new StringAsset("not parsed by the dummy adapter"), "processes/dummy/ShippingProcess.bpmn")
          .addAsResource("workflow-module-descriptor/workflow-module", "META-INF/workflow-module"))
      .setLogRecordPredicate(record -> record.getLevel().intValue() >= Level.WARNING.intValue())
      .assertLogRecords(records -> {
        final var messages = records
            .stream()
            .map(record -> record.getMessage() == null
                ? ""
                : String.format(record.getMessage(), record.getParameters()))
            .toList();
        final var reported = messages
            .stream()
            .filter(message -> message.contains("reads the item of multi-instance element"))
            .toList();
        assertEquals(1, reported.size(), "one box holding the finding: "
            + messages);
        final var box = reported.getFirst();
        assertTrue(box.contains("element 'Orders', but none of its tasks runs in"), box);
        assertTrue(box.contains("process 'ShippingProcess'"), box);
        assertTrue(box.contains("in 'Parcels'"), box);
      });

  @Inject
  ShippingWorkflowService workflowService;

  @Test
  @DisplayName("The application starts, and the finding is in the box of its start")
  public void theApplicationStarts() {

    // the finding is asserted on the log records of the start, above
    assertTrue(workflowService != null, "the application booted");

  }

  @Getter
  @Setter
  public static class ShippingAggregate {

    private String id;

  }

  @ApplicationScoped
  public static class ShippingAggregatePersistence implements AggregatePersistenceAware<ShippingAggregate> {

    @Override
    public Class<ShippingAggregate> getAggregateClass() {
      return ShippingAggregate.class;
    }

    @Override
    public ShippingAggregate save(
        final ShippingAggregate aggregate) {
      return aggregate;
    }

    @Override
    public Object getAggregateId(
        final ShippingAggregate aggregate) {
      return aggregate.getId();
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
    public ShippingAggregate loadById(
        final Object aggregateId) {
      return null;
    }

  }

  @ApplicationScoped
  @WorkflowService(
      workflowAggregateClass = ShippingAggregate.class,
      bpmnProcess = @BpmnProcess(bpmnProcessId = "ShippingProcess"))
  public static class ShippingWorkflowService {

    @WorkflowTask(taskDefinition = "packItems")
    public void packItems(
        final ShippingAggregate aggregate,
        @MultiInstanceElement("Parcels") final String parcel,
        @MultiInstanceElement("Orders") final String order) {

    }

  }

  /**
   * What the adapter reads from the model: one task, which runs in the element 'Parcels'.
   */
  @ApplicationScoped
  public static class ShippingWiringSource implements DummyTaskWiringSource {

    @Override
    public Collection<BpmnTaskSpec> tasksOf(
        final String adapterId,
        final String workflowModuleId,
        final String bpmnProcessId) {

      return List
          .of(new BpmnTaskSpec("Activity_Pack", "packItems").withMultiInstanceElements(List.of("Parcels")));

    }

  }

}
