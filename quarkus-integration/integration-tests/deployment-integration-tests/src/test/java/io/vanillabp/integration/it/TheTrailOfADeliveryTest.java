package io.vanillabp.integration.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;
import io.vanillabp.bpmsdouble.DummyDeploymentService;
import io.vanillabp.integration.adapter.spi.AdapterDeploymentService;
import io.vanillabp.integration.adapter.spi.workflowtask.MultiInstanceValue;
import io.vanillabp.integration.adapter.spi.workflowtask.TaskInvocationContext;
import io.vanillabp.integration.test.deployment.TaskAggregate;
import io.vanillabp.integration.test.deployment.TaskAggregatePersistence;
import io.vanillabp.integration.test.deployment.TaskProcessWiringSource;
import io.vanillabp.integration.test.deployment.TaskWorkflowService;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;

/**
 * With DEBUG on, a reader follows one task step by step from the BPMS to the
 * <code>&#64;WorkflowTask</code> method and back, on Quarkus. And without DEBUG, VanillaBP says
 * nothing while it delivers a task.
 * <p>
 * The BPMS double plays the BPMS and writes the steps of an adapter. The task runs in a
 * multi-instance element, so every line has to name the round.
 */
@ExtendWith(SuppressOutputExtension.class)
public class TheTrailOfADeliveryTest {

  private static final String MODULE = "test-module";

  private static final String PROCESS = "TaskProcess";

  private static final String ADAPTER = "demo1";

  private static final String ELEMENT = "jane.doe@example.com";

  @RegisterExtension
  static final QuarkusExtensionTest extensionTest = new QuarkusExtensionTest()
      .withApplicationRoot(jar -> jar
          .addAsResource("observability/application.yaml", "application.yaml")
          .addClass(TaskAggregate.class)
          .addClass(TaskAggregatePersistence.class)
          .addClass(TaskWorkflowService.class)
          .addClass(io.vanillabp.integration.test.deployment.RequestScopedProbe.class)
          .addClass(TaskProcessWiringSource.class)
          .addAsResource("bpmn/first.bpmn", "processes/dummy/TaskProcess.bpmn")
          .addAsResource("workflow-module-descriptor/workflow-module", "META-INF/workflow-module"))
      .overrideRuntimeConfigKey("quarkus.datasource.jdbc.url", "jdbc:h2:mem:trail-delivery;DB_CLOSE_DELAY=-1")
      .overrideRuntimeConfigKey("quarkus.log.category.\"io.vanillabp\".level", "DEBUG")
      .setLogRecordPredicate(record -> record.getLevel().intValue() >= Level.INFO.intValue())
      .assertLogRecords(records -> assertEquals(
          1,
          records
              .stream()
              .map(LogRecord::getMessage)
              .filter(message -> message.contains("VanillaBP deployed workflow module 'test-module' to the "
                  + "adapter(s) 'demo1': 'TaskProcess'"))
              .count(),
          "the start says once what was deployed"));

  @Inject
  TaskAggregatePersistence persistence;

  @Inject
  @Any
  Instance<List<AdapterDeploymentService<Object, Object>>> deploymentServices;

  /**
   * Keeps what VanillaBP logged. A line may come from the thread of the outbox.
   */
  private static class WhatWasLogged extends Handler {

    private final List<LogRecord> records = new CopyOnWriteArrayList<>();

    @Override
    public void publish(
        final LogRecord record) {

      records.add(record);

    }

    @Override
    public void flush() {
      // nothing is buffered
    }

    @Override
    public void close() {
      // nothing is open
    }

  }

  private final WhatWasLogged logged = new WhatWasLogged();

  private final Logger vanillaBp = Logger.getLogger("io.vanillabp");

  @BeforeEach
  public void readTheLog() {

    // one instance of this class runs all of its tests
    logged.records.clear();
    logged.setLevel(Level.ALL);
    vanillaBp.addHandler(logged);

  }

  @AfterEach
  public void leaveTheLogAsItWas() {

    vanillaBp.removeHandler(logged);

  }

  private List<String> trail() {

    return logged.records
        .stream()
        .filter(record -> record.getLoggerName().equals("io.vanillabp.trail"))
        .map(LogRecord::getMessage)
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

    return logged.records
        .stream()
        .filter(record -> record.getLevel().intValue() >= Level.INFO.intValue())
        .filter(record -> !record.getLoggerName().startsWith("io.vanillabp.bpmsdouble"))
        .map(LogRecord::getMessage)
        .toList();

  }

  private DummyDeploymentService dummyAdapter() {

    return deploymentServices
        .stream()
        .filter(java.util.Objects::nonNull)
        .flatMap(List::stream)
        .filter(DummyDeploymentService.class::isInstance)
        .map(DummyDeploymentService.class::cast)
        .filter(service -> ADAPTER.equals(service.getAdapterId()))
        .findFirst()
        .orElseThrow();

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
  public void aDeliveryIsFollowedThereAndBack() {

    final var dummyAdapter = dummyAdapter();

    // a method which returns
    persistence.seed("t-1");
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
    assertTrue(trail().get(3).contains("TaskWorkflowService#bindParameters"), trail().get(3));
    assertTrue(trail().getLast().contains("COMPLETED"), trail().getLast());

    // a BPMN error: the aggregate is saved, and the BPMS gets the code
    logged.records.clear();
    persistence.seed("t-2");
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
    logged.records.clear();
    persistence.seed("t-3");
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
