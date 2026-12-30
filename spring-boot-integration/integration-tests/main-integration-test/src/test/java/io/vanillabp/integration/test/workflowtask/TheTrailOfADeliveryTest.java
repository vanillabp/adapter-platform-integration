package io.vanillabp.integration.test.workflowtask;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.vanillabp.bpmsdouble.DummyDeploymentService;
import io.vanillabp.bpmsdouble.springboot.DummyAdapterConfiguration;
import io.vanillabp.bpmsdouble.springboot.DummyAdapterProcessServiceConfiguration;
import io.vanillabp.integration.adapter.spi.workflowtask.MultiInstanceValue;
import io.vanillabp.integration.adapter.spi.workflowtask.TaskInvocationContext;
import io.vanillabp.integration.processservice.SpringBootMigrationAdapterAutoConfiguration;
import io.vanillabp.integration.test.TestPersistenceConfiguration;
import io.vanillabp.integration.test.TestPhaseTwoOutboxConfiguration;
import io.vanillabp.integration.test.WorkflowModuleConfiguration;
import io.vanillabp.integration.test.deployment.DeploymentTest;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.integration.test.utils.springboot.SpringBootTestApplication;
import io.vanillabp.integration.workflowmodule.WorkflowModuleAutoConfiguration;

/**
 * With DEBUG on, a reader follows one task step by step from the BPMS to the
 * <code>&#64;WorkflowTask</code> method and back, on Spring Boot. And without DEBUG, VanillaBP says
 * nothing while it delivers a task.
 * <p>
 * The BPMS double plays the BPMS and writes the steps of an adapter. The task runs in a
 * multi-instance element, so every line has to name the round.
 */
@ExtendWith(SuppressOutputExtension.class)
public class TheTrailOfADeliveryTest {

  private static final String MODULE = "test-module";

  private static final String PROCESS = "TaskProcess";

  private static final String ADAPTER = "test";

  private static final String ELEMENT = "jane.doe@example.com";

  private static final String APPLICATION_YAML = """
      vanillabp:
        adapters:
          test:
            type: dummy
            test: 1
        workflow-modules:
          test-module:
            adapters:
              test:
                resources-location: classpath*:test-module/processes/workflowtask
            workflows:
              TaskProcess:
                declared-aggregate-values: [ element, event, index, total ]
      """;

  private final Logger vanillaBp = (Logger) LoggerFactory.getLogger("io.vanillabp");

  private final ListAppender<ILoggingEvent> logged = new ListAppender<>();

  private Level levelBefore;

  @AfterEach
  public void leaveTheLogAsItWas() {

    vanillaBp.detachAppender(logged);
    vanillaBp.setLevel(levelBefore);

  }

  private List<String> trail() {

    return logged.list
        .stream()
        .filter(event -> event.getLoggerName().equals("io.vanillabp.trail"))
        .map(ILoggingEvent::getFormattedMessage)
        .toList();

  }

  private List<String> steps() {

    return trail()
        .stream()
        .map(line -> line.substring(0, line.indexOf(':')))
        .toList();

  }

  /**
   * The lines a user sees who switched nothing on. The double is a test tool whose lines are
   * read by tests, so it keeps them at INFO and does not count.
   */
  private List<String> louderThanDebug() {

    return logged.list
        .stream()
        .filter(event -> event.getLevel().isGreaterOrEqual(Level.INFO))
        .filter(event -> !event.getLoggerName().startsWith("io.vanillabp.bpmsdouble"))
        .map(ILoggingEvent::getFormattedMessage)
        .toList();

  }

  private static void storeAggregate(
      final String id) {

    final var aggregate = new TaskProcessingAggregate();
    aggregate.setId(id);
    aggregate.setStatus("new");
    WorkflowTaskProcessingTest.TaskProcessingConfiguration.AGGREGATES.put(id, aggregate);

  }

  /**
   * One delivery of the second round of a multi-instance element, as an adapter reports it.
   */
  private static TaskInvocationContext delivery(
      final String taskDefinition,
      final String aggregateId) {

    return new TaskInvocationContext() {

      @Override
      public String getTaskDefinition() {
        return taskDefinition;
      }

      @Override
      public String getWorkflowAggregateId() {
        return aggregateId;
      }

      @Override
      public String getAdapterId() {
        return ADAPTER;
      }

      @Override
      public String getWorkflowId() {
        return "instance-of-%s".formatted(aggregateId);
      }

      @Override
      public String getTaskId() {
        return "task-of-%s".formatted(aggregateId);
      }

      @Override
      public String getDeliveryId() {
        return "job-of-%s".formatted(aggregateId);
      }

      @Override
      public Object getTaskParameter(
          final String name) {
        return "APPROVED";
      }

      @Override
      public Map<String, MultiInstanceValue> getMultiInstances() {
        return Map.of("items", new MultiInstanceValue(ELEMENT, 1, 3));
      }

    };

  }

  /**
   * Checks that every line can be placed on its own: by the ids of the workflow and the task,
   * and by the round of the multi-instance element.
   */
  private static void everyLineNamesWorkflowAndIteration(
      final List<String> trail,
      final String aggregateId) {

    trail.forEach(line -> List
        .of(
            "action=TASK_DELIVERY",
            "adapter=%s".formatted(ADAPTER),
            "workflow.module=%s".formatted(MODULE),
            "bpmn.process=%s".formatted(PROCESS),
            "workflow.aggregate.id=%s".formatted(aggregateId),
            "workflow.id=instance-of-%s".formatted(aggregateId),
            "task.id=task-of-%s".formatted(aggregateId),
            "delivery.id=job-of-%s".formatted(aggregateId),
            "multi.instance=items[index 1, total 3, element of type String]")
        .forEach(value -> assertTrue(line.contains(value), "'%s' is missing in: %s".formatted(value, line))));
    trail.forEach(line -> assertFalse(line.contains(ELEMENT), "a value of a variable is in the log: "
        + line));

  }

  @Test
  @DisplayName("A delivery is followed from the BPMS to the method and back, and nothing is said at INFO")
  public void aDeliveryIsFollowedThereAndBack() throws IOException {

    WorkflowTaskProcessingTest.TaskProcessingConfiguration.AGGREGATES.clear();
    try (var testApp = SpringBootTestApplication
        .builder()
        .addResource("META-INF/workflow-module")
        .addResource("application.yaml", APPLICATION_YAML)
        .hideResource("META-INF/workflow-module")
        .hideResource("application.yaml")
        .build(); var context = testApp
            .applicationBuilder(
                DummyAdapterConfiguration.class,
                DummyAdapterProcessServiceConfiguration.class,
                WorkflowModuleAutoConfiguration.class,
                SpringBootMigrationAdapterAutoConfiguration.class,
                TestPersistenceConfiguration.class, TestPhaseTwoOutboxConfiguration.class,
                TaskProcessingWorkflowService.class,
                WorkflowModuleConfiguration.class,
                WorkflowTaskProcessingTest.TaskProcessingConfiguration.class,
                DeploymentTest.TestConfig.class)
            .run()) {

      final var dummyAdapter = context.getBean("DummyAdapter_DeploymentService_test", DummyDeploymentService.class);
      levelBefore = vanillaBp.getLevel();
      vanillaBp.setLevel(Level.DEBUG);
      logged.start();
      vanillaBp.addAppender(logged);

      // a method which returns
      storeAggregate("t-1");
      dummyAdapter.invokeTask(MODULE, PROCESS, delivery("bindParameters", "t-1"));
      assertEquals(
          List.of(
              "RECEIVED_FROM_BPMS",
              "DELIVERED_BY_ADAPTER",
              "AGGREGATE_LOADED",
              "CALLING_USER_CODE",
              "USER_CODE_RETURNED",
              "AGGREGATE_SAVED",
              "ADAPTER_ANSWERED",
              "HANDED_BACK_TO_BPMS"),
          steps());
      everyLineNamesWorkflowAndIteration(trail(), "t-1");
      assertTrue(trail().get(3).contains("TaskProcessingWorkflowService#bindParameters"), trail().get(3));
      assertTrue(trail().getLast().contains("COMPLETED"), trail().getLast());

      // a BPMN error: the aggregate is saved, and the BPMS gets the code
      logged.list.clear();
      storeAggregate("t-2");
      dummyAdapter.invokeTask(MODULE, PROCESS, delivery("raiseBpmnError", "t-2"));
      assertEquals(
          List.of(
              "RECEIVED_FROM_BPMS",
              "DELIVERED_BY_ADAPTER",
              "AGGREGATE_LOADED",
              "CALLING_USER_CODE",
              "USER_CODE_THREW",
              "AGGREGATE_SAVED",
              "ADAPTER_ANSWERED",
              "HANDED_BACK_TO_BPMS"),
          steps());
      everyLineNamesWorkflowAndIteration(trail(), "t-2");
      assertTrue(trail().get(6).contains("PAYMENT_FAILED"), trail().get(6));

      // a failure: nothing is saved, and the line names the kind of the failure but not its text
      logged.list.clear();
      storeAggregate("t-3");
      assertThrows(
          RuntimeException.class,
          () -> dummyAdapter.invokeTask(MODULE, PROCESS, delivery("failTask", "t-3")));
      assertEquals(
          List.of(
              "RECEIVED_FROM_BPMS",
              "DELIVERED_BY_ADAPTER",
              "AGGREGATE_LOADED",
              "CALLING_USER_CODE",
              "USER_CODE_THREW",
              "DELIVERY_FAILED",
              "HANDED_BACK_TO_BPMS"),
          steps());
      everyLineNamesWorkflowAndIteration(trail(), "t-3");
      assertTrue(trail().get(4).contains("IllegalStateException"), trail().get(4));
      trail().forEach(line -> assertFalse(line.contains("something broke"), line));

      // and nothing of all that was said at INFO
      assertEquals(List.of(), louderThanDebug());

    }

  }

}
