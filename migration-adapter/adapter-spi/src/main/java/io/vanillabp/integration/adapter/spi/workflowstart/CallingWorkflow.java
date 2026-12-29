package io.vanillabp.integration.adapter.spi.workflowstart;

/**
 * The workflow whose call activity started an instance, as the BPMS knows it.
 * <p>
 * A call activity may hand the variables of its workflow to the called process. On a BPMS which
 * keeps the id of the workflow aggregate in a variable, the caller's id is among them. With this
 * record the core can tell such an inherited id from the id of the called workflow itself.
 *
 * @param bpmnProcessId The BPMN process of the calling instance, spelled as the application
 *          spells it, without a prefix the adapter added
 * @param workflowAggregateId The id of the workflow aggregate the calling instance runs on,
 *          serialized. <code>null</code> if the calling instance has none, because VanillaBP does
 *          not run it
 * @see BpmsInitiatedStartContext#getCallingWorkflow()
 */
public record CallingWorkflow(
                              String bpmnProcessId,
                              String workflowAggregateId) {
}
