### The row of a started workflow is kept from the end of the workflow

An addendum to decision 108.

**What was wrong.** `vanillabp.delivery.workflow-start-retention` counted from the start, because
VanillaBP is not told the end of every workflow. A workflow which ran longer than the period lost its row
while it ran. And shortly after its end nobody knew its id any more, so a change of its aggregate could
not be reported. What a user expects is that the period counts from the end.

**Where the end is known, the BPMS is never asked.** An adapter reports the end where somebody wants it,
and an extension reports one it heard of by itself (`WorkflowElection#reportWorkflowEnd`). The end is
written into the row, and the period counts from it. A listener is not attached for the sake of this row.
It would cost every workflow something, and the question below costs one request per workflow and period.

**Where it is not known, the row is looked at once its period passed.** An open task in the log proves
that the workflow runs. Otherwise the adapter named by the row is asked. A workflow which runs keeps its
row for another period. One which ended keeps it for one more period, counted from the answer. The row of
a workflow the BPMS does not know goes. Where nobody can answer, the row stays and the question comes
again after a day. An hour would ask a BPMS which is gone for good twenty-four times a day. A whole period
would keep the row of an ended workflow for a second month.

**No change of the schema.** `TASK_CLOSED_AT` was empty in such a row and holds the end now.
`LAST_SEEN_AT` is what the period counts from, as before. `RECORDED_AT` stays the start of the workflow,
because the re-dispatch of a start and extensions read it as that. So the rows of 2.0 take the same path.

**One node asks.** The cleanup runs on every node. Before it asks about a row, a node moves
`LAST_SEEN_AT` under a condition, and the write tells it whether it was the first. A lease of its own would
have needed a table for the applications which have none.

**The write of an end does not cost the application its transaction.** For a remote BPMS it happens after
the work of the application, in a transaction of its own (decision 131). A lost end costs one question
later. For an embedded BPMS it belongs to the transaction which ends the workflow.

**What stays as it is.** `keep-workflow-start-while-aggregate-exists` decides on top of this. A
`TaskDeliveryLog` of an application keeps its rows as before, because the new method has a default.

**The price.** An adapter which cannot find workflows, such as the one of the Process-Engine-API, never
answers. Its rows stay until an end is reported. Before, they went after thirty days.

Referred to by: `migration-adapter/README.md` (how long a start row is kept), the javadoc of
`ExpiredWorkflowStarts`.
