### A call of the application which comes twice is done once, in a store which knows no workflow

**What was wrong.** VanillaBP remembers the task deliveries it processed. The application's own ways in had
nothing like that. An HTTP client which repeats a request started a second workflow, and a message which
a broker delivers again was correlated twice.

**What.** An application injects `IdempotentCalls`. It gives a call a key, and the key is reserved in the table
`VANILLABP_IDEMPOTENT_CALL` or in the collection `vanillabp-idempotent-calls`. A repetition finds the key and
does not do the work again.

**Not the delivery log.** An application could have injected `TaskDeliveryLog`. Its rows need a workflow module
and a BPMN process, and an API call knows neither. The end of a workflow may delete the rows of its
aggregate, so a late repetition would start the workflow again. And its retention follows how long a BPMS
repeats a delivery, which has nothing to do with how long a caller of an API repeats a request. So the keys
have a store and periods of their own. Only the timer is shared.

**Two periods, because two kinds of caller repeat a call.** A key of the application is kept for 24 hours
(`vanillabp.idempotency.retention`), which is what an API usually offers. That is too short for a task. A
task fails on Friday after the card was charged, its retries are used up, and somebody resolves the
incident on Monday. With 24 hours the key would be gone, and the card would be charged again although the
call says `AT_MOST_ONCE`. So a key which VanillaBP built is kept for 30 days
(`vanillabp.idempotency.task-retention`). The promise holds as long as the key is kept, and the javadoc says
so. The prefix of the key decides, and not the method which was called, because a thread of the
application may hand in a key of `keyOf`. So a hashed key keeps the prefix.

**Two different keys never become one row.** Some databases take two texts for equal which are not. MySQL and
SQL Server ignore upper and lower case by default, MySQL ignores accents too, a column in a code page loses
characters, and several databases ignore spaces at the end, whatever the collation says. The work of the
second call would be skipped without a word. So only a key of visible ASCII characters without a space at
its end is stored as it is. Every other key is stored as its hash. Upper and lower case are left, and there
the column has a binary collation on MySQL, MariaDB and SQL Server. Hashing every key with a capital letter
was not chosen, because nobody could read the table any more. The other databases compare byte by byte,
unless somebody created the database with another rule. That is an assumption for Oracle and DB2: nothing
here runs on them, nor on MySQL and SQL Server.

**No result is stored.** VanillaBP would have to write objects of the application in some format and read them
back after the class changed. The application reads its answer again. Where that is not possible, this
feature does not fit, and the javadoc says so.

**The caller names the guarantee.** A reservation in the running transaction is right for work which commits with
it. For a call which leaves the database it is not: a rollback deletes the key, and the card is charged
again. A reservation in a transaction of its own has the opposite gap. A crash after it loses the call. No
default is right for both, so there is none. The names say what the caller gets, `AT_LEAST_ONCE` and
`AT_MOST_ONCE`, and not which transaction is used.

**A key does not outlive its failed work.** With `AT_LEAST_ONCE` the key is a row of the running transaction, and
not every failure rolls that back. The application may catch it, and VanillaBP itself commits after a BPMN
error. The key would then stay without its work, and every later call would be skipped. So `once` and
`onceForKey` delete the key again where the work throws. Only the call which inserted it does that. If the
delete fails as well, the database ended the transaction, and nothing can commit. `firstTime` cannot know
that the work failed, and its javadoc says so. With `AT_MOST_ONCE` the key stays, because nobody knows how far
the work got.

**The key of a task.** In a method which VanillaBP calls, it builds the key itself: from the workflow module, the
BPMN process, the id of the aggregate, the element, the iterations, the event, a value of the adapter, and
the name which the application gives the call. The value of the adapter is
`TaskInvocationContext#getRepetitionId`. It stays the same when the BPMS repeats the task, and is new in the
next round of a loop. Its default is the delivery id.

The activation id of decision 23 was not taken. It tells two rounds apart, but Camunda 7 makes a new one
after a rollback, so a retry would charge the card again. The delivery id alone was not enough either. An
embedded engine on the database of the application reports none on purpose, because reporting one switches
on the delivery log. Two rounds of a loop would have had the same key there, and the work of round two would
have been skipped without a word. The id of the engine's job fits, and it is reported by the new method.

**Where there is no such value, it is said.** A skipped call then writes a WARN and names the way out, which is to
put the round into the name. With `AT_LEAST_ONCE` a key which is there proves that the task ran before and
committed. With `AT_MOST_ONCE` nobody can tell a retry from a round, so some of those lines are about a
retry. That is better than silence.

**One name twice in one method is refused.** A loop over three items which all use the name "charge" would charge
one card. The method gets an exception instead, already at the first test.

**Bound to the thread.** The running call is a `ThreadLocal`, like the activation of decision 23. A parameter would
show up in the signature of every method. In a thread of the application there is no context, and the call
fails. It does not fall back to a key which is a little less exact. `IdempotentCalls#keyOf` is handed over
instead.

**An extension names its event.** The methods of an extension have a key only where the extension passes
`HandlerCall.Builder#eventId`. Without it, two updates of one user task would share a key.

**A lost race ends the transaction.** Two calls with one key both pass the read. The second insert meets the unique
key, and its transaction has to roll back. There is no savepoint behind the insert, unlike in the delivery
log (decision 131). The other call won, so everything this transaction did has to go.

The second insert may also give up before the first transaction ends, because the database limits how long it
waits. That is the same answer, `SameCallIsRunningException`, and an API answers 409. A call with
`AT_MOST_ONCE` gets it too, if a call with `AT_LEAST_ONCE` holds the key. It is not a repetition, because the
first call may still roll back. It reserved nothing, so nothing is lost.

**Nobody pays who does not use it.** The beans exist only where the application injects one. Otherwise there is no
table, no line in the log and no statement. So `vanillabp.outbox.create-schema: false` with a missing table
does not end the start here, unlike for the other tables. The start shows the DDL, and the first call fails.

**MongoDB without a transaction.** Where no MongoDB transaction covers the key, it is written at once and
deleted after a rollback, as in the delivery log. That is the case without a replica set, and on Quarkus
with the plain client. If the process dies in between, the key stays although the work is lost. And a second
call sees the key while the first one may still roll back, so it counts as a repetition. So `AT_LEAST_ONCE` is best effort there, and the texts for users say so.

**What it does not do.** The reservation is a row in the database of the application. It says nothing about the other
side of a remote call. A callee which accepts an idempotency key gets `keyOf` and closes that gap.

Referred to by: javadoc of `RunningCall` and of `TaskInvocationContext#getRepetitionId`, and
`migration-adapter/README.md`, the section about calls of the application which come twice.
