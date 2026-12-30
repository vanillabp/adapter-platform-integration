package io.vanillabp.integration.adapter.migration.delivery;

import java.time.Instant;
import java.util.List;

import io.vanillabp.integration.spi.TaskDelivery;

/**
 * What {@link ExpiredWorkflowStarts} needs from a delivery log to judge the rows about started
 * workflows. The three stores VanillaBP ships implement it, and they differ in nothing but the
 * statements.
 * <p>
 * Each method is one short access of its own. So no connection and no transaction is open while
 * a BPMS is asked in between.
 * <p>
 * A row has two moments which count here. The moment it was last seen is what the period counts
 * from. The moment its workflow ended is the one a delivery row uses for the completion of its
 * task ({@link TaskDelivery#taskClosedAt()}). It is empty while nobody knows of an end.
 */
public interface WorkflowStartRows {

  /**
   * Deletes the rows of workflows which are known to have ended, once their period passed.
   *
   * @param seenBefore A row has to be last seen before this moment
   * @return The number of rows deleted
   */
  int deleteEndedWorkflowStarts(
      Instant seenBefore);

  /**
   * Reads the rows whose period passed, the oldest first.
   *
   * @param seenBefore A row has to be last seen before this moment
   * @param ended Whether the rows of ended workflows are wanted, or those of the others
   * @param limit The most rows to read
   * @return The rows
   */
  List<TaskDelivery> expiredWorkflowStarts(
      Instant seenBefore,
      boolean ended,
      int limit);

  /**
   * Moves the moment a row was last seen. It changes nothing where the row is about another
   * workflow by now, where the end of the workflow was written down since the row was read, or
   * where somebody else moved the moment first. The end itself stays as it is. So where several nodes look at one row, one of them wins.
   *
   * @param row The row, as it was read
   * @param seenBefore The moment in the store has to be before this one
   * @param seenAt What to write
   * @return Whether the row was changed
   */
  boolean workflowStartSeen(
      TaskDelivery row,
      Instant seenBefore,
      Instant seenAt);

  /**
   * Writes down that a workflow ended, see
   * {@link io.vanillabp.integration.spi.TaskDeliveryLog#recordWorkflowEnd}.
   *
   * @param workflowModuleId The workflow module of the workflow
   * @param bpmnProcessId The BPMN process of the workflow
   * @param workflowAggregateId The id of the workflow aggregate in serialized form
   * @param workflowId The BPMS' own id of the workflow, <code>null</code> where it is not known
   * @param endedAt When the workflow ended
   * @return Whether the end was written down
   */
  boolean recordWorkflowEnd(
      String workflowModuleId,
      String bpmnProcessId,
      String workflowAggregateId,
      String workflowId,
      Instant endedAt);

  /**
   * Deletes one row, unless it is about another workflow by now.
   *
   * @param row The row, as it was read
   * @return The number of rows deleted
   */
  int deleteWorkflowStart(
      TaskDelivery row);

  /**
   * The tasks the log holds open for a workflow, see
   * {@link io.vanillabp.integration.spi.TaskDeliveryLog#openTasksOfWorkflow}.
   *
   * @param workflowModuleId The workflow module of the workflow
   * @param workflowId The BPMS' own id of the workflow
   * @return The records of the open tasks
   */
  List<TaskDelivery> openTasksOfWorkflow(
      String workflowModuleId,
      String workflowId);

}
