package io.vanillabp.integration.adapter.spi.workflowstart;

/**
 * The workflow whose call activity started an instance, as the BPMS knows it.
 * <p>
 * A call activity may hand the variables of its workflow to the called process. On a BPMS which
 * keeps the id of the workflow aggregate in a variable, the caller's id is among them. With this
 * record the core can tell such an inherited id from the id of the called workflow itself.
 *
 * @param workflowModuleId The workflow module which owns the process of the calling instance. Two
 *          workflow modules may each have a process of the same id. <code>null</code> if this
 *          application does not know the process, or if the adapter does not say. Then the
 *          process id is looked up in the workflow module of the called process
 * @param bpmnProcessId The BPMN process of the calling instance, spelled as the application
 *          spells it, without a prefix the adapter added
 * @param workflowAggregateId The id of the workflow aggregate the calling instance runs on,
 *          serialized. <code>null</code> if the calling instance has none, because VanillaBP does
 *          not run it
 * @see BpmsInitiatedStartContext#getCallingWorkflow()
 */
public record CallingWorkflow(
                              String workflowModuleId,
                              String bpmnProcessId,
                              String workflowAggregateId) {

  /**
   * A caller whose workflow module the adapter does not say.
   *
   * @param bpmnProcessId The BPMN process of the calling instance
   * @param workflowAggregateId The id of the workflow aggregate the calling instance runs on
   */
  public CallingWorkflow(
      final String bpmnProcessId,
      final String workflowAggregateId) {

    this(null, bpmnProcessId, workflowAggregateId);

  }

}
