### A called process with an aggregate of its own ignores the id of its caller, and the adapter keeps its own id away from the caller

An addendum to decisions 69 and 124.

**What was wrong.** A call activity may call a process which is the `bpmnProcess` of a workflow
service of its own. Such a process has a workflow aggregate of its own, so its
`@WorkflowStartedByBpms` method has to build one. A BPMS which keeps the id of the aggregate in a
variable hands that variable to the called process when the call activity hands over all variables.
Camunda 8 does so by default. Where both aggregates name their id attribute alike, usually `id`, the
core read the caller's id as the name of the called workflow, found no such aggregate and refused
the start. When the called process ends, Camunda 8 copies its variables back by default, and then its
id replaces the one of the caller.

**On the way down, the core ignores the id of the caller.** A variable holds the caller's id in one of
two cases:

- The adapter names the calling workflow with `BpmsInitiatedStartContext#getCallingWorkflow()`, the
  value of the variable is that workflow's id, and the two processes work on different aggregates.
  This holds even if an aggregate of the called process has the same id by chance.
  The adapter names the workflow module of the caller as well. A caller of another module never shares
  the aggregate.
- The adapter names no id of a caller, no aggregate of the called process has the id, and an aggregate of
  another workflow service of this application has it. This is a guess, so a WARN names the id and what
  was made of it.

The start then counts as an unnamed one, and the application builds the aggregate. The adapter writes
the new id over the inherited one, as for every unnamed start. Every other name which no aggregate has
is refused as before.

**What still counts as a name.** An id which differs from the caller's and which an aggregate of the
called process has: the caller may prepare the aggregate and hand its id over. An id of a caller on the
same aggregate. And a business key, because no BPMS hands one over by itself. Somebody modelled it.

**What the core cannot see.** Without `getCallingWorkflow()`, and with numbers as ids on both sides, the
caller's id can be the id of an unrelated aggregate of the called process. The core cannot tell this
from a start through `ProcessService`. The called workflow would run on the wrong aggregate, and no
message says so. So an adapter which can name the caller has to, and one which cannot has to keep the
id away from the called process in the deployed model.

The guess of the second case can be wrong as well. Somebody starts the process past VanillaBP under a
number which nothing in the called process has, and an unrelated aggregate has that number. Before, such
a start was refused. Now the application builds an aggregate, and only the WARN shows it. Where the
adapter names the id of the caller, the core does not guess. A caller without an id does not switch the
guess off: a process which VanillaBP does not run may hand over the id of the workflow which called it.

**On the way up, only the adapter can protect the id of the caller.** The BPMS copies the variables
without a job or a listener of the caller, so the core hears nothing of it. An adapter whose BPMS copies
variables back changes the call activity while it deploys the model, for a called process on another
aggregate (`workflowsShareTheWorkflowAggregate` answers `false`). The core helps where it happened
anyway. If the next task of the caller carries an id which an aggregate of another workflow service has,
`DeliveryOfAnUnknownWorkflowException` says so, instead of sending the reader to another application.
That is a hint after the fact: with numbers as ids, the caller may have an aggregate with that id, and
then nothing is refused.

**Rejected.** Ignoring the variable in every called process: it breaks a caller which hands over the id
of an aggregate it prepared. Asking the application to rename the id attribute, or to change its model:
the default mapping of a BPMS must not decide whether a workflow starts.

Where this is referred to: javadoc of `BpmsInitiatedStartExecution` and
`BpmsInitiatedStartContext#getCallingWorkflow`, `migration-adapter/ADAPTER-AUTHORS.md`. Tests:
`BpmsInitiatedStartTest` (core) and `ACalledProcessIgnoresTheIdOfItsCallerTest` (Spring Boot and
Quarkus).
