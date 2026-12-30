package io.vanillabp.integration.adapter.spi.observability;

import java.util.Map;

import io.vanillabp.integration.adapter.spi.workflowend.WorkflowEndedContext;
import io.vanillabp.integration.adapter.spi.workflowstart.BpmsInitiatedStartContext;
import io.vanillabp.integration.adapter.spi.workflowtask.MultiInstanceValue;
import io.vanillabp.integration.adapter.spi.workflowtask.TaskInvocationContext;
import io.vanillabp.integration.spi.observability.DebugTrail;
import io.vanillabp.integration.spi.observability.LogContext;

/**
 * Opens the {@link LogContext} of what a BPMS hands to an application, from the context object
 * which the adapter builds for the core anyway. The core opens it around its own work. An
 * adapter opens it as well, around everything it does with one delivery. Then the lines which
 * the adapter writes before and after it calls the core name the same workflow:
 *
 * <pre>
 * try (var logContext = DeliveryLogContext.ofTask(workflowModuleId, bpmnProcessId, context)) {
 *   DebugTrail.step(BpmsStep.RECEIVED_FROM_BPMS, "job of type '{}'", jobType);
 *   final var outcome = workflowTaskInvoker.invokeWorkflowTask(workflowModuleId, bpmnProcessId, context);
 *   DebugTrail.step(BpmsStep.HANDED_BACK_TO_BPMS, "{}", outcome.kind());
 *   ...
 * }
 * </pre>
 */
public final class DeliveryLogContext {

  private DeliveryLogContext() {
  }

  /**
   * The logging context of a task which is delivered to a <code>&#64;WorkflowTask</code>
   * method.
   * <p>
   * An adapter may have to ask its BPMS for the iteration of a multi-instance element. So the
   * iteration is asked for only where somebody reads the trail. The core adds it to the
   * application's own lines wherever the model says that the task iterates.
   *
   * @param workflowModuleId The workflow module of the BPMN process
   * @param bpmnProcessId The plain BPMN process id
   * @param delivery The context of the delivery
   * @return The logging context, to be closed when the delivery is done
   */
  public static LogContext ofTask(
      final String workflowModuleId,
      final String bpmnProcessId,
      final TaskInvocationContext delivery) {

    final var iterations = DebugTrail.isOn()
        ? LogContext.describeIterations(iterationsOf(delivery))
        : null;
    return LogContext
        .open(
            LogContext.ACTION_TASK_DELIVERY,
            workflowModuleId,
            bpmnProcessId,
            delivery.getWorkflowAggregateId())
        .with(LogContext.ADAPTER, delivery.getAdapterId())
        .with(LogContext.WORKFLOW_ID, delivery.getWorkflowId())
        .with(LogContext.TASK_DEFINITION, delivery.getTaskDefinition())
        .with(LogContext.TASK_ID, delivery.getTaskId())
        .with(LogContext.DELIVERY_ID, delivery.getDeliveryId())
        .with(LogContext.MULTI_INSTANCE, iterations);

  }

  /**
   * The iterations a delivery reports, for the logging context only. A failure to read them must
   * not end a delivery whose method may never ask for them. A method which does ask gets the
   * failure itself.
   *
   * @param delivery The context of the delivery
   * @return The iterations by the id of the multi-instance element, the outermost first. Empty
   *         where the adapter reports none or could not read them
   */
  public static Map<String, MultiInstanceValue> iterationsOf(
      final TaskInvocationContext delivery) {

    try {
      final var iterations = delivery.getMultiInstances();
      return iterations == null
          ? Map.of()
          : iterations;
    } catch (final RuntimeException e) {
      return Map.of();
    }

  }

  /**
   * The logging context of a workflow which the BPMS started, while the application learns about
   * it. The id of the workflow aggregate is not known yet, unless the BPMS holds a business key.
   *
   * @param workflowModuleId The workflow module of the BPMN process
   * @param bpmnProcessId The plain BPMN process id
   * @param start The context of the start
   * @return The logging context, to be closed when the start is reported
   */
  public static LogContext ofStart(
      final String workflowModuleId,
      final String bpmnProcessId,
      final BpmsInitiatedStartContext start) {

    return LogContext
        .open(
            LogContext.ACTION_WORKFLOW_STARTED_BY_BPMS,
            workflowModuleId,
            bpmnProcessId,
            start.getBusinessKey())
        .with(LogContext.ADAPTER, start.getAdapterId())
        .with(LogContext.WORKFLOW_ID, start.getNativeInstanceId());

  }

  /**
   * The logging context of a workflow which ended, while the application learns about it.
   *
   * @param workflowModuleId The workflow module of the BPMN process
   * @param bpmnProcessId The plain BPMN process id
   * @param end The context of the end
   * @return The logging context, to be closed when the end is reported
   */
  public static LogContext ofEnd(
      final String workflowModuleId,
      final String bpmnProcessId,
      final WorkflowEndedContext end) {

    return LogContext
        .open(
            LogContext.ACTION_WORKFLOW_ENDED,
            workflowModuleId,
            bpmnProcessId,
            end.getWorkflowAggregateId())
        .with(LogContext.ADAPTER, end.getAdapterId())
        .with(LogContext.WORKFLOW_ID, end.getWorkflowId());

  }

}
