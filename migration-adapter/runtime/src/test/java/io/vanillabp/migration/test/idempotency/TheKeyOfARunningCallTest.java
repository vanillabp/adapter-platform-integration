package io.vanillabp.migration.test.idempotency;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import io.vanillabp.integration.adapter.migration.config.IdempotencyProperties;
import io.vanillabp.integration.adapter.migration.idempotency.RunningCall;
import io.vanillabp.integration.adapter.migration.idempotency.StoredIdempotentCalls;
import io.vanillabp.integration.adapter.spi.workflowend.WorkflowEndedContext;
import io.vanillabp.integration.adapter.spi.workflowtask.MultiInstanceValue;
import io.vanillabp.integration.adapter.spi.workflowtask.TaskInvocationContext;
import io.vanillabp.integration.extension.spi.handler.HandlerCall;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.spi.service.WorkflowEnd;

/**
 * Which key VanillaBP builds for a call in a method which it called itself. The texts are pinned.
 * A changed one would run the work of a repeated task a second time after an upgrade.
 */
@ExtendWith(SuppressOutputExtension.class)
public class TheKeyOfARunningCallTest {

  private final StoredIdempotentCalls calls = new StoredIdempotentCalls(null, new IdempotencyProperties(), false, () -> null);

  private static class Task implements TaskInvocationContext {

    String element = "Activity_Charge";

    String aggregateId = "4711";

    String deliveryId = "job-1";

    String activationId;

    Map<String, MultiInstanceValue> iterations = new LinkedHashMap<>();

    @Override
    public String getAdapterId() {
      return "c8";
    }

    @Override
    public String getTaskDefinition() {
      return "chargeCard";
    }

    @Override
    public String getBpmnElementId() {
      return element;
    }

    @Override
    public String getWorkflowAggregateId() {
      return aggregateId;
    }

    @Override
    public String getDeliveryId() {
      return deliveryId;
    }

    @Override
    public String getActivationId() {
      return activationId;
    }

    @Override
    public Map<String, MultiInstanceValue> getMultiInstances() {
      return iterations;
    }

  }

  private String keyIn(
      final TaskInvocationContext task,
      final String name) {

    try (var running = RunningCall.ofTask("module", "Process", task)) {
      return calls.keyOf(name);
    }

  }

  @Test
  @DisplayName("The key of a task has everything which tells one run of a task from another")
  public void theKeyOfATask() {

    final var task = new Task();
    task.iterations.put("Outer", new MultiInstanceValue("a", 1, 3));
    task.iterations.put("Inner", new MultiInstanceValue("b", 0, 2));

    assertEquals(
        "vanillabp|task|module|Process|4711|Activity_Charge|Inner#0,Outer#1|CREATED|c8:job-1|charge",
        keyIn(task, "charge"));

    // an adapter which names no element still names the task definition
    task.element = null;
    task.iterations.clear();
    assertEquals(
        "vanillabp|task|module|Process|4711|definition:chargeCard||CREATED|c8:job-1|charge",
        keyIn(task, "charge"));

  }

  @Test
  @DisplayName("The activation is not part of the key, because an embedded engine gives a retry a new one")
  public void theActivationIsNotPartOfTheKey() {

    final var first = new Task();
    first.activationId = "activity-1";
    final var retry = new Task();
    retry.activationId = "activity-2";

    assertEquals(keyIn(first, "charge"), keyIn(retry, "charge"));

  }

  @Test
  @DisplayName("An adapter without a delivery id can still name what a retry and a new round differ in")
  public void theRepetitionIdOfAnEmbeddedEngine() {

    final var task = new Task() {

      @Override
      public String getRepetitionId() {
        return "job-of-the-engine";
      }

    };
    task.deliveryId = null;

    assertTrue(keyIn(task, "charge").contains("|c8:job-of-the-engine|"));

  }

  @Test
  @DisplayName("A separator inside of a part cannot make two calls look the same")
  public void aSeparatorInAPart() {

    final var one = new Task();
    one.aggregateId = "47|11";
    final var other = new Task();
    other.aggregateId = "47";
    other.element = "11|Activity_Charge";

    assertNotEquals(keyIn(one, "charge"), keyIn(other, "charge"));

  }

  @Test
  @DisplayName("A key which does not fit the column is hashed")
  public void aLongKeyIsHashed() {

    final var task = new Task();
    // 300 characters, but 600 bytes
    task.aggregateId = "ü".repeat(300);

    final var key = keyIn(task, "charge");

    // the prefix stays, because it decides how long the key is kept
    assertTrue(key.matches("vanillabp\\|sha256:[0-9a-f]{64}"), key);
    assertEquals(key, keyIn(task, "charge"));

  }

  @Test
  @DisplayName("The key of a method which is called at the end of a workflow")
  public void theKeyOfAWorkflowEnd() {

    final var end = new WorkflowEndedContext() {

      @Override
      public String getWorkflowAggregateId() {
        return "4711";
      }

      @Override
      public WorkflowEnd.Kind getKind() {
        return WorkflowEnd.Kind.COMPLETED;
      }

      @Override
      public Instant getEndTime() {
        return Instant.EPOCH;
      }

      @Override
      public String getWorkflowId() {
        return "instance-1";
      }

    };

    try (var running = RunningCall.ofWorkflowEnd("module", "Process", end)) {
      assertEquals("vanillabp|workflow-end|module|Process|4711|instance-1|mail", calls.keyOf("mail"));
    }

  }

  @Test
  @DisplayName("The key of a method of an extension needs the event which the extension reports")
  public void theKeyOfAnExtension() {

    final var withAnEvent = HandlerCall
        .of(Deprecated.class, "module", "Process")
        .workflowAggregateId(4711L)
        .eventId("task-1/updated/3")
        .build();
    try (var running = RunningCall.ofExtension("cockpit", withAnEvent)) {
      assertEquals(
          "vanillabp|extension|module|Process|4711|cockpit|Deprecated|task-1/updated/3|mail",
          calls.keyOf("mail"));
    }

    final var without = HandlerCall
        .of(Deprecated.class, "module", "Process")
        .workflowAggregateId(4711L)
        .build();
    try (var running = RunningCall.ofExtension("cockpit", without)) {
      final var message = assertThrows(IllegalStateException.class, () -> calls.keyOf("mail")).getMessage();
      assertTrue(message.contains("'cockpit'"), message);
      assertTrue(message.contains("#onceForKey"), message);
    }

  }

  @Test
  @DisplayName("Without a running method there is no key, and the message names both ways out")
  public void withoutARunningMethod() {

    final var message = assertThrows(IllegalStateException.class, () -> calls.keyOf("mail")).getMessage();

    assertTrue(message.contains("@WorkflowTask"), message);
    assertTrue(message.contains("#onceForKey"), message);

  }

  @Test
  @DisplayName("A thread which the application opened has no key, unless the key is handed over")
  public void aThreadOfTheApplication() throws Exception {

    try (var running = RunningCall.ofTask("module", "Process", new Task())) {

      final var inAThread = CompletableFuture.supplyAsync(
          () -> assertThrows(IllegalStateException.class, () -> calls.keyOf("mail")).getMessage()).get();
      assertTrue(inAThread.contains("before you hand the work over"), inAThread);

      final var handedOver = calls.keyOf("mail");
      assertEquals(handedOver, CompletableFuture.supplyAsync(() -> handedOver).get());

    }

  }

  @Test
  @DisplayName("A method called inside of another one hides the outer key and gives it back")
  public void aMethodInsideOfAnother() {

    try (var outer = RunningCall.ofTask("module", "Process", new Task())) {
      final var key = calls.keyOf("mail");
      try (var inner = RunningCall.ofWorkflowStart()) {
        final var message = assertThrows(IllegalStateException.class, () -> calls.keyOf("mail")).getMessage();
        assertTrue(message.contains("@WorkflowStartedByBpms"), message);
      }
      assertEquals(key, calls.keyOf("mail"));
    }
    assertThrows(IllegalStateException.class, () -> calls.keyOf("mail"));

  }

}
