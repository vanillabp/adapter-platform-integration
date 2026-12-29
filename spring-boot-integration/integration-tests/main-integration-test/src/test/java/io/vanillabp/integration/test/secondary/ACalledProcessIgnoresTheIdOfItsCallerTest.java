package io.vanillabp.integration.test.secondary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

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
import io.vanillabp.integration.adapter.spi.workflowstart.BpmsInitiatedStartContext;
import io.vanillabp.integration.adapter.spi.workflowstart.BpmsInitiatedStartInvoker;
import io.vanillabp.integration.adapter.spi.workflowtask.BpmnTaskSpec;
import io.vanillabp.integration.adapter.spi.workflowtask.DeliveryOfAnUnknownWorkflowException;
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
import io.vanillabp.spi.service.BpmsStartTrigger;
import io.vanillabp.spi.service.WorkflowService;
import io.vanillabp.spi.service.WorkflowStartedByBpms;
import io.vanillabp.spi.service.WorkflowTask;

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

  @Service
  @WorkflowService(
      workflowAggregateClass = CallerAggregate.class,
      bpmnProcess = @BpmnProcess(bpmnProcessId = CALLER))
  public static class CallerWorkflowService {

    @WorkflowTask(taskDefinition = "afterTheCall")
    public void afterTheCall(
        final CallerAggregate aggregate) {

    }

  }

  @Service
  @WorkflowService(
      workflowAggregateClass = CalledAggregate.class,
      bpmnProcess = @BpmnProcess(bpmnProcessId = CALLED))
  public static class CalledWorkflowService {

    @WorkflowStartedByBpms
    public CalledAggregate build() {

      return new CalledAggregate("called-1");

    }

  }

  @Configuration
  static class CallConfiguration {

    @Bean
    AggregatePersistenceAware<CallerAggregate> callers() {

      return new InMemory<>(CallerAggregate.class, CallerAggregate::id);

    }

    @Bean
    AggregatePersistenceAware<CalledAggregate> calledOnes() {

      return new InMemory<>(CalledAggregate.class, CalledAggregate::id);

    }

    @Bean
    DummyTaskWiringSource tasks() {

      return (
          adapterId,
          workflowModuleId,
          bpmnProcessId) -> CALLER.equals(bpmnProcessId)
              ? List.of(new BpmnTaskSpec("Activity_After", "afterTheCall"))
              : List.of();

    }

  }

  private static final String APPLICATION_YAML = """
      vanillabp:
        adapters:
          test:
            type: dummy
        workflow-modules:
          test-module:
            adapters:
              test:
                resources-location: classpath*:test-module/processes/own-aggregate-call
      """;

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

  private SpringBootTestApplication buildTestApp() throws IOException {

    return SpringBootTestApplication
        .builder()
        .addResource("META-INF/workflow-module")
        .addResource("application.yaml", APPLICATION_YAML)
        .addResource("test-module/processes/own-aggregate-call/OwnAggregateCaller.bpmn")
        .addResource("test-module/processes/own-aggregate-call/OwnAggregateCalled.bpmn")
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
            CallConfiguration.class,
            CallerWorkflowService.class,
            CalledWorkflowService.class)
        .run();

  }

  @Test
  @DisplayName("The caller's id is ignored on the way down, and its loss on the way up is named")
  public void theIdOfTheCaller() throws IOException {

    try (var testApp = buildTestApp(); var context = runTestApplication(testApp)) {

      PERSISTENCE.put("caller-1", new CallerAggregate("caller-1"));

      final var started = context.getBean(BpmsInitiatedStartInvoker.class).startWorkflowByBpms(MODULE, CALLED,
          calledBy("caller-1"));

      assertTrue(started.created(), "the start method built the aggregate of the called workflow");
      assertEquals("called-1", started.workflowAggregateId());
      assertEquals("called-1", started.variables().get("id"), "the adapter writes the own id over the inherited one");

      final var next = theNextTaskOfTheCaller(started.workflowAggregateId());
      final var refusal = assertThrows(
          DeliveryOfAnUnknownWorkflowException.class,
          () -> context.getBean(WorkflowTaskInvoker.class).invokeWorkflowTask(MODULE, CALLER, next));

      assertEquals(
          DeliveryOfAnUnknownWorkflowException.StartRecord.ID_OF_ANOTHER_WORKFLOW,
          refusal.getStartRecord());
      assertTrue(
          refusal.getMessage().contains("its ID replaced the one of this workflow"),
          refusal.getMessage());

    }

  }

}
