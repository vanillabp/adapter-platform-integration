package io.vanillabp.integration.spi.observability;

/**
 * The steps of the trail which only a BPMS adapter can write, because they happen between the
 * adapter and its BPMS. The store of the outbox writes the steps of {@link OutboxStep}, and the core
 * writes all the others.
 * <p>
 * From user code to the BPMS, an adapter writes {@link #CALLING_BPMS} and then
 * {@link #BPMS_ANSWERED} or {@link #BPMS_REFUSED}. From the BPMS to user code, it writes
 * {@link #RECEIVED_FROM_BPMS} before it calls the core, and {@link #HANDED_BACK_TO_BPMS} when
 * it knows what it tells the BPMS. If telling the BPMS is a call of its own, that call is
 * followed by {@link #BPMS_ANSWERED} or {@link #BPMS_REFUSED} as well.
 */
public enum BpmsStep implements TrailStep {

  /**
   * The BPMS handed over some work: a job, an external task, a call of the embedded engine, or
   * the news that a workflow started or ended.
   */
  RECEIVED_FROM_BPMS,

  /**
   * The adapter tells the BPMS how the work ended: the task is complete, it raised a BPMN
   * error, or it failed and is repeated or not.
   */
  HANDED_BACK_TO_BPMS,

  /**
   * The adapter is about to call the BPMS. The line names the command.
   */
  CALLING_BPMS,

  /**
   * The BPMS accepted the call. The line names the id which the BPMS answered, if there is one.
   */
  BPMS_ANSWERED,

  /**
   * The BPMS refused the call or did not answer. The line names the kind of the failure.
   */
  BPMS_REFUSED

}
