package io.vanillabp.migration.test.observability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.vanillabp.integration.adapter.spi.observability.DeliveryLogContext;
import io.vanillabp.integration.adapter.spi.workflowend.WorkflowEndedContext;
import io.vanillabp.integration.adapter.spi.workflowstart.BpmsInitiatedStartContext;
import io.vanillabp.integration.adapter.spi.workflowtask.MultiInstanceValue;
import io.vanillabp.integration.adapter.spi.workflowtask.TaskInvocationContext;
import io.vanillabp.integration.spi.observability.BpmsStep;
import io.vanillabp.integration.spi.observability.DebugTrail;
import io.vanillabp.integration.spi.observability.LogContext;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.spi.service.BpmsStartTrigger;
import io.vanillabp.spi.service.WorkflowEnd;

/**
 * The logging context of an action and the lines of the trail which end with it. The keys are
 * there while the work runs, and they are gone afterwards. What the application put on the
 * thread survives both.
 */
@ExtendWith(SuppressOutputExtension.class)
public class LogContextTest {

  private final Logger trail = (Logger) LoggerFactory.getLogger(DebugTrail.LOGGER_NAME);

  private final ListAppender<ILoggingEvent> lines = new ListAppender<>();

  private Level levelBefore;

  @BeforeEach
  public void readTheTrail() {

    levelBefore = trail.getLevel();
    trail.setLevel(Level.DEBUG);
    lines.start();
    trail.addAppender(lines);

  }

  @AfterEach
  public void leaveNothingBehind() {

    trail.detachAppender(lines);
    trail.setLevel(levelBefore);
    MDC.clear();

  }

  @Test
  @DisplayName("An action sets its keys and gives the thread back as it found it")
  public void keysAreSetAndRestored() {

    MDC.put("application.key", "kept");
    MDC.put(LogContext.WORKFLOW_AGGREGATE_ID, "an-outer-value");
    MDC.put(LogContext.TASK_DEFINITION, "left-over-from-somewhere");

    try (var ignored = LogContext
        .open("START_WORKFLOW", "module", "Process", "4711")
        .with(LogContext.ADAPTER, "c8")) {

      assertEquals("START_WORKFLOW", MDC.get(LogContext.ACTION));
      assertEquals("c8", MDC.get(LogContext.ADAPTER));
      assertEquals("module", MDC.get(LogContext.WORKFLOW_MODULE));
      assertEquals("Process", MDC.get(LogContext.BPMN_PROCESS));
      assertEquals("4711", MDC.get(LogContext.WORKFLOW_AGGREGATE_ID));
      assertNull(MDC.get(LogContext.TASK_DEFINITION), "a key nobody set has to be absent, not left over");
      assertEquals("kept", MDC.get("application.key"));

    }

    assertEquals("an-outer-value", MDC.get(LogContext.WORKFLOW_AGGREGATE_ID));
    assertEquals("left-over-from-somewhere", MDC.get(LogContext.TASK_DEFINITION));
    assertNull(MDC.get(LogContext.ADAPTER));
    assertEquals("kept", MDC.get("application.key"));

  }

  @Test
  @DisplayName("An action which throws restores the context as well")
  public void keysAreRestoredOnTheFailurePath() {

    assertThrows(
        IllegalStateException.class,
        () -> {
          try (var ignored = LogContext.open("START_WORKFLOW", "module", "Process", "4711")) {
            throw new IllegalStateException("the handler threw");
          }
        });

    LogContext.KEYS.forEach(key -> assertNull(MDC.get(key)));

  }

  @Test
  @DisplayName("A call from inside a task of the same workflow keeps the task and its iteration")
  public void aCallInsideATaskOfTheSameWorkflowKeepsTheTask() {

    try (var delivery = LogContext
        .open(LogContext.ACTION_TASK_DELIVERY, "module", "Process", "4711")
        .with(LogContext.TASK_DEFINITION, "approve")
        .with(LogContext.MULTI_INSTANCE, "Each[index 0]")) {

      try (var call = LogContext.openInside("CORRELATE_MESSAGE", "module", "Process", "4711")) {
        assertEquals("CORRELATE_MESSAGE", MDC.get(LogContext.ACTION));
        assertEquals("approve", MDC.get(LogContext.TASK_DEFINITION));
        assertEquals("Each[index 0]", MDC.get(LogContext.MULTI_INSTANCE));
      }

      // the task belongs to workflow 4711 and says nothing about workflow 4712
      try (var call = LogContext.openInside("CORRELATE_MESSAGE", "module", "Process", "4712")) {
        assertEquals("4712", MDC.get(LogContext.WORKFLOW_AGGREGATE_ID));
        assertNull(MDC.get(LogContext.TASK_DEFINITION));
        assertNull(MDC.get(LogContext.MULTI_INSTANCE));
      }

      assertEquals(LogContext.ACTION_TASK_DELIVERY, MDC.get(LogContext.ACTION));

    }

  }

  @Test
  @DisplayName("An id which is learned later belongs to the open context, and without one nothing is set")
  public void anIdLearnedLaterEndsWithTheContext() {

    LogContext.add(LogContext.WORKFLOW_ID, "nobody would remove this");
    assertNull(MDC.get(LogContext.WORKFLOW_ID));

    try (var outer = LogContext.open("START_WORKFLOW", "module", "Process", "4711")) {
      try (var inner = LogContext.open("START_WORKFLOW", "module", "Process", "4712")) {
        LogContext.add(LogContext.WORKFLOW_ID, "instance-of-4712");
        assertEquals("instance-of-4712", MDC.get(LogContext.WORKFLOW_ID));
        LogContext.add(LogContext.WORKFLOW_ID, null);
        assertEquals("instance-of-4712", MDC.get(LogContext.WORKFLOW_ID), "'not known' takes nothing away");
      }
      assertNull(MDC.get(LogContext.WORKFLOW_ID));
      LogContext.add(LogContext.WORKFLOW_ID, "instance-of-4711");
      assertEquals("instance-of-4711", MDC.get(LogContext.WORKFLOW_ID));
    }

    assertNull(MDC.get(LogContext.WORKFLOW_ID));

  }

  @Test
  @DisplayName("A key which is not VanillaBP's is refused, because nobody would restore it")
  public void aForeignKeyIsRefused() {

    try (var context = LogContext.open("START_WORKFLOW", "module", "Process", "4711")) {
      final var refusal = assertThrows(
          IllegalArgumentException.class,
          () -> context.with("application.key", "value"));
      assertTrue(refusal.getMessage().contains("application.key"), refusal.getMessage());
      assertTrue(refusal.getMessage().contains(LogContext.WORKFLOW_ID), refusal.getMessage());
    }

  }

  @Test
  @DisplayName("An iteration names its index, its total and the type of its element, but never the element")
  public void iterationsAreDescribedWithoutTheirElement() {

    final var iterations = new LinkedHashMap<String, MultiInstanceValue>();
    iterations.put("Outer", new MultiInstanceValue("jane.doe@example.com", 1, 3));
    iterations.put("NoTotal", new MultiInstanceValue(null, 0, -1));
    iterations.put("NoIndex", new MultiInstanceValue(null, -1, 2));
    iterations.put("Silent", null);

    assertEquals(
        "Outer[index 1, total 3, element of type String], "
            + "NoTotal[index 0, total not given by the BPMS, no element], "
            + "NoIndex[index not given by the BPMS, total 2, no element], "
            + "Silent[the BPMS names no iteration]",
        LogContext.describeIterations(iterations));
    assertNull(LogContext.describeIterations(Map.of()));
    assertNull(LogContext.describeIterations(null));

  }

  @Test
  @DisplayName("A line of the trail names its step and carries the context, also without the MDC in the pattern")
  public void aLineCarriesItsContext() {

    try (var context = LogContext
        .open("CORRELATE_MESSAGE", "module", "Process", "4711")
        .with(LogContext.ADAPTER, "c8")) {
      DebugTrail.step(BpmsStep.CALLING_BPMS, "message '{}'", "PaymentReceived");
    }

    assertEquals(
        List.of(
            "CALLING_BPMS: message 'PaymentReceived' [action=CORRELATE_MESSAGE, adapter=c8, workflow.module=module, "
                + "bpmn.process=Process, workflow.aggregate.id=4711]"),
        lines.list.stream().map(ILoggingEvent::getFormattedMessage).toList());

  }

  @Test
  @DisplayName("Nothing is written and no iteration is asked for where nobody reads the trail")
  public void nothingHappensWithoutDebug() {

    trail.setLevel(Level.INFO);
    try (var context = DeliveryLogContext.ofTask("module", "Process", deliveryWhoseIterationsCannotBeRead())) {
      DebugTrail.step(BpmsStep.RECEIVED_FROM_BPMS, "a task");
      assertNull(MDC.get(LogContext.MULTI_INSTANCE));
      assertEquals("4711", MDC.get(LogContext.WORKFLOW_AGGREGATE_ID));
    }
    assertEquals(List.of(), lines.list);

  }

  @Test
  @DisplayName("Iterations which cannot be read do not end the delivery")
  public void unreadableIterationsDoNotEndTheDelivery() {

    try (var context = DeliveryLogContext.ofTask("module", "Process", deliveryWhoseIterationsCannotBeRead())) {
      assertNull(MDC.get(LogContext.MULTI_INSTANCE));
      assertEquals("approve", MDC.get(LogContext.TASK_DEFINITION));
    }

  }

  @Test
  @DisplayName("The same delivery keeps what the adapter added to the context, whichever key it is")
  public void theSameDeliveryKeepsWhatTheAdapterAdded() {

    // the adapter hands the same object to the core
    final var end = endOf("4711", null);
    try (var ofTheAdapter = DeliveryLogContext
        .ofEnd("module", "Process", end)
        .with(LogContext.WORKFLOW_ID, "instance-1")
        .with(LogContext.DELIVERY_ID, "job-1")) {
      try (var ofTheCore = DeliveryLogContext.ofEnd("module", "Process", end)) {
        assertEquals("instance-1", MDC.get(LogContext.WORKFLOW_ID));
        assertEquals("job-1", MDC.get(LogContext.DELIVERY_ID));
        assertEquals("4711", MDC.get(LogContext.WORKFLOW_AGGREGATE_ID));
      }
    }

    // the adapter builds a second object, once it knows the aggregate. The id of the workflow
    // says that both are about the same end
    try (var ofTheAdapter = DeliveryLogContext
        .ofEnd("module", "Process", endOf(null, "instance-1"))
        .with(LogContext.DELIVERY_ID, "job-1")) {
      try (var ofTheCore = DeliveryLogContext.ofEnd("module", "Process", endOf("4711", "instance-1"))) {
        assertEquals("job-1", MDC.get(LogContext.DELIVERY_ID));
        assertEquals("4711", MDC.get(LogContext.WORKFLOW_AGGREGATE_ID));
      }
    }

    final var start = new StartOf("instance-1");
    try (var ofTheAdapter = DeliveryLogContext
        .ofStart("module", "Process", start)
        .with(LogContext.DELIVERY_ID, "job-2")) {
      try (var ofTheCore = DeliveryLogContext.ofStart("module", "Process", start)) {
        assertEquals("job-2", MDC.get(LogContext.DELIVERY_ID));
      }
    }

    final var task = new TaskOf("job-3");
    try (var ofTheAdapter = DeliveryLogContext
        .ofTask("module", "Process", task)
        .with(LogContext.WORKFLOW_ID, "instance-1")) {
      try (var ofTheCore = DeliveryLogContext.ofTask("module", "Process", task)) {
        assertEquals("instance-1", MDC.get(LogContext.WORKFLOW_ID));
      }
      try (var ofTheCore = DeliveryLogContext.ofTask("module", "Process", new TaskOf("job-3"))) {
        assertEquals("instance-1", MDC.get(LogContext.WORKFLOW_ID));
      }
    }

  }

  @Test
  @DisplayName("A delivery inside another one takes nothing from it, also where both are about one aggregate")
  public void aDeliveryInsideAnotherOneTakesNothingFromIt() {

    // an embedded engine runs into the next work inside the call which ended the last one
    try (var task = DeliveryLogContext
        .ofTask("module", "Process", new TaskOf("job-1"))
        .with(LogContext.WORKFLOW_ID, "instance-1")) {

      try (var nextTask = DeliveryLogContext.ofTask("module", "Process", new TaskOf("job-2"))) {
        assertEquals("job-2", MDC.get(LogContext.DELIVERY_ID));
        assertNull(MDC.get(LogContext.WORKFLOW_ID));
      }
      // two deliveries which name nothing cannot be told apart, so nothing is kept
      try (var namesNothing = DeliveryLogContext.ofTask("module", "Process", new TaskOf(null))) {
        assertNull(MDC.get(LogContext.WORKFLOW_ID));
        assertNull(MDC.get(LogContext.DELIVERY_ID));
      }
      // another action of the same workflow
      try (var end = DeliveryLogContext.ofEnd("module", "Process", endOf("4711", null))) {
        assertNull(MDC.get(LogContext.WORKFLOW_ID));
        assertNull(MDC.get(LogContext.DELIVERY_ID));
      }
      assertEquals("instance-1", MDC.get(LogContext.WORKFLOW_ID));

    }

    // the end of one workflow, and inside it the end of another one of the same aggregate
    try (var end = DeliveryLogContext
        .ofEnd("module", "Process", endOf("4711", null))
        .with(LogContext.WORKFLOW_ID, "instance-1")
        .with(LogContext.DELIVERY_ID, "job-1")) {
      try (var otherEnd = DeliveryLogContext.ofEnd("module", "Process", endOf("4711", null))) {
        assertNull(MDC.get(LogContext.WORKFLOW_ID));
        assertNull(MDC.get(LogContext.DELIVERY_ID));
      }
      try (var otherEnd = DeliveryLogContext.ofEnd("module", "Process", endOf("4711", "instance-2"))) {
        assertEquals("instance-2", MDC.get(LogContext.WORKFLOW_ID));
        assertNull(MDC.get(LogContext.DELIVERY_ID));
      }
      // two BPMS may use the same ids
      try (var otherProcess = DeliveryLogContext.ofEnd("module", "Other", endOf("4711", "instance-1"))) {
        assertNull(MDC.get(LogContext.DELIVERY_ID));
      }
    }

  }

  private record TaskOf(
                        String getDeliveryId) implements TaskInvocationContext {

    @Override
    public String getTaskDefinition() {
      return "approve";
    }

    @Override
    public String getWorkflowAggregateId() {
      return "4711";
    }

  }

  private record StartOf(
                         String getNativeInstanceId) implements BpmsInitiatedStartContext {

    @Override
    public String getStartEventId() {
      return "Started";
    }

    @Override
    public BpmsStartTrigger.Kind getKind() {
      return BpmsStartTrigger.Kind.TIMER;
    }

  }

  private static WorkflowEndedContext endOf(
      final String workflowAggregateId,
      final String workflowId) {

    return new WorkflowEndedContext() {

      @Override
      public String getWorkflowAggregateId() {
        return workflowAggregateId;
      }

      @Override
      public String getWorkflowId() {
        return workflowId;
      }

      @Override
      public WorkflowEnd.Kind getKind() {
        return WorkflowEnd.Kind.COMPLETED;
      }

      @Override
      public Instant getEndTime() {
        return Instant.EPOCH;
      }

    };

  }

  private static TaskInvocationContext deliveryWhoseIterationsCannotBeRead() {

    return new TaskInvocationContext() {

      @Override
      public String getTaskDefinition() {
        return "approve";
      }

      @Override
      public String getWorkflowAggregateId() {
        return "4711";
      }

      @Override
      public Map<String, MultiInstanceValue> getMultiInstances() {
        throw new IllegalStateException("the engine is gone");
      }

    };

  }

}
