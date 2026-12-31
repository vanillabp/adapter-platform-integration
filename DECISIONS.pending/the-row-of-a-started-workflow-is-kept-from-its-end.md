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
a workflow the BPMS does not know goes. Where the BPMS does not respond, the row stays and the question
comes again after a day. An hour would ask a BPMS which is down for long twenty-four times a day. A whole
period would keep the row of an ended workflow for a second month.

**Where nobody can ever answer, the row goes as in 2.0,** once the period passed since the start. That is
an adapter which cannot find workflows at all, such as the one of the Process-Engine-API. And it is an
adapter or a BPMN process which is not part of the application any more, for example after an
application moved to another BPMS and dropped the old adapter. Keeping such rows was tried first. They
would pile up without end, and every one of them would be looked at every day. An open task in the log
still keeps the row, and a reported end still counts from the end.

"Not part of the application any more" is concluded only while the application is up. While it starts or
stops, an adapter or a process may be missing which belongs to it. Then no row without an end is looked at.

**No row holds up the ones after it.** One run looks at a limited number of rows, the oldest first. So
every row it looked at is deleted or put off. A row its workflow aggregate keeps is put off for a week:
each look costs a read of the application's database, and a whole period would keep the row for another
month after the aggregate is gone. An adapter is not asked any more in a run after three failures in a
row. Giving up after the first one was tried, and one row whose question always failed then held up every
other row of its adapter. A row whose question failed is due a little after the ones put off with it, so
it does not come first the next time.

**No change of the schema.** `TASK_CLOSED_AT` was empty in such a row and holds the end now.
`LAST_SEEN_AT` is what the period counts from, as before. `RECORDED_AT` stays the start of the workflow,
because the re-dispatch of a start and extensions read it as that. So the rows of 2.0 take the same path.

**One node asks.** The cleanup runs on every node. Before it asks about a row, a node moves
`LAST_SEEN_AT` under a condition, and the write tells it whether it was the first. A lease of its own would
have needed a table for the applications which have none.

**The write of an end does not cost the application its transaction.** For a remote BPMS it happens after
the work of the application, in a transaction of its own (decision 131). A lost end costs one question
later. For an embedded BPMS it belongs to the transaction which ends the workflow.

**An end which may still be rolled back is not written.** An engine which runs in the application but
commits on its own, such as Camunda 7 on a data source of its own, reports the end before its commit. If
that commit fails, the workflow runs on, but its row would count as ended and be deleted without a
question. The platform cannot tell such an engine from a remote BPMS, so the adapter says it
(`WorkflowEndedContext#mayStillBeRolledBack`). The BPMS is then asked once the period passed. That costs one
question per workflow and period, and the answer is right.

`vanillabp.delivery.release-on-workflow-end` releases no records of such an engine, for the same reason. After
a rollback a task may be delivered again. Without its record the method of the application would run a second
time. The retention deletes these records. The hint of the BPMS election is still marked as ended. If that
was too early, it costs one more election and nothing else.

**What stays as it is.** `keep-workflow-start-while-aggregate-exists` decides on top of this. A
`TaskDeliveryLog` of an application keeps its rows as before, because the new method has a default.

**The price.** Without a known end, a workflow costs its BPMS one question per period. And on an adapter
which cannot find workflows, a workflow which runs longer than the period still loses its row while it
runs, unless the log holds an open task of it.

Referred to by: `migration-adapter/README.md` (how long a start row is kept), the javadoc of
`ExpiredWorkflowStarts`.
