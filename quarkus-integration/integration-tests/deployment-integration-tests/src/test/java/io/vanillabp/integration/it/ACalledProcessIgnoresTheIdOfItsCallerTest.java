package io.vanillabp.integration.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;
import io.vanillabp.bpmsdouble.DummyTaskWiringSource;
import io.vanillabp.integration.adapter.spi.workflowstart.BpmsInitiatedStartContext;
import io.vanillabp.integration.adapter.spi.workflowstart.BpmsInitiatedStartInvoker;
import io.vanillabp.integration.adapter.spi.workflowtask.BpmnTaskSpec;
import io.vanillabp.integration.adapter.spi.workflowtask.DeliveryOfAnUnknownWorkflowException;
import io.vanillabp.integration.adapter.spi.workflowtask.TaskInvocationContext;
import io.vanillabp.integration.adapter.spi.workflowtask.WorkflowTaskInvoker;
import io.vanillabp.integration.spi.AggregatePersistenceAware;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.spi.service.BpmnProcess;
import io.vanillabp.spi.service.BpmsStartTrigger;
import io.vanillabp.spi.service.WorkflowService;
import io.vanillabp.spi.service.WorkflowStartedByBpms;
import io.vanillabp.spi.service.WorkflowTask;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * A process with a workflow aggregate of its own is called by a call activity which hands over
 * every variable, in both directions. Going down, the caller's id reaches the called process, and
 * the core ignores it. Going up, the id of the called workflow replaces the one of the caller. The
 * core cannot undo that, but the refusal of the caller's next task says what happened.
 * <p>
 * Both aggregates name their id attribute <code>id</code>, as most aggregates do. The BPMS double
 * reports what a BPMS reports which keeps the id in a variable.
 */
@ExtendWith(SuppressOutputExtension.class)
public class ACalledProcessIgnoresTheIdOfItsCallerTest {

  private static final String MODULE = "test-module";

  private static final String CALLER = "OwnAggregateCaller";

  private static final String CALLED = "OwnAggregateCalled";

  @RegisterExtension
  static final QuarkusExtensionTest extensionTest = new QuarkusExtensionTest()
      .withApplicationRoot(jar -> jar
          .addAsResource(new StringAsset("""
              vanillabp:
                adapters:
                  test:
                    type: dummy
                workflow-modules:
                  test-module:
                    adapters:
                      test:
                        resources-location: classpath:processes/dummy
              quarkus:
                datasource:
                  db-kind: h2
                  jdbc:
                    url: jdbc:h2:mem:own-aggregate-call;DB_CLOSE_DELAY=-1
              """), "application.yaml")
          .addAsResource(new StringAsset("not parsed by the dummy adapter"), "processes/dummy/OwnAggregateCaller.bpmn")
          .addAsResource(new StringAsset("not parsed by the dummy adapter"), "processes/dummy/OwnAggregateCalled.bpmn")
          .addAsResource("workflow-module-descriptor/workflow-module", "META-INF/workflow-module"));

  /** What both persistences store, by id. */
  static final Map<Object, Object> PERSISTENCE = new ConcurrentHashMap<>();

  public record CallerAggregate(
                                String id) {
  }

  public record CalledAggregate(
                                String id) {
  }

  /** Keeps the aggregates of one class in the shared map. */
  public static class InMemory<A> implements AggregatePersistenceAware<A> {

    private final Class<A> aggregateClass;

    private final Function<A, String> idOf;

    InMemory(
        final Class<A> aggregateClass,
        final Function<A, String> idOf) {

      this.aggregateClass = aggregateClass;
      this.idOf = idOf;

    }

    @Override
    public Class<A> getAggregateClass() {

      return aggregateClass;

    }

    @Override
    public A save(
        final A aggregate) {

      PERSISTENCE.put(idOf.apply(aggregate), aggregate);
      return aggregate;

    }

    @Override
    public Object getAggregateId(
        final A aggregate) {

      return idOf.apply(aggregate);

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
    public A loadById(
        final Object aggregateId) {

      final var found = PERSISTENCE.get(aggregateId);
      return aggregateClass.isInstance(found)
          ? aggregateClass.cast(found)
          : null;

    }

  }

  @ApplicationScoped
  @WorkflowService(
      workflowAggregateClass = CallerAggregate.class,
      bpmnProcess = @BpmnProcess(bpmnProcessId = CALLER))
  public static class CallerWorkflowService {

    @WorkflowTask(taskDefinition = "afterTheCall")
    public void afterTheCall(
        final CallerAggregate aggregate) {

    }

  }

  @ApplicationScoped
  @WorkflowService(
      workflowAggregateClass = CalledAggregate.class,
      bpmnProcess = @BpmnProcess(bpmnProcessId = CALLED))
  public static class CalledWorkflowService {

    @WorkflowStartedByBpms
    public CalledAggregate build() {

      return new CalledAggregate("called-1");

    }

  }

  @ApplicationScoped
  public static class Callers extends InMemory<CallerAggregate> implements AggregatePersistenceAware<CallerAggregate> {

    public Callers() {

      super(CallerAggregate.class, CallerAggregate::id);

    }

  }

  @ApplicationScoped
  public static class CalledOnes extends InMemory<CalledAggregate> implements AggregatePersistenceAware<CalledAggregate> {

    public CalledOnes() {

      super(CalledAggregate.class, CalledAggregate::id);

    }

  }

  @ApplicationScoped
  public static class Tasks implements DummyTaskWiringSource {

    @Override
    public List<BpmnTaskSpec> tasksOf(
        final String adapterId,
        final String workflowModuleId,
        final String bpmnProcessId) {

      return CALLER.equals(bpmnProcessId)
          ? List.of(new BpmnTaskSpec("Activity_After", "afterTheCall"))
          : List.of();

    }

  }

  @Inject
  BpmsInitiatedStartInvoker starts;

  @Inject
  WorkflowTaskInvoker tasks;

  /** The start of the called process, as a BPMS reports it which keeps the id in a variable. */
  private static BpmsInitiatedStartContext calledBy(
      final String idOfTheCaller) {

    return new BpmsInitiatedStartContext() {

      @Override
      public String getStartEventId() {

        return "StartEvent_Called";

      }

      @Override
      public BpmsStartTrigger.Kind getKind() {

        return BpmsStartTrigger.Kind.NONE;

      }

      @Override
      public Map<String, Object> getVariables() {

        return Map.of("id", idOfTheCaller);

      }

    };

  }

  /** The caller's next task, after the end of the called process replaced its id. */
  private static TaskInvocationContext theNextTaskOfTheCaller(
      final String idTheWorkflowCarries) {

    return new TaskInvocationContext() {

      @Override
      public String getTaskDefinition() {

        return "afterTheCall";

      }

      @Override
      public String getWorkflowAggregateId() {

        return idTheWorkflowCarries;

      }

    };

  }

  @Test
  @DisplayName("The caller's id is ignored on the way down, and its loss on the way up is named")
  public void theIdOfTheCaller() {

    PERSISTENCE.put("caller-1", new CallerAggregate("caller-1"));

    final var started = starts.startWorkflowByBpms(MODULE, CALLED, calledBy("caller-1"));

    assertTrue(started.created(), "the start method built the aggregate of the called workflow");
    assertEquals("called-1", started.workflowAggregateId());
    assertEquals("called-1", started.variables().get("id"), "the adapter writes the own id over the inherited one");

    final var next = theNextTaskOfTheCaller(started.workflowAggregateId());
    final var refusal = assertThrows(
        DeliveryOfAnUnknownWorkflowException.class,
        () -> tasks.invokeWorkflowTask(MODULE, CALLER, next));

    assertEquals(
        DeliveryOfAnUnknownWorkflowException.StartRecord.ID_OF_ANOTHER_WORKFLOW,
        refusal.getStartRecord());
    assertTrue(
        refusal.getMessage().contains("its ID replaced the one of this workflow"),
        refusal.getMessage());

  }

}
