### VanillaBP says nothing at INFO during normal work, and DEBUG shows every step of an action

**What was wrong.** VanillaBP wrote lines at INFO which an application never asked for: a repeated
delivery, an operation whose BPMS was still catching up, a task reported as canceled, the end of a
workflow without an aggregate. An application which wanted a clean log had to set `io.vanillabp` to
WARN. And DEBUG did not help who wanted to know what happened to one workflow. The lines were written
one by one, over the years, and nobody had planned them as one trail.

**The levels.** After the start, nothing is at INFO. What somebody has to act on is a WARN or an ERROR,
and stays one. A start may say a few lines at INFO, and one of them names per workflow module what was
deployed and to which adapters. A line per BPMN process, per task or per method is DEBUG. The line of
decision 109 about unchecked start messages stays at INFO, because it belongs to the start. The BPMS
double keeps its INFO lines, because decision 33 made them a contract of a test tool.

**The trail.** Each step between user code and the BPMS is one DEBUG line. It starts with the name of
the step. The core names its steps in `CoreStep`. The integration SPI names the ones between an adapter
and its BPMS in `BpmsStep`, and an adapter or an extension may bring more by implementing `TrailStep`.
The step of an election says where its answer comes from: a row, the cache, or the adapters asked in turn.
All lines go to one logger, `io.vanillabp.trail`. So the trail can be read without every other DEBUG
line of VanillaBP, and `io.vanillabp` switches both on.

**The outbox.** Only a store knows what becomes of an entry, so the store writes it, in `OutboxStep`: an
operation was planned, it replaced an older one, it was discarded, it waits for the first poll, it is
due again after a failure, or it is blocked. A trail which ends at a failed dispatch helps nobody. The
store and not the core says that an operation was planned, because an extension writes into the outbox
without the core. `OutboxTrail` holds the words, so all stores say the same. An application with a store
of its own calls it too. If it does not, the store works as before, and the trail has a gap there.

**The context.** `LogContext` sets the MDC keys around every delivery, every call of the
`ProcessService` and every phase-two dispatch. Each line of the trail repeats the values, because many
log patterns do not print the MDC. There is no key for the business key: decision 69 says that it is
the id of the workflow aggregate.

**What a line must not say.** Ids and names only. The value of an attribute or of a process variable
may be personal data, and a log is copied to places which nobody chose for such data. So the item of a
multi-instance element is described by its type, and a failure by the class of its exception.

**The correlation id of a message is the exception.** It may be the value of a process variable, and the
trail names it. Without it, nobody can search for a message which did not arrive. The application chooses
that value. It is rarely a real business value, and it should never be one which needs protection. The
documentation says so to whoever chooses it.

**What it costs.** Without DEBUG, a delivery and a call set ten MDC keys, and no line is built. The
iteration is read from the adapter only where the deployed model says that the task iterates, where the
process is called by another one, or where somebody reads the trail. An embedded engine may have to
query its database for it, and most tasks iterate nowhere.

**Compatibility.** Nothing an adapter implements has changed. An adapter which writes no step leaves a
gap between `HANDED_TO_ADAPTER` and `ADAPTER_RETURNED`, and before `DELIVERED_BY_ADAPTER`.

The types are in the integration SPI and not in the adapter SPI, because an extension writes into the
same trail and sees only the integration SPI and its own (decision 149).

Referred to by: `migration-adapter/README.md` (the trail of an action).
