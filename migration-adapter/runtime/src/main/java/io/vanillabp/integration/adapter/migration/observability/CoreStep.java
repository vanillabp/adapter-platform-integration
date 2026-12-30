package io.vanillabp.integration.adapter.migration.observability;

import io.vanillabp.integration.spi.observability.TrailStep;

/**
 * The steps of the trail which the core takes, see
 * {@link io.vanillabp.integration.spi.observability.DebugTrail}. A BPMS adapter adds the steps
 * between itself and its BPMS, see
 * {@link io.vanillabp.integration.spi.observability.BpmsStep}. They are listed in the order in
 * which an action takes them.
 */
public enum CoreStep implements TrailStep {

  // from user code to the BPMS, inside the transaction of the caller

  /**
   * The application called the <code>ProcessService</code>.
   */
  CALLED_BY_APPLICATION,

  /**
   * The workflow aggregate was handed to its persistence. Its id is known from here on.
   */
  AGGREGATE_SAVED,

  /**
   * VanillaBP knows which adapter holds the workflow or the task, or that none of them says so.
   */
  BPMS_ELECTED,

  /**
   * The adapter was asked before the commit, and had nothing against the operation.
   */
  CHECKED_BY_ADAPTER,

  /**
   * The operation is in the outbox. The BPMS hears about it after the caller's transaction
   * committed. Where that transaction rolls back, the trail ends here.
   */
  PLANNED_IN_OUTBOX,

  /**
   * The call of the application ends with an exception. Its transaction decides what remains of
   * it.
   */
  CALL_FAILED,

  // from user code to the BPMS, after the commit

  /**
   * The outbox handed the operation out.
   */
  DISPATCHED_FROM_OUTBOX,

  /**
   * The operation goes to the adapter now, which calls its BPMS.
   */
  HANDED_TO_ADAPTER,

  /**
   * The adapter came back without a failure.
   */
  ADAPTER_RETURNED,

  /**
   * There was nothing left to do, so the BPMS was not called.
   */
  DISPATCH_SKIPPED,

  /**
   * The dispatch ended with an exception. The outbox decides whether it repeats the operation.
   */
  DISPATCH_FAILED,

  // from the BPMS to user code and back

  /**
   * An adapter handed over a task, the start of a workflow or its end.
   */
  DELIVERED_BY_ADAPTER,

  /**
   * No method wants this delivery, so none is called.
   */
  DELIVERY_SKIPPED,

  /**
   * The BPMS repeated a delivery which was processed before. It gets the recorded outcome, and
   * no method is called.
   */
  ANSWERED_FROM_RECORD,

  /**
   * The workflow aggregate was read.
   */
  AGGREGATE_LOADED,

  /**
   * The method of the application is called now.
   */
  CALLING_USER_CODE,

  /**
   * The method of the application came back.
   */
  USER_CODE_RETURNED,

  /**
   * The method of the application threw an exception. A <code>TaskException</code> is a BPMN
   * error and no failure.
   */
  USER_CODE_THREW,

  /**
   * The adapter gets the outcome and tells it to its BPMS.
   */
  ADAPTER_ANSWERED,

  /**
   * The adapter gets an exception instead of an outcome, and what the delivery wrote was rolled
   * back.
   */
  DELIVERY_FAILED

}
