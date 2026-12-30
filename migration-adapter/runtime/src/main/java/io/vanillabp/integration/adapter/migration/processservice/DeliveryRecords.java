package io.vanillabp.integration.adapter.migration.processservice;

import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import io.vanillabp.integration.adapter.migration.config.AdapterProperties;
import io.vanillabp.integration.adapter.migration.config.DeliveryProperties;
import io.vanillabp.integration.adapter.migration.config.MigrationAdapterProperties;
import io.vanillabp.integration.adapter.migration.observability.CoreStep;
import io.vanillabp.integration.adapter.migration.observability.VanillaBpMetrics;
import io.vanillabp.integration.adapter.migration.workflowtask.TaskDeliveryIdentity;
import io.vanillabp.integration.adapter.migration.workflowtask.TaskDeliveryKey;
import io.vanillabp.integration.adapter.spi.MigratableProcessService;
import io.vanillabp.integration.adapter.spi.WorkflowAwareness;
import io.vanillabp.integration.adapter.spi.workflowtask.DeliveryOfAnUnknownWorkflowException;
import io.vanillabp.integration.adapter.spi.workflowtask.TaskInvocationContext;
import io.vanillabp.integration.adapter.spi.workflowtask.TaskKind;
import io.vanillabp.integration.adapter.spi.workflowtask.WorkflowTaskOutcome;
import io.vanillabp.integration.extension.spi.resolver.TaskDeliveryLogResolver;
import io.vanillabp.integration.spi.Election;
import io.vanillabp.integration.spi.PhaseOperation;
import io.vanillabp.integration.spi.PhaseTwoCall;
import io.vanillabp.integration.spi.TaskDelivery;
import io.vanillabp.integration.spi.TaskDeliveryLog;
import io.vanillabp.integration.spi.observability.DebugTrail;
import io.vanillabp.integration.spi.startup.StartupTopic;
import lombok.extern.slf4j.Slf4j;

/**
 * What VanillaBP remembers about the task deliveries of ONE BPMN process. A record is
 * written in the transaction which also saves the workflow aggregate. It answers three
 * questions which nothing else can answer.
 * <ul>
 * <li>Was this delivery processed before? A BPMS which never learned the result of a
 * delivery hands the task out again. The record keeps the <code>&#64;WorkflowTask</code>
 * method from running a second time. The recorded outcome is reported instead.</li>
 * <li>How long has a task which a <code>&#64;TaskId</code> handler left open been waiting?
 * The record was written when the handler ran. So the time between its timestamp and now IS
 * the age of the open task.</li>
 * <li>Which BPMS holds a task which the application names? The record says which adapter
 * delivered it. That saves the election one round trip per operation.</li>
 * </ul>
 * Only the first of the three is the deduplication. It used to decide whether the other two
 * were written down at all. An adapter which reports no delivery ID got no row. So nobody
 * could read back which BPMS held the task, or which kind of id its id was. Now such a
 * delivery gets a row of its own, which takes no part in the deduplication
 * ({@link #identityOf(TaskInvocationContext)}).
 * <p>
 * The store behind all of this is a {@link TaskDeliveryLog} of the application, resolved for
 * the workflow aggregate. There may be none. An application whose adapters never repeat a
 * delivery needs no store. And one which has not configured a store behaves like every
 * VanillaBP before the records existed: at-least-once, and the rule to base business
 * decisions on the aggregate's state covers the case. Every method here answers that way
 * where no store is available. {@link #validateAtStartup(List)} says once at startup what
 * is given up.
 * <p>
 * The adapters are passed in and not held, the same way as {@link WorkflowLocator} takes
 * them. This helper is about the records. Which adapters serve a BPMN process is the
 * business of the process service.
 * <p>
 * One instance belongs to one BPMN process, and it WRITES under that id. The two reads about
 * a task which the application names look further. A task of a secondary process was
 * delivered to the instance of THAT id, but every {@code ProcessService} call reaches the
 * primary one. So they ask for each id which the workflow service serves, the own id first
 * ({@link #setBpmnProcessIdsToReadUnder(List)}).
 */
@Slf4j
public final class DeliveryRecords {

  /**
   * The words of the warning about a BPMN process whose adapter may deliver a task twice,
   * while no delivery log is there to notice it.
   * <p>
   * It is public so that a test of an adapter reads the words from here (see decision 105 in
   * the repository's DECISIONS.md). Then a changed text changes no adapter test, and a
   * renamed constant breaks its build.
   */
  public static final String NO_DELIVERY_LOG = "no TaskDeliveryLog is available";

  /**
   * The words of the notice about open tasks which an adapter holds and the delivery log has
   * no record of. The number of tasks stands in front of them.
   * <p>
   * Public for adapter tests, see {@link #NO_DELIVERY_LOG}. A test which asserts that the
   * notice is NOT given reads the words from here. Then a changed text does not make that
   * assertion pass by accident.
   */
  public static final String OPEN_TASKS_WITHOUT_A_RECORD = "open task(s) of this BPMN process which VanillaBP has "
      + "no record of";

  /**
   * How many open tasks are remembered as reported. It is a limit and not a growing set. The
   * entry is a hint, and forgetting one costs one repeated WARN.
   */
  private static final int REPORTED_TASK_AGES = 1000;

  private final String workflowModuleId;

  private final String bpmnProcessId;

  /**
   * The BPMN process ids under which a record of this workflow may be, this instance's own id
   * first. The process service sets it once the platform integration told it which processes
   * its workflow service serves. Until then the own id is the whole list.
   */
  private volatile List<String> bpmnProcessIdsToReadUnder;

  private final Class<?> workflowAggregateClass;

  /**
   * The bound <code>vanillabp.*</code> tree. Deduplication and the maximum age of an open
   * task can be set per workflow module, workflow and task.
   */
  private final MigrationAdapterProperties properties;

  /**
   * Resolves the store used for this aggregate. The platform integration provides it. It may
   * be <code>null</code> (tests). Then deliveries are not deduplicated.
   */
  private final TaskDeliveryLogResolver resolver;

  /**
   * The store resolved for this aggregate. It is <code>null</code> until it is resolved, at
   * startup in {@link #validateAtStartup(List)}, or lazily as a safety net.
   */
  private volatile TaskDeliveryLog taskDeliveryLog;

  /**
   * Whether the message "deliveries are not deduplicated" was logged already. It names a
   * gap in the configuration, and one line per delivery would bury it.
   */
  private final AtomicBoolean missingDeliveryLogReported = new AtomicBoolean();

  /**
   * Where a finding of these records goes, so that the whole start says it once.
   */
  private final io.vanillabp.integration.adapter.migration.startup.StartupFindings findings;

  /**
   * What the application counts about its deliveries. The process service hands it over
   * once the platform integration knows it.
   */
  private volatile VanillaBpMetrics metrics = VanillaBpMetrics.NONE;

  /**
   * What the adapters said about the versions of their BPMN processes. The registry of the
   * workflow tasks hands it over once it registered this process. It is <code>null</code>
   * until then, and in a test which builds a process service on its own. Then nothing is
   * said about a missing version, and every version counts as one which may never come.
   */
  private volatile io.vanillabp.integration.adapter.migration.workflowtask.ProcessVersions processVersions;

  /**
   * The adapters which were already named for writing a row without a version, although they
   * keep a catalog. So the WARN comes once per adapter of this BPMN process, not once per
   * row.
   */
  private final Set<String> adaptersReportedForAMissingVersion = java.util.concurrent.ConcurrentHashMap
      .newKeySet();

  private final Map<String, Boolean> reportedTaskAges = Collections
      .synchronizedMap(new LinkedHashMap<String, Boolean>(16, 0.75f, true) {

        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(
            final Map.Entry<String, Boolean> eldest) {

          return size() > REPORTED_TASK_AGES;

        }

      });

  /**
   * Built by the {@link MigrationProcessService} of this BPMN process, in its constructor.
   * The store is NOT resolved here. It is a bean of the application, and asking for it while
   * the beans are being built would be too early. So it is resolved at the first use, and
   * kept from then on ({@link #resolveLog()}).
   *
   * @param workflowModuleId The workflow module the records belong to
   * @param bpmnProcessId The BPMN process the records belong to
   * @param workflowAggregateClass The workflow aggregate whose store holds the records. The
   *          message about a missing store names it
   * @param properties The bound configuration, may be <code>null</code> in tests
   * @param resolver Resolves the store for the aggregate, may be <code>null</code>
   */
  public DeliveryRecords(
      final String workflowModuleId,
      final String bpmnProcessId,
      final Class<?> workflowAggregateClass,
      final MigrationAdapterProperties properties,
      final TaskDeliveryLogResolver resolver) {

    this.workflowModuleId = workflowModuleId;
    this.bpmnProcessId = bpmnProcessId;
    this.bpmnProcessIdsToReadUnder = List.of(bpmnProcessId);
    this.workflowAggregateClass = workflowAggregateClass;
    this.properties = properties;
    this.resolver = resolver;
    this.findings = MigrationAdapterProperties.startupFindingsOf(properties);

  }

  /**
   * Where a record of this workflow may be looked for, beyond this instance's own BPMN
   * process id.
   * <p>
   * A record is written under the id of the process which DELIVERED the task. For a task of
   * a secondary process that is the secondary id. But the application completes that task on
   * the primary process service. So reading only the own id found no record for such a
   * task. The operation paid for a probe of the adapter which it did not need, and the row
   * which nobody found stayed open.
   *
   * @param bpmnProcessIds The ids to read under, the own id first. <code>null</code> or an
   *          empty list means the own id alone again
   */
  public void setBpmnProcessIdsToReadUnder(
      final List<String> bpmnProcessIds) {

    this.bpmnProcessIdsToReadUnder = (bpmnProcessIds == null) || bpmnProcessIds.isEmpty()
        ? List.of(bpmnProcessId)
        : List.copyOf(bpmnProcessIds);

  }

  /**
   * Hands over what to count into. The process service does it once the platform
   * integration told it. A <code>null</code> becomes {@link VanillaBpMetrics#NONE} and not an
   * error, because an application without a metrics backend is the normal case.
   *
   * @param metrics What to count into, never <code>null</code>
   */
  public void setMetrics(
      final VanillaBpMetrics metrics) {

    this.metrics = metrics == null
        ? VanillaBpMetrics.NONE
        : metrics;

  }

  /**
   * Hands over what the adapters said about the versions of their BPMN processes. It decides
   * whether a row without a version is a defect worth a WARN. And it decides what a reader of
   * the start of a workflow is told about an empty version.
   *
   * @param processVersions What the adapters registered while they wired their BPMN
   */
  public void setProcessVersions(
      final io.vanillabp.integration.adapter.migration.workflowtask.ProcessVersions processVersions) {

    this.processVersions = processVersions;

  }

  /**
   * The identity under which this delivery is remembered, or <code>null</code> where nothing
   * at all is remembered about it
   * (<code>vanillabp.adapters.&lt;id&gt;.deduplicate-deliveries</code> switched off).
   * <p>
   * The property is the one case where no row is written. It says that the handlers of this
   * application are idempotent themselves, and the BPMS behind it may well repeat a
   * delivery. Every repetition would add a row which names the same task. Whoever reads the
   * open work of a workflow would read that task as many times as the BPMS handed it out. An
   * adapter which reports no delivery ID is the other case, and it gets a row. It repeats
   * nothing, so one delivery is one row (see
   * {@link TaskDeliveryKey#of(String, String, TaskInvocationContext)}).
   *
   * @param context The invocation context of the delivery
   * @return The identity of the delivery or <code>null</code>
   */
  public TaskDeliveryIdentity identityOf(
      final TaskInvocationContext context) {

    return deduplicates(context.getAdapterId(), context.getTaskDefinition())
        ? TaskDeliveryKey.of(workflowModuleId, bpmnProcessId, context)
        : null;

  }

  /**
   * Whether deliveries of the given adapter are deduplicated for the given task (this can be
   * set per workflow module, workflow and task). The default is <code>true</code>. A delivery
   * whose adapter is not named at all is not deduplicated. Then neither the configuration nor
   * the delivery key could be tied to a BPMS.
   *
   * @param adapterId The ID of the adapter delivering the task or <code>null</code>
   * @param taskDefinition The task definition delivered
   * @return Whether to remember this delivery
   */
  private boolean deduplicates(
      final String adapterId,
      final String taskDefinition) {

    if ((adapterId == null) || (properties == null)) {
      return false;
    }
    final var configured = properties
        .resolveForAdapter(
            workflowModuleId,
            bpmnProcessId,
            taskDefinition,
            adapterId,
            AdapterProperties::getDeduplicateDeliveries);
    return (configured == null) || configured;

  }

  /**
   * The store with the records of this aggregate, resolved once and kept.
   *
   * @return The store or <code>null</code> where the application has none
   */
  public TaskDeliveryLog resolveLog() {

    if ((taskDeliveryLog == null) && (resolver != null)) {
      taskDeliveryLog = resolver.resolveFor(workflowAggregateClass);
    }
    return taskDeliveryLog;

  }

  /**
   * States once that deliveries of this BPMN process are not deduplicated, and how to change
   * that. It is also the answer to "why did my handler run twice?". The message is the first
   * thing to look for then.
   *
   * @param adapterId The ID of an adapter which may repeat a delivery
   */
  public void reportMissingLog(
      final String adapterId) {

    if (!missingDeliveryLogReported.compareAndSet(false, true)) {
      return;
    }
    findings
        .warn(
            io.vanillabp.integration.spi.startup.StartupTopic.CODE,
            "process '%s' of workflow module '%s', adapter '%s'"
                .formatted(bpmnProcessId, workflowModuleId, adapterId),
            """
                This adapter may deliver a task of this BPMN process more than once, but %s \
                for aggregate '%s' - a repeated delivery will run the @WorkflowTask method again. \
                To solve this either
                %s
                - define your own bean implementing io.vanillabp.integration.spi.TaskDeliveryLog \
                (assign it to specific aggregates via a \
                io.vanillabp.integration.spi.TaskDeliveryLogAware bean), or
                - set 'vanillabp.adapters.%s.deduplicate-deliveries' to 'false' to state that \
                the handlers of this application are idempotent themselves."""
                .formatted(
                    NO_DELIVERY_LOG,
                    workflowAggregateClass.getName(),
                    resolver == null
                        ? "- provide a TaskDeliveryLogResolver (platform integration), or"
                        : resolver.remediesDescription(),
                    adapterId));

  }

  /**
   * The outcome with which a repeated delivery is answered, so that the
   * <code>&#64;WorkflowTask</code> method does not run a second time.
   * <p>
   * A record found under the key is a repetition only where it names the same workflow
   * aggregate and, where both name one, the same workflow. A record of another aggregate or
   * another workflow means that the BPMS handed out an id which it had handed out before. A new or reset BPMS does that, while the delivery log still holds
   * the records of the old one. Answering such a delivery from the record would skip the
   * handler of a task which never ran. So the delivery fails, and the BPMS keeps the task
   * open, and an ERROR says how to clean up the delivery log.
   *
   * @param deliveryLog The store to ask
   * @param deliveryKey The identity of the delivery
   * @param context The invocation context of the repeated delivery
   * @return The recorded outcome, empty where this delivery was not processed before
   * @throws IllegalStateException If the record under this key belongs to another workflow
   *           aggregate or another workflow
   */
  public Optional<WorkflowTaskOutcome> answerToARepeatedDelivery(
      final TaskDeliveryLog deliveryLog,
      final String deliveryKey,
      final TaskInvocationContext context) {

    final var recorded = deliveryLog
        .recordedDelivery(deliveryKey)
        .map(delivery -> refuseTheDeliveryOfAnotherWorkflow(delivery, context))
        .flatMap(delivery -> recordedOutcomeOf(deliveryLog, delivery, context));
    if (recorded.isEmpty()) {
      return recorded;
    }
    DebugTrail.step(CoreStep.ANSWERED_FROM_RECORD, "{}", recorded.get().kind());
    log.debug(
        "Skipping the repeated delivery of task '{}' (BPMN process '{}' of workflow module "
            + "'{}', aggregate '{}'): it was processed before, reporting the recorded outcome "
            + "{} again",
        context.getTaskDefinition(),
        bpmnProcessId,
        workflowModuleId,
        context.getWorkflowAggregateId(),
        recorded.get().kind());
    metrics
        .taskRedeliveryDeduplicated(
            context.getAdapterId(),
            workflowModuleId,
            bpmnProcessId,
            context.getTaskDefinition());
    return recorded;

  }

  /**
   * Passes the record on where it belongs to the workflow of this delivery, and fails the
   * delivery where it belongs to another one.
   * <p>
   * The delivery id only has to be unique within one BPMS, and only for as long as the BPMS
   * keeps its own database. A new Camunda 8 cluster counts its job keys from the same start
   * value again. A restored backup sets the counter back. A Camunda 7 engine whose database
   * was emptied does the same with its ids. The delivery log of the application keeps its
   * records through all of that. So a key can find a record which another task wrote.
   * <p>
   * A real repetition is a delivery of the same task of the same workflow. So the record
   * names the same aggregate, and it names the same workflow id where the adapter reports
   * one. The aggregate is compared first, because every adapter names it. The workflow id
   * catches what the aggregate cannot: a second workflow of the same aggregate, started
   * after the BPMS was reset while the records of the first one are still there. An adapter
   * which names no workflow leaves that case open.
   * <p>
   * The delivery fails instead of running the handler, and the old records are not deleted.
   * See decision 142 in the repository's DECISIONS.md for why. A record without an aggregate or
   * without a workflow id gives nothing to compare for that value, so it passes that check as
   * before.
   *
   * @param delivery The record found under the key of this delivery
   * @param context The invocation context of this delivery
   * @return The record, if it names the aggregate and the workflow of this delivery
   * @throws IllegalStateException If the record names another workflow aggregate or another
   *           workflow
   */
  private TaskDelivery refuseTheDeliveryOfAnotherWorkflow(
      final TaskDelivery delivery,
      final TaskInvocationContext context) {

    final var recordedAggregateId = delivery.workflowAggregateId();
    if (bothNameADifferentValue(recordedAggregateId, context.getWorkflowAggregateId())) {
      failTheDeliveryWhichMetAnOldRecord(
          delivery,
          context,
          "ANOTHER workflow aggregate '%s'".formatted(recordedAggregateId));
    }
    final var recordedWorkflowId = delivery.workflowId();
    if (bothNameADifferentValue(recordedWorkflowId, context.getWorkflowId())) {
      failTheDeliveryWhichMetAnOldRecord(
          delivery,
          context,
          "ANOTHER workflow '%s' of the same workflow aggregate (this delivery belongs to workflow '%s')"
              .formatted(recordedWorkflowId, context.getWorkflowId()));
    }
    return delivery;

  }

  /**
   * Whether two values say something different. A missing value says nothing, so it never
   * differs.
   */
  private static boolean bothNameADifferentValue(
      final String recorded,
      final String delivered) {

    return (recorded != null) && (delivered != null) && !recorded.equals(delivered);

  }

  /**
   * Logs why a delivery whose key found the record of another workflow fails, and fails it.
   *
   * @param delivery The record found under the key of this delivery
   * @param context The invocation context of this delivery
   * @param whatTheRecordBelongsTo The workflow aggregate or the workflow the record names, as
   *          the message says it
   * @throws IllegalStateException Always
   */
  private void failTheDeliveryWhichMetAnOldRecord(
      final TaskDelivery delivery,
      final TaskInvocationContext context,
      final String whatTheRecordBelongsTo) {

    final var message = """
        The delivery of task '%s' (BPMN process '%s' of workflow module '%s') for workflow \
        aggregate '%s' failed: adapter '%s' handed out a delivery id which this application \
        processed before for %s, at %s (delivery key '%s'). This \
        is not a repeated delivery, so the @WorkflowTask method did not run and the task stays \
        open in the BPMS (an incident, once its retries are used up). Most likely the BPMS \
        behind adapter '%s' is a new one or was reset - a new cluster, a restored backup or an \
        emptied engine database - and hands out ids again which the old one handed out, while \
        the delivery log of this application still holds the records of the old one. To solve \
        this:
        1. Find the old records in the delivery log of the workflow aggregate class '%s'. In the JDBC \
        store these are the rows of table '%s' (or of the table set by \
        'vanillabp.outbox.jdbc.delivery-table') with ADAPTER_ID '%s' and a RECORDED_AT before \
        the BPMS was reset. In the MongoDB store these are the documents of collection '%s' \
        (or of the collection set by 'vanillabp.outbox.mongo.delivery-collection') with the \
        same 'adapterId' and an earlier 'recordedAt'. The record found here has the AGGREGATE_ID \
        '%s'%s. Where the application brings its own TaskDeliveryLog, look wherever it keeps them.
        2. Check that the BPMS no longer runs any workflow those records belong to. A record \
        is what keeps a repeated delivery of such a workflow from running its @WorkflowTask \
        method a second time.
        3. Delete those records. VanillaBP deletes nothing here, because it cannot tell a \
        reset BPMS from two BPMS which write into the same delivery log by mistake, for \
        example two environments which share one database.
        4. Retry the failed task in the BPMS (for example resolve the incident). The \
        @WorkflowTask method then runs as usual.
        Until you do, every delivery which meets an old record fails like this one. The old \
        records go away on their own only once 'vanillabp.delivery.retention' has passed."""
        .formatted(
            context.getTaskDefinition(),
            bpmnProcessId,
            workflowModuleId,
            context.getWorkflowAggregateId(),
            context.getAdapterId(),
            whatTheRecordBelongsTo,
            delivery.recordedAt(),
            delivery.deliveryKey(),
            context.getAdapterId(),
            workflowAggregateClass.getName(),
            io.vanillabp.integration.adapter.migration.delivery.JdbcTaskDeliveryStore.DEFAULT_TABLE_NAME,
            delivery.adapterId(),
            io.vanillabp.integration.adapter.migration.config.PhaseTwoOutboxProperties.MongoOutboxProperties.DEFAULT_DELIVERY_COLLECTION,
            delivery.workflowAggregateId(),
            delivery.workflowId() == null
                ? ""
                : " and the WORKFLOW_ID '%s'".formatted(delivery.workflowId()));
    // the stack trace says nothing about the cause, so it is left out. The message names the
    // task, both workflows and what to do
    log.error(message);
    throw new IllegalStateException(message);

  }

  /**
   * Remembers a processed delivery, within the transaction which also persists the aggregate.
   * The two commit together or not at all.
   *
   * @param deliveryLog The store to write to, <code>null</code> where there is none
   * @param deliveryKey The identity of the delivery
   * @param context The invocation context of the delivery
   * @param outcome What the handler produced
   */
  public void record(
      final TaskDeliveryLog deliveryLog,
      final String deliveryKey,
      final TaskInvocationContext context,
      final WorkflowTaskOutcome outcome) {

    if (deliveryLog == null) {
      return;
    }
    // the task travels with the record. So the election of a later completion can read from it
    // which adapter holds that task, instead of asking every configured BPMS. The element of
    // the model and the BPMS' own id of the workflow travel with it for a reader. An extension
    // and an operator address this task by them outside VanillaBP. An adapter which names
    // neither leaves both empty. The KIND of task lets VanillaBP answer a caller who named the
    // id of the other kind, and applications really make that mistake. The version of the
    // process definition travels for an extension which shows details per version. The
    // delivery is often the first moment anybody hears it, and the BPMS reported it with the
    // delivery anyway
    final var recordWasWritten = deliveryLog.record(
        new TaskDelivery(deliveryKey, context.getAdapterId(), workflowModuleId, bpmnProcessId, context
            .getWorkflowAggregateId(), context
                .getWorkflowId(), context.getTaskDefinition(), context.getBpmnElementId(), context
                    .getTaskId(), outcome.kind().name(), outcome.errorCode(), outcome
                        .errorName(), Instant.now(), null, nameOf(
                            context.getTaskKind()), io.vanillabp.integration.spi.DeliveryRecordKind.TASK_DELIVERY
                                .name(), context.getProcessVersion()));
    reportAMissingVersion(context.getAdapterId(), context.getProcessVersion(), "the delivery of task '%s'"
        .formatted(context.getTaskDefinition()));
    if (!recordWasWritten) {
      reportHandlerRanTwiceAtTheSameTime(deliveryKey, context);
    }

  }

  /**
   * Writes down to which workflow of the BPMS the aggregate of a started workflow belongs. So
   * the BPMS election and an extension can read that id without asking a BPMS.
   *
   * <h4>Why the log and not a store of its own</h4>
   *
   * The row answers the same kind of question as the row of a delivery: where is this
   * workflow? And it lives in the database of the workflow aggregate for the same reason.
   * {@link TaskDelivery#recordKind()} tells the two apart, and every question about open work
   * filters on it.
   *
   * <h4>When it is written, and when it is not</h4>
   *
   * It is written at the earliest moment when both values are known. For a start of the
   * application that is phase two, because a remote BPMS creates the instance after the
   * caller's transaction committed. The row is written in the transaction of that dispatch.
   * So a report of a changed aggregate between the two finds no id. That is right, because
   * the instance does not exist yet either. For a workflow which the BPMS started on its own,
   * it is the transaction which persists the aggregate. There the notification carries both
   * values at once.
   * <p>
   * Each start has one writer. A remote BPMS reports the start of the application's own
   * workflow back to the core, and the core writes nothing there, except for a start by
   * message. Two writers of the same row in two transactions end one of the two transactions
   * on MongoDB. See decision 131 in the repository's DECISIONS.md.
   * <p>
   * Nothing is written where no store serves this aggregate, or where the adapter names no
   * workflow. Then everything stays as it was, and the election probes.
   * <p>
   * The key is derived from the workflow module, the BPMN process and the aggregate
   * ({@link io.vanillabp.integration.spi.WorkflowStartKey}). So a dispatch which runs twice
   * writes nothing the second time, instead of a second row.
   * <p>
   * The version of the process definition is written with the id, where the adapter names
   * one. An adapter which keeps a catalog of versions and names none is told so once in a
   * WARN, and the row is written all the same.
   *
   * @param adapterId The ID of the adapter which started the workflow
   * @param workflowAggregateId The workflow aggregate of the started workflow
   * @param workflowId The BPMS' own id of the started workflow, or <code>null</code>
   * @param processVersion The version of the process definition on which the workflow was
   *          started, or <code>null</code>
   */
  public void recordWorkflowStart(
      final String adapterId,
      final Object workflowAggregateId,
      final String workflowId,
      final String processVersion) {

    if ((workflowAggregateId == null) || (workflowId == null) || workflowId.isBlank()) {
      return;
    }
    final var deliveryLog = resolveLog();
    if (deliveryLog == null) {
      return;
    }
    reportAMissingVersion(adapterId, processVersion, "the start of workflow '%s'".formatted(workflowId));
    try {
      final var written = deliveryLog
          .recordWorkflowStart(
              TaskDelivery
                  .workflowStart(
                      adapterId,
                      workflowModuleId,
                      bpmnProcessId,
                      workflowAggregateId.toString(),
                      workflowId,
                      processVersion,
                      Instant.now()));
      log.debug(
          "Workflow '{}' of aggregate '{}' (BPMN process '{}' of workflow module '{}') {}",
          workflowId,
          workflowAggregateId,
          bpmnProcessId,
          workflowModuleId,
          written
              ? "was written down, so nobody has to ask a BPMS which of them holds it"
              : "was written down before - the row names this workflow already and nothing changed");
    } catch (final RuntimeException e) {
      if (io.vanillabp.integration.adapter.migration.transaction.TransactionLoss.endedTheTransaction(e)) {
        // the database ended the transaction in which the row was written. Nothing which
        // runs in it can commit any more, whatever this method does. So the failure is
        // passed on, and whoever runs the transaction repeats the work
        log.warn(
            "The start of workflow '{}' of aggregate '{}' (BPMN process '{}' of workflow module "
                + "'{}') met another writer of the same row, and the database ended the "
                + "transaction it was written in. Nothing of that transaction is kept, so the "
                + "work fails here and is repeated by whoever runs it: {}",
            workflowId,
            workflowAggregateId,
            bpmnProcessId,
            workflowModuleId,
            e.toString());
        throw e;
      }
      // the workflow runs. A row which nobody could write costs the probing which happened
      // before this row existed. Failing the dispatch here would repeat a start which
      // succeeded
      log.warn(
          "The start of workflow '{}' of aggregate '{}' (BPMN process '{}' of workflow module "
              + "'{}') could not be written down - every operation on this workflow asks the "
              + "configured BPMS which of them holds it, as it did before the row existed",
          workflowId,
          workflowAggregateId,
          bpmnProcessId,
          workflowModuleId,
          e);
    }

  }

  /**
   * Writes down the workflow which an operation found by searching, where no row about the
   * start of that workflow exists. That is a workflow started by version 1, which wrote no
   * such row, or a row which passed its period. Without the row, every operation on that
   * workflow searches for it again. On Camunda 8 that is a search of the read model, plus one
   * search per level of the chain of parents.
   * <p>
   * Three things are different from the row which a start writes:
   * <ul>
   * <li>It never replaces a row. A search may answer from a read model which is behind. A row
   * which is there already was written by somebody who knew the answer for certain.</li>
   * <li>It is written in a transaction of its own, and not in the transaction of the
   * dispatch. The row is only a hint. A write conflict on it must not end the dispatch, which
   * would then repeat the operation in the BPMS. On MongoDB two dispatches about the same
   * aggregate would meet exactly there.</li>
   * <li>It carries no version. The search does not say on which version the workflow
   * runs.</li>
   * </ul>
   * A row which cannot be written costs the search it would have saved, and nothing else. So
   * a failure is said and not passed on. See decision 131 in the repository's DECISIONS.md.
   *
   * @param adapterId The ID of the adapter which found the workflow
   * @param workflowAggregateId The workflow aggregate of that workflow
   * @param workflowId The BPMS' own id of the workflow
   * @param transactionRunner The runner of this aggregate, which opens the transaction of the
   *          row. <code>null</code> writes the row in whatever transaction runs
   */
  public void recordFoundWorkflow(
      final String adapterId,
      final Object workflowAggregateId,
      final String workflowId,
      final io.vanillabp.integration.spi.TransactionRunner transactionRunner) {

    if ((workflowAggregateId == null) || (workflowId == null) || workflowId.isBlank()) {
      return;
    }
    final var deliveryLog = resolveLog();
    if (deliveryLog == null) {
      return;
    }
    final java.util.function.Supplier<Boolean> insertIfAbsent = () -> deliveryLog
        .record(
            TaskDelivery
                .workflowStart(
                    adapterId,
                    workflowModuleId,
                    bpmnProcessId,
                    workflowAggregateId.toString(),
                    workflowId,
                    null,
                    Instant.now()));
    try {
      final var written = transactionRunner == null
          ? insertIfAbsent.get()
          : transactionRunner.requireNew(insertIfAbsent);
      log.debug(
          "Workflow '{}' of aggregate '{}' (BPMN process '{}' of workflow module '{}') was found by "
              + "adapter '{}' and {}",
          workflowId,
          workflowAggregateId,
          bpmnProcessId,
          workflowModuleId,
          adapterId,
          Boolean.TRUE.equals(written)
              ? "is written down now, so the next operation does not search for it"
              : "a row about its start is there already - it is left as it is");
    } catch (final RuntimeException e) {
      if (io.vanillabp.integration.adapter.migration.transaction.TransactionLoss.endedTheTransaction(e)) {
        // somebody else writes the same row right now, in a transaction of its own. Either
        // way there will be a row
        log.debug(
            "Workflow '{}' of aggregate '{}' (BPMN process '{}' of workflow module '{}') is written "
                + "down by somebody else at the same time",
            workflowId,
            workflowAggregateId,
            bpmnProcessId,
            workflowModuleId,
            e);
        return;
      }
      log.warn(
          "Workflow '{}' of aggregate '{}' (BPMN process '{}' of workflow module '{}') was found by "
              + "adapter '{}', but could not be written down - the next operation on this workflow "
              + "searches for it again",
          workflowId,
          workflowAggregateId,
          bpmnProcessId,
          workflowModuleId,
          adapterId,
          e);
    }

  }

  /**
   * Says once per adapter of this BPMN process that a row was written without the version of
   * the process definition, although the adapter keeps a catalog of those versions.
   * <p>
   * Such an adapter counts the versions of its BPMS. So it can name the version of every
   * workflow it runs, and a row without one is a defect of that adapter. The row is written
   * all the same. Dropping a delivery or a start because of a missing piece of information
   * would cost far more than the information is worth. A reader of the start of that workflow
   * is told that a version may still come, because the adapter is one which reports versions.
   * <p>
   * An adapter which keeps no catalog is never named here. Whether its deliveries carry a
   * version tag depends on the engine behind it, and an empty one is no defect.
   *
   * @param adapterId The adapter which wrote the row
   * @param processVersion The version it named, <code>null</code> where it named none
   * @param whatWasWritten What the row is about, for the message
   */
  private void reportAMissingVersion(
      final String adapterId,
      final String processVersion,
      final String whatWasWritten) {

    if ((processVersion != null) && !processVersion.isBlank()) {
      return;
    }
    final var versions = processVersions;
    if ((versions == null) || !versions.keepsACatalog(adapterId, workflowModuleId, bpmnProcessId)) {
      return;
    }
    if (!adaptersReportedForAMissingVersion.add(adapterId)) {
      return;
    }
    log.warn(
        """
            Adapter '{}' wrote {} (BPMN process '{}' of workflow module '{}') without the version \
            of the process definition, although it keeps a catalog of the versions of that \
            process. The row is written anyway and nothing is stopped, but an extension which shows \
            details per version cannot tell which details belong to that workflow. The adapter has \
            to report the version: with PhaseTwoRequest#reportStartedWorkflow(String, String) for a \
            start, with BpmsInitiatedStartContext#getProcessVersion() for a start by the BPMS and \
            with TaskInvocationContext#getProcessVersion() for a delivery. This is said once per \
            adapter and BPMN process.""",
        adapterId,
        whatWasWritten,
        bpmnProcessId,
        workflowModuleId);

  }

  /**
   * Says that the handler of this task ran twice at the same time. That is the one case
   * which a record written after the work cannot prevent. A delivery which starts while
   * another one is still running finds no record yet. So both run, and only the one which
   * commits first gets its record written.
   * <p>
   * The delivery which lost is the only place where the overlap becomes visible at all. So
   * it is said out loud there. Nothing is rolled back. The record which stands describes work
   * which was really done, and the own work of this delivery committed just as well.
   */
  private void reportHandlerRanTwiceAtTheSameTime(
      final String deliveryKey,
      final TaskInvocationContext context) {

    log.warn(
        """
            Two deliveries of task '{}' (BPMN process '{}' of workflow module '{}', workflow \
            aggregate '{}') were processed at the SAME time: adapter '{}' handed the task out \
            again while the first handler was still running, so both found no record and the \
            @WorkflowTask method ran twice. The record written by the delivery which committed \
            first stands and this one added nothing to it (delivery key '{}'). Whatever the \
            handler did beside writing the workflow aggregate, sending a mail for instance, \
            happened twice. Key such decisions on the state of the workflow aggregate, and where \
            the BPMS lets you say how long a task stays locked, a lock which outlasts the handler \
            keeps the second delivery from being handed out at all.""",
        context.getTaskDefinition(),
        bpmnProcessId,
        workflowModuleId,
        context.getWorkflowAggregateId(),
        context.getAdapterId(),
        deliveryKey);
    metrics
        .taskRedeliveryRanConcurrently(
            context.getAdapterId(),
            workflowModuleId,
            bpmnProcessId,
            context.getTaskDefinition());

  }

  /**
   * The outcome with which a recorded delivery is answered. An outcome which the core does
   * not know gives an empty result (a record written by a newer version, or a store which
   * returns something of its own). Then the handler runs again, which is the behaviour
   * without any log at all, and the WARN says why.
   */
  private Optional<WorkflowTaskOutcome> recordedOutcomeOf(
      final TaskDeliveryLog deliveryLog,
      final TaskDelivery delivery,
      final TaskInvocationContext context) {

    try {
      return Optional
          .of(
              switch (WorkflowTaskOutcome.Kind.valueOf(delivery.outcome())) {
                case COMPLETED -> WorkflowTaskOutcome.completed();
                case COMPLETION_PENDING -> stillOpen(deliveryLog, delivery, context);
                case BPMN_ERROR -> WorkflowTaskOutcome
                    .bpmnError(delivery.bpmnErrorCode(), delivery.bpmnErrorName());
              });
    } catch (final IllegalArgumentException e) {
      log.warn(
          "The recorded delivery '{}' of task '{}' (BPMN process '{}' of workflow module '{}') "
              + "reports the unknown outcome '{}' - processing the delivery again",
          delivery.deliveryKey(),
          context.getTaskDefinition(),
          bpmnProcessId,
          workflowModuleId,
          delivery.outcome());
      return Optional.empty();
    }

  }

  /**
   * How long a task which a <code>&#64;TaskId</code> handler left open has been waiting, and
   * whether that passed the maximum age configured for it
   * (<code>vanillabp.delivery.max-task-age</code>, which can be set per workflow module,
   * workflow and task).
   * <p>
   * This is the one place in VanillaBP which can answer the question at all. The record was
   * written when the handler ran, and it answers every redelivery of that task. So the time
   * between its timestamp and now IS the age of the open task. No clock, no scheduler and no
   * second bookkeeping are involved. The granularity follows whatever rhythm the BPMS
   * redelivers in.
   * <p>
   * The report is one WARN per task, not one per redelivery. Otherwise a task which is open
   * for a year would fill the log with the same line every time its lock is renewed. The
   * memory of what was already reported is limited, and it lives in this helper. Losing an
   * entry costs one repeated WARN. That is why it needs nothing durable.
   * <p>
   * This is also the one place which knows that a record is still in use, whichever BPMS
   * redelivered. The store is told so, and it keeps the record alive as long as redeliveries
   * keep coming. The timestamp from which this age is measured stays where it is. The store
   * collects the key and does not write it here. The redelivery runs in the transaction of
   * the workflow aggregate, and an UPDATE per lock renewal of every open task does not belong
   * there.
   *
   * @param deliveryLog The store the record came from
   * @param delivery The record answering this delivery
   * @param context The invocation context of the repeated delivery
   * @return The outcome, carrying the age and whether it passed the maximum
   */
  private WorkflowTaskOutcome stillOpen(
      final TaskDeliveryLog deliveryLog,
      final TaskDelivery delivery,
      final TaskInvocationContext context) {

    deliveryLog.stillOpen(delivery.deliveryKey());

    if (delivery.recordedAt() == null) {
      // a store written before the timestamp was part of the record. The task is open, only
      // its age is not known
      return WorkflowTaskOutcome.completionPending();
    }
    final var openFor = Duration.between(delivery.recordedAt(), Instant.now());
    final var maxTaskAge = properties == null
        ? DeliveryProperties.DEFAULT_MAX_TASK_AGE
        : properties.maxTaskAge(workflowModuleId, bpmnProcessId, context.getTaskDefinition());
    final var exceeded = !maxTaskAge.isZero() && (openFor.compareTo(maxTaskAge) > 0);
    // a workflow which was already running before this version was deployed was open before
    // VanillaBP ever wrote a record for it. So the record's timestamp is the moment the task
    // was first SEEN, not the moment it was created
    final var lowerBound = context.predatesDeployedVersion();
    if (exceeded && reportTaskAgeOnce(delivery.deliveryKey())) {
      log.warn(
          """
              Task '{}' of BPMN process '{}' of workflow module '{}' has been waiting for its \
              asynchronous completion for {}{}, which is longer than the {} configured by '{}' for it. \
              Workflow aggregate: '{}'. Either the application still owes this task a \
              'ProcessService#completeTask' respectively 'cancelTask', or nobody will ever send it \
              and the workflow waits forever. Raise the maximum age where such a wait is legitimate \
              (it may be set per workflow module, workflow and task), or set it to '0' to switch \
              this report off.{}""",
          context.getTaskDefinition(),
          bpmnProcessId,
          workflowModuleId,
          lowerBound
              ? "at least "
              : "",
          openFor,
          maxTaskAge,
          MigrationAdapterProperties.maxTaskAgeProperty(),
          context.getWorkflowAggregateId(),
          lowerBound
              ? " This workflow was already running before the version deployed now, so it was open"
                  + " before VanillaBP could write anything down about it: the age above counts from"
                  + " the first delivery this application saw, and the real one is larger."
              : "");
    }
    return WorkflowTaskOutcome.completionPending(openFor, exceeded);

  }

  /**
   * Whether the age of the given task is reported now: <code>true</code> exactly once per
   * delivery key, which is once per task.
   *
   * @param deliveryKey The identity of the delivery answering this task
   * @return Whether to log the report
   */
  private boolean reportTaskAgeOnce(
      final String deliveryKey) {

    return reportedTaskAges.putIfAbsent(deliveryKey, Boolean.TRUE) == null;

  }

  /**
   * Writes the end of a workflow into the row about its start. The row is kept for its period
   * from then on, and the BPMS is not asked about this workflow any more.
   * <p>
   * The row may be under each process id this workflow service serves, because the process may
   * have been renamed while the workflow ran.
   *
   * @param workflowAggregateId The workflow aggregate of the workflow
   * @param workflowId The BPMS' own id of the workflow, <code>null</code> where the BPMS did not
   *          name it
   * @param endedAt When it ended
   */
  void recordWorkflowEnd(
      final Object workflowAggregateId,
      final String workflowId,
      final Instant endedAt) {

    final var deliveryLog = resolveLog();
    if (deliveryLog == null) {
      return;
    }
    for (final var servedId : bpmnProcessIdsToReadUnder) {
      if (deliveryLog
          .recordWorkflowEnd(workflowModuleId, servedId, workflowAggregateId.toString(), workflowId, endedAt)) {
        return;
      }
    }

  }

  /**
   * Whether an ended workflow of this BPMN process releases the records of its processed task
   * deliveries (<code>vanillabp.delivery.release-on-workflow-end</code>, which can be set per
   * workflow module).
   *
   * @return Whether the records are released when a workflow ends
   */
  public boolean releasesOnWorkflowEnd() {

    return (properties != null) && properties.releasesDeliveryRecordsOnWorkflowEnd(workflowModuleId);

  }

  /**
   * Deletes the records of the processed task deliveries of ONE ended workflow. It is called
   * within the transaction of the end notification (see
   * {@link io.vanillabp.integration.adapter.migration.workflowend.WorkflowEndedHandlers}), so
   * the deletion commits with it. A notification whose transaction is rolled back leaves the
   * records where they were. Then the repeated notification or the retention releases
   * them.
   *
   * @param workflowAggregateId The ID of the ended workflow's aggregate
   * @param recordedBefore Only records written before this moment are deleted. This limit
   *          keeps the records of a SECOND workflow on the same aggregate
   * @return The number of records deleted
   */
  public int release(
      final String workflowAggregateId,
      final Instant recordedBefore) {

    final var deliveryLog = resolveLog();
    if (deliveryLog == null) {
      return 0;
    }
    // under every id which this workflow service serves. The tasks of a called process are
    // written down under the id of that process. And the end of a called process releases
    // nothing, because the workflow goes on in the process which called it
    var released = 0;
    for (final var servedId : bpmnProcessIdsToReadUnder) {
      released += deliveryLog.releaseRecordsOf(workflowModuleId, servedId, workflowAggregateId, recordedBefore);
    }
    log.debug(
        "Released {} task-delivery record(s) of the ended workflow '{}' (BPMN processes {} of "
            + "workflow module '{}')",
        released,
        workflowAggregateId,
        bpmnProcessIdsToReadUnder,
        workflowModuleId);
    return released;

  }

  /**
   * Checks AT STARTUP that a store is available, if any prioritized adapter may repeat a
   * delivery ({@link MigratableProcessService#deliversTasksAtLeastOnce()}) and deduplication
   * is switched on. Unlike the outbox, this does NOT fail the boot. Without a store VanillaBP
   * behaves exactly as before the feature existed: at-least-once, and the rule to base
   * business decisions on the aggregate's state covers the case. So a guiding warning which
   * names both remedies is the honest answer. It goes into the block of the start, instead of
   * showing up per delivery.
   * <p>
   * Nothing is resolved where no adapter can repeat a delivery. An application which only
   * uses an embedded BPMS must not be pushed towards a store which it does not need.
   *
   * @param <A> The workflow-aggregate type which the adapters' process services serve
   * @param adapterProcessServices The prioritized adapters of this BPMN process
   */
  public <A> void validateAtStartup(
      final List<MigratableProcessService<A>> adapterProcessServices) {

    validateReleaseAtStartup();

    final var atLeastOnceAdapters = adapterProcessServices
        .stream()
        .filter(MigratableProcessService::deliversTasksAtLeastOnce)
        .map(MigratableProcessService::getAdapterId)
        .filter(adapterId -> deduplicates(adapterId, null))
        .toList();
    if (atLeastOnceAdapters.isEmpty()) {
      return;
    }
    if (resolveLog() == null) {
      reportMissingLog(atLeastOnceAdapters.getFirst());
    }

  }

  /**
   * Checks AT STARTUP that the store resolved for this aggregate can do what
   * <code>release-on-workflow-end</code> promises. A store which does not implement
   * {@link TaskDeliveryLog#releaseRecordsOf(String, String, String, Instant)} keeps its
   * records until the retention has passed. That is not wrong, but it is not what the
   * application configured. So it is said once at startup, and the message names the store
   * and the property.
   * <p>
   * Nothing happens where the release is switched off. An application which did not ask for
   * it must not be told about a method which its store does not have.
   */
  private void validateReleaseAtStartup() {

    if (!releasesOnWorkflowEnd()) {
      return;
    }
    final var deliveryLog = resolveLog();
    if (deliveryLog == null) {
      // no store at all means no records at all. There is nothing to release, and the check
      // for deduplication itself reports the missing store
      return;
    }
    final var storeClass = resolver != null
        ? resolver.storeClassOf(deliveryLog)
        : deliveryLog.getClass();
    if (implementsRelease(storeClass)) {
      return;
    }
    findings
        .warn(
            StartupTopic.CODE,
            "process '%s' of workflow module '%s'".formatted(bpmnProcessId, workflowModuleId),
            """
                The TaskDeliveryLog '%s' does not implement 'releaseRecordsOf', but '%s' is \
                switched on for this BPMN process - the records of an ended workflow are NOT \
                deleted when it ends but once '%s' passed. To solve this \
                either
                - implement io.vanillabp.integration.spi.TaskDeliveryLog#releaseRecordsOf in \
                '%s', or
                - set '%s' to 'false' to state that the retention is what cleans up the \
                records."""
                .formatted(
                    storeClass.getName(),
                    MigrationAdapterProperties.releaseOnWorkflowEndProperty(workflowModuleId),
                    DeliveryProperties.RETENTION_PROPERTY,
                    storeClass.getName(),
                    MigrationAdapterProperties.releaseOnWorkflowEndProperty(workflowModuleId)));

  }

  /**
   * Whether the given store implements the release itself, instead of inheriting the default
   * of {@link TaskDeliveryLog} which does nothing.
   *
   * @param storeClass The store's class, unwrapped by the platform integration
   * @return Whether the store releases records
   */
  private static boolean implementsRelease(
      final Class<?> storeClass) {

    try {
      // this resolves to the override where there is one, and otherwise to the default
      // method of the interface. That is exactly the question asked here
      final var method = storeClass
          .getMethod(
              "releaseRecordsOf",
              String.class,
              String.class,
              String.class,
              Instant.class);
      return method.getDeclaringClass() != TaskDeliveryLog.class;
    } catch (final NoSuchMethodException e) {
      // a store compiled against an older SPI cannot release either
      return false;
    }

  }

  /**
   * The adapter ids which the records of still open tasks name. It asks only a store which
   * was resolved already. An application which needs none must not be made to create one for
   * a question about it.
   *
   * @return The adapter ids, empty where nothing was resolved or the store cannot answer
   */
  public Set<String> adapterIdsOfOpenTasks() {

    return taskDeliveryLog == null
        ? Set.of()
        : taskDeliveryLog.adapterIdsOfOpenTasks(workflowModuleId, bpmnProcessId);

  }

  /**
   * Reports AT STARTUP that the BPMS holds tasks open of which VanillaBP has no record. So
   * their next delivery will run the <code>&#64;WorkflowTask</code> method again.
   *
   * <h4>What this catches</h4>
   *
   * The wiki promises that a repeated delivery does not run the handler a second time. That
   * promise relies on a record written when the handler ran. A task which was already open
   * before this application first ran has no record. An upgrade from version 1 leaves exactly
   * that behind, because version 1 kept no such records at all. The window is real. It closes
   * as each of those tasks is delivered once. And without this nobody can see it. No message
   * is produced when it happens, because for the core a delivery which it has never seen is
   * simply a new one.
   *
   * <h4>Why it only counts</h4>
   *
   * Nothing can be adopted. A record would have to claim that the handler ran and left the
   * task open. But a job which is activated and still there may just as well be a handler
   * which crashed halfway. No BPMS can tell the two apart, and the wrong guess skips business
   * code which never ran. So the honest answer is the number, plus the sentence that the
   * guards in the handlers still cover the case. Version 1 needed those anyway.
   *
   * <h4>When it stays silent</h4>
   *
   * It is silent unless BOTH sides answer, and both answers are interesting. Each of these
   * ends it: a store which cannot say whether it holds open records, a BPMS which cannot count
   * its open tasks, a store which DOES hold open records (an application which has been
   * running), and a BPMS which holds nothing open (a fresh installation). So a normal restart
   * says nothing, a first start on an empty system says nothing, and the upgrade says
   * something once per BPMN process.
   *
   * @param <A> The workflow-aggregate type which the adapters' process services serve
   * @param adapterProcessServices The prioritized adapters of this BPMN process
   */
  public <A> void reportOpenTasksNobodyRemembers(
      final List<MigratableProcessService<A>> adapterProcessServices) {

    final var deliveryLog = taskDeliveryLog;
    if (deliveryLog == null) {
      return;
    }
    final var hasRecords = deliveryLog.hasOpenRecords(workflowModuleId, bpmnProcessId);
    if ((hasRecords == null) || hasRecords.booleanValue()) {
      return;
    }
    adapterProcessServices
        .stream()
        .filter(MigratableProcessService::deliversTasksAtLeastOnce)
        .forEach(adapter -> {
          final var open = adapter.openTaskCount(workflowModuleId, bpmnProcessId);
          if ((open == null) || (open == 0)) {
            return;
          }
          findings
              .notice(
                  io.vanillabp.integration.spi.startup.StartupTopic.STORED_STATE,
                  "process '%s' of workflow module '%s', adapter '%s'"
                      .formatted(bpmnProcessId, workflowModuleId, adapter.getAdapterId()),
                  """
                      This adapter holds %d %s. It remembers a delivery from the moment your handler ran, so \
                      tasks which were already open before this application first ran are not in \
                      that memory: the next delivery of each of them runs the @WorkflowTask method \
                      a SECOND time, which is what happens without the record and what VanillaBP 1 \
                      did for every delivery. Nothing can be repaired here - a record would have \
                      to claim your handler ran, and an activated job which is still there may \
                      just as well be a handler which crashed halfway. So keep the guards in your \
                      handlers until this number is zero, which it becomes as each of those tasks \
                      is delivered once."""
                      .formatted(open, OPEN_TASKS_WITHOUT_A_RECORD));
        });

  }

  /**
   * Compares AT STARTUP the identity of each BPMS with the identity written down at an
   * earlier start, and ends the start where the BPMS changed while the delivery log still
   * holds records of its adapter.
   *
   * <h4>Why it ends the start</h4>
   *
   * The records are keyed by ids which the BPMS hands out, and a new installation of the
   * BPMS hands out the same ids again. A record of the old installation would answer a
   * delivery of the new one. The check of each delivery catches that, but only when it
   * happens, as an incident on some task in production. A start which ends tells the
   * operator before the first task is delivered.
   *
   * <h4>When it goes on</h4>
   *
   * <ul>
   * <li>The adapter cannot say who its BPMS is (the SPI default, an unreachable BPMS, an
   * installation which lacks what the identity needs). Nothing is compared.</li>
   * <li>No identity was written down yet. That is the first start with this check, or a new
   * delivery log. The identity met now is written down and taken as the right one.</li>
   * <li>The identity changed, but the log holds no record of that adapter for this BPMN
   * process. Nothing can collide, so the new identity replaces the old one.</li>
   * </ul>
   * A restored backup of the same installation keeps its identity, so it goes on as well.
   * <p>
   * It asks only a store which the startup check of the delivery log resolved. An
   * application which needs no delivery log is not made to create one for this question.
   *
   * @param <A> The workflow-aggregate type which the adapters' process services serve
   * @param adapterProcessServices The prioritized adapters of this BPMN process
   * @param transactionRunner The runner of this aggregate. The rows are written in a
   *          transaction of their own, because a store writes only inside a transaction and the
   *          start has none. <code>null</code> writes them in whatever transaction runs
   * @throws IllegalStateException If the BPMS of an adapter changed while the delivery log
   *           still holds records of that adapter
   */
  public <A> void compareTheIdentityOfEachBpms(
      final List<MigratableProcessService<A>> adapterProcessServices,
      final io.vanillabp.integration.spi.TransactionRunner transactionRunner) {

    final var deliveryLog = taskDeliveryLog;
    if (deliveryLog == null) {
      return;
    }
    for (final var adapter : adapterProcessServices) {
      // asked outside of the transaction, because an adapter may ask its BPMS over the
      // network. It answers within a few seconds or answers null, see the javadoc of
      // identityOfTheBpms. Nothing here limits the time
      final var identity = adapter.identityOfTheBpms();
      if ((identity == null) || identity.isBlank()) {
        continue;
      }
      if (transactionRunner == null) {
        compareTheIdentityOf(deliveryLog, adapter.getAdapterId(), identity);
      } else {
        transactionRunner.requireNew(() -> {
          compareTheIdentityOf(deliveryLog, adapter.getAdapterId(), identity);
          return null;
        });
      }
    }

  }

  /**
   * Compares the identity of the BPMS of one adapter with the one written down, as described
   * at {@link #compareTheIdentityOfEachBpms(List, io.vanillabp.integration.spi.TransactionRunner)}.
   */
  private void compareTheIdentityOf(
      final TaskDeliveryLog deliveryLog,
      final String adapterId,
      final String identity) {

    final var known = deliveryLog
        .bpmsIdentityOf(adapterId, workflowModuleId, bpmnProcessId)
        .orElse(null);
    final var newIdentity = TaskDelivery
        .bpmsIdentity(adapterId, workflowModuleId, bpmnProcessId, identity, Instant.now());
    if (known == null) {
      deliveryLog.record(newIdentity);
      log.debug(
          "The BPMS of adapter '{}' has the identity '{}', which is written down for BPMN "
              + "process '{}' of workflow module '{}'",
          adapterId,
          identity,
          bpmnProcessId,
          workflowModuleId);
      return;
    }
    if (identity.equals(known.workflowId())) {
      return;
    }
    final var holdsRecords = deliveryLog.holdsRecordsOf(adapterId, workflowModuleId, bpmnProcessId);
    if (Boolean.FALSE.equals(holdsRecords)) {
      takeOverTheNewBpms(deliveryLog, newIdentity, known);
      return;
    }
    final var message = """
        The BPMS behind adapter '%s' is not the one this application met before: it has the \
        identity '%s', while the delivery log of the workflow aggregate class '%s' wrote down \
        '%s' at %s for BPMN process '%s' of workflow module '%s'. The delivery log still holds \
        records of this adapter, and a new BPMS hands out the ids of those records again. A \
        record would then answer a delivery of the new BPMS, so the start ends here, before \
        the first task is delivered. A restored backup of the same BPMS keeps its identity, \
        so this is a new installation (for example a new cluster), or the application points \
        at the BPMS of another environment. To go on, choose one of these:
        1. Wrong BPMS: correct the address of adapter '%s' in 'vanillabp.adapters.%s.*' and \
        start again.
        2. New BPMS, and the old one is gone for good: check that no workflow of the old BPMS \
        has to go on, then delete the records of adapter '%s' from the delivery log. In the \
        JDBC store these are the rows of table '%s' (or of the table set by \
        'vanillabp.outbox.jdbc.delivery-table') with ADAPTER_ID '%s'. In the MongoDB store \
        these are the documents of collection '%s' (or of the collection set by \
        'vanillabp.outbox.mongo.delivery-collection') with that 'adapterId'. The rows with \
        RECORD_KIND (or 'recordKind') '%s' go with them. Where the application brings its own \
        TaskDeliveryLog, look wherever it keeps them. The next start writes down the new \
        identity.
        3. New BPMS, and you know that none of its ids can meet an old record: delete only the \
        row with DELIVERY_KEY (or '_id') '%s'. The next start writes down the new identity \
        and keeps the records."""
        .formatted(
            adapterId,
            identity,
            workflowAggregateClass.getName(),
            known.workflowId(),
            known.recordedAt(),
            bpmnProcessId,
            workflowModuleId,
            adapterId,
            adapterId,
            adapterId,
            io.vanillabp.integration.adapter.migration.delivery.JdbcTaskDeliveryStore.DEFAULT_TABLE_NAME,
            adapterId,
            io.vanillabp.integration.adapter.migration.config.PhaseTwoOutboxProperties.MongoOutboxProperties.DEFAULT_DELIVERY_COLLECTION,
            io.vanillabp.integration.spi.DeliveryRecordKind.BPMS_IDENTITY.name(),
            known.deliveryKey());
    log.error(message);
    throw new IllegalStateException(message);

  }

  /**
   * Writes down the identity of a BPMS which replaced the one written down before, where the
   * delivery log holds nothing that the new BPMS could meet.
   */
  private void takeOverTheNewBpms(
      final TaskDeliveryLog deliveryLog,
      final TaskDelivery newIdentity,
      final TaskDelivery known) {

    if (deliveryLog.replaceBpmsIdentity(newIdentity)) {
      log.info(
          "The BPMS behind adapter '{}' changed from identity '{}' to '{}'. The delivery log holds "
              + "no records of this adapter for BPMN process '{}' of workflow module '{}', so "
              + "nothing can collide and the new identity is written down",
          newIdentity.adapterId(),
          known.workflowId(),
          newIdentity.workflowId(),
          bpmnProcessId,
          workflowModuleId);
      return;
    }
    log.warn(
        "The BPMS behind adapter '{}' changed from identity '{}' to '{}', and the delivery log "
            + "of BPMN process '{}' of workflow module '{}' holds no records of it. The store "
            + "could not write the new identity down, so the next start which finds records of "
            + "this adapter ends. Delete the row with the key '{}' from the delivery log to "
            + "prevent that",
        newIdentity.adapterId(),
        known.workflowId(),
        newIdentity.workflowId(),
        bpmnProcessId,
        workflowModuleId,
        known.deliveryKey());

  }

  /**
   * Answers from the record of this aggregate which adapter holds the task that THIS CALL
   * names. So no BPMS has to be asked for it.
   * <p>
   * VanillaBP wrote that record while the handler of the task ran, in the database of the
   * workflow aggregate. It names the adapter which delivered the task, and it says whether
   * the application has closed that task since. Both answers are exactly what the walk over
   * the adapters would ask a BPMS for, with one round trip per operation. On Camunda 8 it is
   * the very command which the adapter's phase one sends again a moment later.
   * <p>
   * The CALL decides whether the record can answer, not the operation. A call which names a
   * task asks about that task, however the operation is elected. Pushing a changed aggregate
   * into the scope of a task is the case where the two differ. The values land in the
   * workflow, and the task which the call names says where. As long as that task is open, the
   * BPMS which holds it is the BPMS which holds the workflow around it. That is why the answer
   * stays one about a task (see decision 30 in the repository's DECISIONS.md). A task which is
   * over says nothing about the workflow around it. So a closed record only answers the
   * operations which end the task themselves.
   * <p>
   * The record is looked for under every BPMN process id which this workflow service serves,
   * this instance's own id first. A task of a secondary process was delivered to the instance
   * of THAT process. So its record has the secondary id, while the application completes the
   * task on the primary process service. A read of the own id alone found nothing, exactly
   * for the tasks which a called process left open ({@link #setBpmnProcessIdsToReadUnder(List)}).
   * <p>
   * <code>null</code> means that the record cannot answer. Then everything happens as before.
   * That is the case without a store, with deliveries not deduplicated, when the retention
   * deleted the record, with a BPMS which reports no delivery identity, for a workflow started
   * before this version was deployed, or for an adapter which is not configured any more.
   * This fallback keeps the record a hint and not a registry.
   *
   * @param <A> The workflow-aggregate type which the adapters' process services serve
   * @param operation The operation being elected for
   * @param workflowAggregateId The workflow aggregate the operation is about
   * @param args The operation's arguments, which name the task
   * @param adapterProcessServices The prioritized adapters of this BPMN process
   * @return The location, or <code>null</code> where the record cannot answer
   */
  public <A> WorkflowLocator.Location<A> locate(
      final PhaseOperation operation,
      final Object workflowAggregateId,
      final Map<String, String> args,
      final List<MigratableProcessService<A>> adapterProcessServices) {

    if (workflowAggregateId == null) {
      return null;
    }
    final var taskId = theTaskNamedBy(args);
    if (taskId == null) {
      return null;
    }
    final var deliveryLog = resolveLog();
    if (deliveryLog == null) {
      return null;
    }
    final var record = recordOfTaskUnderAnyServedId(deliveryLog, workflowAggregateId.toString(), taskId);
    if ((record == null) || (record.adapterId() == null)) {
      return null;
    }
    if (namesAnotherKindOfTask(record, operation)) {
      // the caller named a task of one kind, and asks for a command of the other kind (for
      // example the id of a user task handed to a job command). Electing from the record would
      // send that command to the BPMS which really holds the task. The BPMS would answer "no
      // such job" at dispatch time, long after the caller was gone. So the record does not
      // answer this election. The adapters are asked, each of them says it knows no such task,
      // and the failure says which kind the id is (see
      // MigrationProcessService#unknownToEveryBpms)
      log.debug(
          "Task '{}' of aggregate '{}' was delivered as {} while {} asks a BPMS about {} - "
              + "probing instead",
          taskId,
          workflowAggregateId,
          record.taskKind(),
          operation.name(),
          kindAskedAboutBy(operation));
      return null;
    }
    final var adapter = adapterProcessServices
        .stream()
        .filter(candidate -> candidate.getAdapterId().equals(record.adapterId()))
        .findFirst()
        .orElse(null);
    if (adapter == null) {
      // the adapter which delivered the task is no longer prioritized for this workflow. The
      // walk elects from the configuration as it is now
      log.debug(
          "Adapter '{}' recorded for task '{}' of aggregate '{}' is not a prioritized adapter - "
              + "probing instead",
          record.adapterId(),
          taskId,
          workflowAggregateId);
      return null;
    }
    final var taskIsOpen = record.taskClosedAt() == null;
    if (!taskIsOpen && !endsTheTaskItNames(operation)) {
      // a task which is over says nothing about the workflow around it. The scope into which
      // the push writes outlives the task, and so may the workflow. Only an operation which
      // ends the task itself may read a closed record as "there is nothing left to do
      // here"
      log.debug(
          "Task '{}' of aggregate '{}' was closed at {}, which does not say whether its workflow "
              + "still runs - probing instead",
          taskId,
          workflowAggregateId,
          record.taskClosedAt());
      return null;
    }
    if (!taskIsOpen && belongsToAnEarlierWorkflow(deliveryLog, workflowAggregateId, record)) {
      // the aggregate runs a newer workflow than the one which wrote this record. After a
      // BPMS was reset, that newer workflow may have a task with the same id, and the
      // closed record would turn its completion into a no-op. Asking the BPMS costs one
      // round trip and gives the answer of the BPMS which really holds the task
      log.debug(
          "Task '{}' of aggregate '{}' was closed at {} in a record of workflow '{}', which is "
              + "older than the workflow this aggregate runs now - probing instead",
          taskId,
          workflowAggregateId,
          record.taskClosedAt(),
          record.workflowId());
      return null;
    }
    metrics
        .taskElectionAnsweredFromRecord(record.adapterId(), workflowModuleId, bpmnProcessId, operation.name());
    log.debug(
        "Adapter '{}' delivered task '{}' of aggregate '{}' and the task is {} - no BPMS is asked "
            + "which of them holds it",
        record.adapterId(),
        taskId,
        workflowAggregateId,
        taskIsOpen
            ? "still open"
            : "closed since %s".formatted(record.taskClosedAt()));
    return new WorkflowLocator.Location<>(
        taskIsOpen
            ? WorkflowAwareness.ACTIVE
            : WorkflowAwareness.COMPLETED, adapter, null, WorkflowLocator.Source.THE_RECORD_OF_THE_TASK);

  }

  /**
   * Whether a record was written for an earlier workflow of this aggregate than the one which
   * runs now.
   * <p>
   * The row about the start of a workflow moves to the newer workflow when the aggregate
   * starts a second one, and its moment moves with it. A task record which is older than that
   * row, and names another workflow, therefore belongs to the workflow before. Usually that
   * workflow ended, and its records were released with it. They are still there only where
   * the BPMS lost the workflow without telling anybody, which a reset BPMS does. Such a BPMS
   * may hand out the id of the old task again, to a task of the new workflow.
   * <p>
   * It only answers <code>true</code> where it is sure. Without a start row, without a
   * moment, or for the same workflow it answers <code>false</code>, and the record answers as
   * before. A start row which cannot be read counts as <code>true</code>. Then the election
   * asks the BPMS, which is what it did before the record existed.
   *
   * @param deliveryLog The store to ask
   * @param workflowAggregateId The workflow aggregate the operation is about
   * @param record The record of the task the call names
   * @return Whether the record belongs to an earlier workflow
   */
  private boolean belongsToAnEarlierWorkflow(
      final TaskDeliveryLog deliveryLog,
      final Object workflowAggregateId,
      final TaskDelivery record) {

    final TaskDelivery started;
    try {
      started = startRowOf(deliveryLog, workflowAggregateId);
    } catch (final RuntimeException e) {
      log.debug(
          "Could not read the start of the workflow of aggregate '{}' (BPMN process '{}' of "
              + "workflow module '{}')",
          workflowAggregateId,
          bpmnProcessId,
          workflowModuleId,
          e);
      return true;
    }
    return (started != null) && (started.recordedAt() != null) && (record.recordedAt() != null) && record.recordedAt()
        .isBefore(started.recordedAt()) && !java.util.Objects.equals(started.workflowId(), record.workflowId());

  }

  /**
   * Writes into the record that the application's completion or cancellation of a task
   * reached the BPMS. It does that here, and not when the caller asked. Until this moment the
   * task is still open, and its redeliveries still renew the lock which the BPMS holds on it.
   * <p>
   * A failure is reported and swallowed. The operation itself went through, and the outbox
   * entry is done. Repeating a dispatch which succeeded, just because a mark did not, is the
   * worse of the two. What is lost is one BPMS round trip on the next operation which names
   * that task.
   * <p>
   * It asks the OPERATION and not the call, unlike the election in
   * {@link #locate(PhaseOperation, Object, Map, List)}. A call which only names a task leaves
   * that task open. Pushing a changed aggregate into its scope completes nothing. So writing
   * the moment of a completion there would close a record while the BPMS still hands out the
   * task.
   * <p>
   * The row is looked for under every BPMN process id which this workflow service serves, the
   * own id first. The first one marked ends the search. The delivery which opened that row
   * may have come from a secondary process. Then the row does not have the id which the
   * application called.
   *
   * @param operation The operation which was dispatched
   * @param workflowAggregateId The workflow aggregate it was about
   * @param args The operation's arguments, which name the task
   * @param subject The workflow the operation was about, as the message names it
   */
  public void writeDownThatTheTaskIsClosed(
      final PhaseOperation operation,
      final Object workflowAggregateId,
      final Map<String, String> args,
      final String subject) {

    if (!endsTheTaskItNames(operation) || (workflowAggregateId == null)) {
      return;
    }
    final var taskId = theTaskNamedBy(args);
    if (taskId == null) {
      return;
    }
    final var deliveryLog = resolveLog();
    if (deliveryLog == null) {
      return;
    }
    try {
      markTaskClosedWhereTheRecordSits(deliveryLog, workflowAggregateId.toString(), taskId);
    } catch (final RuntimeException e) {
      if (io.vanillabp.integration.adapter.migration.transaction.TransactionLoss.endedTheTransaction(e)) {
        // the database ended the transaction of the dispatch. It cannot commit any more,
        // whatever this method does. So the failure is passed on, and the outbox repeats
        // the dispatch
        log.warn(
            "Task '{}' of {} was closed in its BPMS, and marking its delivery record met another "
                + "writer of the same record. The database ended the transaction of the "
                + "dispatch, so the dispatch fails and the outbox repeats it: {}",
            taskId,
            subject,
            e.toString());
        throw e;
      }
      log.warn(
          "Task '{}' of {} was closed in its BPMS, but the delivery record could not be marked "
              + "accordingly - the next operation naming this task asks the configured BPMS again "
              + "instead of being answered from the record",
          taskId,
          subject,
          e);
    }

  }

  /**
   * Writes into the record that the BPMS itself ended the task. This is the other half of
   * {@link #writeDownThatTheTaskIsClosed(PhaseOperation, Object, Map, String)}, for the tasks
   * which nobody in the application asked to close.
   * <p>
   * It is called on the DELIVERY path, inside the transaction of the delivery. The mark is
   * safe there, for the same reason it is not safe when a caller merely asks. A task which the
   * BPMS cancelled is never handed out again. So there is no lock left for a redelivery to
   * renew. Without the mark, the record of that task stays open until the retention deletes
   * it. And everything which reads the open work of a workflow reads a task which is gone.
   * <p>
   * A failure is not swallowed. The mark and the record of this delivery are written in one
   * transaction. A delivery which cannot close the task it just reported as cancelled would
   * leave the store saying two different things about that task.
   *
   * @param deliveryLog The store to write to, <code>null</code> where there is none
   * @param context The invocation context of the cancelling delivery
   */
  public void writeDownThatTheBpmsEndedTheTask(
      final TaskDeliveryLog deliveryLog,
      final TaskInvocationContext context) {

    if ((deliveryLog == null) || (context.getTaskId() == null) || (context.getWorkflowAggregateId() == null)) {
      return;
    }
    markTaskClosedWhereTheRecordSits(deliveryLog, context.getWorkflowAggregateId(), context.getTaskId());

  }

  /**
   * Whether the operation ENDS the task it names. An operation elected by whoever holds a
   * task does that: it completes it or cancels it. An operation elected by whoever holds the
   * WORKFLOW may name a task as well. Then it says where its values go, not that the task is
   * finished.
   */
  private static boolean endsTheTaskItNames(
      final PhaseOperation operation) {

    return (operation.election() == Election.HOLDS_THE_TASK) || (operation.election() == Election.HOLDS_THE_USER_TASK);

  }

  /**
   * Which kind of task an operation asks a BPMS about, which is the election it uses. A task
   * and a user task are two questions, because their ids live in namespaces of their own.
   *
   * @param operation The operation being elected for
   * @return The kind, or <code>null</code> where the operation asks about no task at all.
   *         That is every operation about the workflow, however it names a task
   */
  public static TaskKind kindAskedAboutBy(
      final PhaseOperation operation) {

    return switch (operation.election()) {
      case HOLDS_THE_TASK -> TaskKind.TASK;
      case HOLDS_THE_USER_TASK -> TaskKind.USER_TASK;
      default -> null;
    };

  }

  /**
   * Whether the record says that the id belongs to the OTHER kind of task than the one which
   * this operation asks a BPMS about.
   * <p>
   * Both sides have to say something. A record written by an adapter which does not report
   * the kind names none. And an operation about the workflow asks about no kind. Then neither
   * contradicts anything, and everything stays as it was.
   *
   * @param record The record of the task the call names
   * @param operation The operation being elected for
   * @return Whether the two name different kinds
   */
  private static boolean namesAnotherKindOfTask(
      final TaskDelivery record,
      final PhaseOperation operation) {

    final var asked = kindAskedAboutBy(operation);
    final var recorded = kindNamedBy(record.taskKind());
    return (asked != null) && (recorded != null) && (recorded != asked);

  }

  /**
   * The name under which a store keeps a kind of task: the enum's own name. The outcome of a
   * delivery travels into a record the same way.
   *
   * @param kind The kind the delivering adapter reported, or <code>null</code>
   * @return The name, or <code>null</code> where the adapter reported none
   */
  private static String nameOf(
      final TaskKind kind) {

    return kind == null
        ? null
        : kind.name();

  }

  /**
   * The kind which a record names, or <code>null</code> where it names nothing that this
   * version knows. A record written by a NEWER version of VanillaBP may hold a kind which did
   * not exist yet. A kind which nobody here understands says nothing. Otherwise it would count
   * as a contradiction, and send a caller to a method of a kind which nobody knows.
   *
   * @param recordedKind The text the record holds, which may be <code>null</code>
   * @return The kind, or <code>null</code>
   */
  private static TaskKind kindNamedBy(
      final String recordedKind) {

    if (recordedKind == null) {
      return null;
    }
    for (final var kind : TaskKind.values()) {
      if (kind.name().equals(recordedKind)) {
        return kind;
      }
    }
    return null;

  }

  /**
   * The kind of task as which the id that a call names was delivered, read from the record of
   * that task. The failure of an operation which no BPMS could serve says this, instead of
   * listing what the id could be.
   * <p>
   * It answers <code>null</code> where nothing is known, and that is the ordinary case: an
   * application without a store, an adapter which does not report the kind, a record which
   * the retention deleted, or a task which was never delivered under this id at all. A failure
   * of the store is swallowed here, unlike everywhere else. A message is being built for a
   * failure which the caller already has. Replacing it with a second one would hide the
   * first.
   *
   * @param workflowAggregateId The workflow aggregate the operation is about
   * @param args The operation's arguments, which name the task
   * @return The kind the record names, or <code>null</code>
   */
  public TaskKind recordedKindOfTheTaskNamedBy(
      final Object workflowAggregateId,
      final Map<String, String> args) {

    if (workflowAggregateId == null) {
      return null;
    }
    final var taskId = theTaskNamedBy(args);
    if (taskId == null) {
      return null;
    }
    final var deliveryLog = resolveLog();
    if (deliveryLog == null) {
      return null;
    }
    try {
      final var record = recordOfTaskUnderAnyServedId(deliveryLog, workflowAggregateId.toString(), taskId);
      return record == null
          ? null
          : kindNamedBy(record.taskKind());
    } catch (final RuntimeException e) {
      log
          .debug(
              "Could not read which kind of task '{}' of aggregate '{}' (BPMN process '{}' of "
                  + "workflow module '{}') was delivered as",
              taskId,
              workflowAggregateId,
              bpmnProcessId,
              workflowModuleId,
              e);
      return null;
    }

  }

  /**
   * How long a record is kept. A caller who got no sharper answer has to know this. A task
   * completed longer ago than this has no record left from which to read the kind.
   *
   * @return The retention, or <code>null</code> where no configuration was bound (tests)
   */
  public Duration retentionOfTheRecords() {

    return properties == null
        ? null
        : properties.resolvedDeliveryRetention();

  }

  /**
   * The BPMS' own id of the workflow of the given aggregate, as far as a record knows one.
   * <p>
   * There are two reads, in this order. The row about the START of that workflow comes first,
   * under every BPMN process id which this workflow service serves. It is a lookup by key. It
   * exists from the moment the workflow was created, and it holds the id of the workflow
   * which this aggregate IS. The OPEN records of the aggregate are the second read. It answers
   * for a workflow started before the start row existed, and for one whose start row the
   * retention took. That read only looks under this process' own id. A task of a called
   * process names the instance of the called process, and that instance is not the workflow
   * of the aggregate. Either way, a workflow which VanillaBP heard about is named here after
   * a restart. The election cache cannot promise that. The first row which names a workflow
   * answers, because the rows of one aggregate and one BPMN process belong to one workflow.
   * <p>
   * It is a hint and never an answer. It says what was true when the delivery ran, not
   * whether the workflow still runs. An adapter which reports no workflow id leaves nothing
   * here.
   *
   * @param workflowAggregateId The workflow aggregate the caller is asking about
   * @return The workflow's id in the BPMS, or <code>null</code> where no record knows one
   */
  public String workflowIdOf(
      final Object workflowAggregateId) {

    if (workflowAggregateId == null) {
      return null;
    }
    final var deliveryLog = resolveLog();
    if (deliveryLog == null) {
      return null;
    }
    try {
      for (final var candidate : bpmnProcessIdsToReadUnder) {
        final var started = deliveryLog
            .workflowStartOf(workflowModuleId, candidate, workflowAggregateId.toString())
            .map(TaskDelivery::workflowId)
            .filter(java.util.Objects::nonNull)
            .orElse(null);
        if (started != null) {
          return started;
        }
      }
      // the open tasks of THIS process only. A task of a called process names the instance of
      // that process, which is not the workflow of the aggregate
      final var known = deliveryLog
          .openTasksOfAggregate(workflowModuleId, bpmnProcessId, workflowAggregateId.toString())
          .stream()
          .map(TaskDelivery::workflowId)
          .filter(java.util.Objects::nonNull)
          .findFirst()
          .orElse(null);
      if (known != null) {
        return known;
      }
    } catch (final RuntimeException e) {
      // a hint which nobody can read is a hint which nobody has. The election runs either
      // way, one round trip slower
      log
          .debug(
              "Could not read which workflow of the BPMS aggregate '{}' (BPMN process '{}' of "
                  + "workflow module '{}') belongs to",
              workflowAggregateId,
              bpmnProcessId,
              workflowModuleId,
              e);
    }
    return null;

  }

  /**
   * The BPMS' own id of the workflow of the given aggregate, together with the version of the
   * process definition on which it runs and the adapter of the row, as far as a record knows
   * them.
   * <p>
   * The id comes from where {@link #workflowIdOf(Object)} takes it, in the same order. The
   * version comes from the same row. Where the start row names no version, an OPEN delivery of
   * that same workflow may. It is read second. The start may have been reported by an adapter
   * which did not know the version yet, while every delivery of that workflow brings it along.
   * A version is only taken from a row of THIS BPMN process. A task of a called process
   * belongs to the same workflow, but it has the version of the called process, which says
   * nothing about this one.
   *
   * @param workflowAggregateId The workflow aggregate the caller is asking about
   * @return The workflow's id and version, or <code>null</code> where no record knows the id
   */
  public io.vanillabp.integration.extension.spi.election.WorkflowStart workflowStartOf(
      final Object workflowAggregateId) {

    if (workflowAggregateId == null) {
      return null;
    }
    final var deliveryLog = resolveLog();
    if (deliveryLog == null) {
      return null;
    }
    try {
      final var started = startRowOf(deliveryLog, workflowAggregateId);
      if (started != null) {
        return startOf(
            started.adapterId(),
            started.workflowId(),
            versionOfThisProcess(started) != null
                ? versionOfThisProcess(started)
                : versionOfAnOpenTask(deliveryLog, workflowAggregateId, started.workflowId()));
      }
      // the same rule as for the id alone. An open task of a called process names an instance
      // which is not the workflow of the aggregate
      final var known = deliveryLog
          .openTasksOfAggregate(workflowModuleId, bpmnProcessId, workflowAggregateId.toString())
          .stream()
          .filter(row -> row.workflowId() != null)
          .findFirst()
          .orElse(null);
      if (known != null) {
        return startOf(
            known.adapterId(),
            known.workflowId(),
            versionOfThisProcess(known) != null
                ? versionOfThisProcess(known)
                : versionOfAnOpenTask(deliveryLog, workflowAggregateId, known.workflowId()));
      }
    } catch (final RuntimeException e) {
      // the same as for the id alone: a record which nobody can read is a record which nobody
      // has
      log
          .debug(
              "Could not read which workflow of the BPMS aggregate '{}' (BPMN process '{}' of "
                  + "workflow module '{}') belongs to",
              workflowAggregateId,
              bpmnProcessId,
              workflowModuleId,
              e);
    }
    return null;

  }

  /**
   * The open user tasks of the workflow of the given aggregate, read from the open records
   * under every BPMN process id which this workflow service serves, the own id first. A row of
   * a task has the instance in which the task runs. For a task of a called process, that is
   * not the workflow of the aggregate. The workflow is taken from the start row, so a reader
   * gets both.
   *
   * @param workflowAggregateId The workflow aggregate the caller is asking about
   * @return The open user tasks, oldest delivery first. Empty where there are none, or where
   *         the log cannot be read
   */
  public List<io.vanillabp.integration.extension.spi.election.OpenUserTask> openUserTasksOf(
      final Object workflowAggregateId) {

    if (workflowAggregateId == null) {
      return List.of();
    }
    final var deliveryLog = resolveLog();
    if (deliveryLog == null) {
      return List.of();
    }
    try {
      final var rows = new java.util.ArrayList<TaskDelivery>();
      for (final var candidate : bpmnProcessIdsToReadUnder) {
        deliveryLog
            .openTasksOfAggregate(workflowModuleId, candidate, workflowAggregateId.toString())
            .stream()
            .filter(row -> TaskKind.USER_TASK.name().equals(row.taskKind()))
            .forEach(rows::add);
      }
      if (rows.isEmpty()) {
        return List.of();
      }
      // each list of ids is oldest first, and a reader expects that order across all of them
      rows.sort(java.util.Comparator
          .comparing(TaskDelivery::recordedAt, java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())));
      final var started = startRowOf(deliveryLog, workflowAggregateId);
      final var workflowId = started == null
          ? null
          : started.workflowId();
      return rows
          .stream()
          .map(row -> new io.vanillabp.integration.extension.spi.election.OpenUserTask(
              row.adapterId(), workflowId, row.workflowId(), row.bpmnProcessId(), row.taskId(), row
                  .taskDefinition(), row.bpmnElementId(), row.processVersion()))
          .toList();
    } catch (final RuntimeException e) {
      // the same as for the id: a record which nobody can read is a record which nobody has.
      // The caller was told that an empty list may mean exactly this
      log
          .debug(
              "Could not read the open user tasks of aggregate '{}' (BPMN process '{}' of workflow "
                  + "module '{}')",
              workflowAggregateId,
              bpmnProcessId,
              workflowModuleId,
              e);
      return List.of();
    }

  }

  /**
   * The row written when the workflow of the given aggregate started, and nothing else. No
   * open task stands in for it. The adapter of that row started the workflow, and a workflow
   * does not change its BPMS. So the election reads this before it asks any BPMS.
   *
   * @param workflowAggregateId The workflow aggregate the caller is asking about
   * @return The start row which names a workflow, or <code>null</code> where there is none,
   *         or where it cannot be read
   */
  public TaskDelivery workflowStartRowOf(
      final Object workflowAggregateId) {

    if (workflowAggregateId == null) {
      return null;
    }
    final var deliveryLog = resolveLog();
    if (deliveryLog == null) {
      return null;
    }
    try {
      return startRowOf(deliveryLog, workflowAggregateId);
    } catch (final RuntimeException e) {
      // a row which nobody can read is a row which nobody has. The election asks the BPMS as
      // before
      log
          .debug(
              "Could not read the start of the workflow of aggregate '{}' (BPMN process '{}' of "
                  + "workflow module '{}')",
              workflowAggregateId,
              bpmnProcessId,
              workflowModuleId,
              e);
      return null;
    }

  }

  /**
   * What the delivery log says about the start of a workflow whose workflow aggregate is not
   * stored here. The row written at the start tells the two situations of such a delivery
   * apart. A row which names this very workflow means that this application started it, and
   * its aggregate was deleted. No row at all means that another application most likely owns
   * it.
   * <p>
   * Nothing is known where there is no log, where it cannot be read, where the delivery names
   * no workflow to compare with, or where the row names another workflow. A task of a called
   * process names the instance of that process and not the workflow of the aggregate. So it
   * ends up in the last case, and the refusal names both situations, as before rows were
   * written.
   *
   * @param workflowAggregateId The workflow aggregate id the BPMS named, as it arrived
   * @param workflowId The BPMS' own id of the workflow the delivery belongs to, or
   *          <code>null</code> where the delivery carried none
   * @return What the log says, never <code>null</code>
   */
  public DeliveryOfAnUnknownWorkflowException.StartRecord startRecordOfAnUnknownWorkflow(
      final String workflowAggregateId,
      final String workflowId) {

    if ((workflowAggregateId == null) || (workflowId == null) || workflowId.isBlank()) {
      return DeliveryOfAnUnknownWorkflowException.StartRecord.NOT_KNOWN;
    }
    final var deliveryLog = resolveLog();
    if (deliveryLog == null) {
      return DeliveryOfAnUnknownWorkflowException.StartRecord.NOT_KNOWN;
    }
    try {
      final var started = startRowOf(deliveryLog, workflowAggregateId);
      if (started == null) {
        return DeliveryOfAnUnknownWorkflowException.StartRecord.NOT_STARTED_HERE;
      }
      return workflowId.equals(started.workflowId())
          ? DeliveryOfAnUnknownWorkflowException.StartRecord.STARTED_HERE
          : DeliveryOfAnUnknownWorkflowException.StartRecord.NOT_KNOWN;
    } catch (final RuntimeException e) {
      // a row which nobody can read says nothing. So the refusal names both situations
      log
          .debug(
              "Could not read the start of the workflow of aggregate '{}' (BPMN process '{}' of "
                  + "workflow module '{}')",
              workflowAggregateId,
              bpmnProcessId,
              workflowModuleId,
              e);
      return DeliveryOfAnUnknownWorkflowException.StartRecord.NOT_KNOWN;
    }

  }

  /**
   * The row of the task which an operation names, where the operation names one. That row was
   * written when the adapter left the task open. It names the BPMS' own id of the workflow in
   * which the task runs, its element and its kind. Phase two hands it to the adapter, which
   * can then address the task without searching for it (see decision 114 in the repository's
   * DECISIONS.md).
   *
   * @param workflowAggregateId The workflow aggregate the operation is about
   * @param args The arguments of the operation
   * @return The row, or <code>null</code> where the operation names no task, where there is
   *         no row, or where it cannot be read
   */
  public TaskDelivery taskRowOf(
      final Object workflowAggregateId,
      final Map<String, String> args) {

    final var taskId = theTaskNamedBy(args);
    if ((workflowAggregateId == null) || (taskId == null)) {
      return null;
    }
    final var deliveryLog = resolveLog();
    if (deliveryLog == null) {
      return null;
    }
    try {
      return recordOfTaskUnderAnyServedId(deliveryLog, workflowAggregateId.toString(), taskId);
    } catch (final RuntimeException e) {
      // a row which nobody can read is a row which nobody has. The adapter searches as before
      log
          .debug(
              "Could not read the row of task '{}' of aggregate '{}' (BPMN process '{}' of workflow "
                  + "module '{}')",
              taskId,
              workflowAggregateId,
              bpmnProcessId,
              workflowModuleId,
              e);
      return null;
    }

  }

  /**
   * The start row of the workflow of that aggregate, under every BPMN process id which this
   * workflow service serves, the own id first.
   */
  private TaskDelivery startRowOf(
      final TaskDeliveryLog deliveryLog,
      final Object workflowAggregateId) {

    for (final var candidate : bpmnProcessIdsToReadUnder) {
      final var started = deliveryLog
          .workflowStartOf(workflowModuleId, candidate, workflowAggregateId.toString())
          .filter(row -> row.workflowId() != null)
          .orElse(null);
      if (started != null) {
        return started;
      }
    }
    return null;

  }

  /**
   * What a reader is told about a workflow, including whether an empty version may still
   * come.
   */
  private io.vanillabp.integration.extension.spi.election.WorkflowStart startOf(
      final String adapterId,
      final String workflowId,
      final String processVersion) {

    final var versions = processVersions;
    return new io.vanillabp.integration.extension.spi.election.WorkflowStart(
        adapterId, workflowId, processVersion, (versions != null) && versions
            .reportsVersions(adapterId, workflowModuleId, bpmnProcessId));

  }

  /**
   * The version which a row names, where the row belongs to this BPMN process. A row of a
   * called process has the version of THAT process.
   */
  private String versionOfThisProcess(
      final TaskDelivery row) {

    final var version = row.processVersion();
    return bpmnProcessId.equals(row.bpmnProcessId()) && (version != null) && !version.isBlank()
        ? version
        : null;

  }

  /**
   * The version which an open delivery of the given workflow names, read under this BPMN
   * process only, or <code>null</code> where none does.
   */
  private String versionOfAnOpenTask(
      final TaskDeliveryLog deliveryLog,
      final Object workflowAggregateId,
      final String workflowId) {

    return deliveryLog
        .openTasksOfAggregate(workflowModuleId, bpmnProcessId, workflowAggregateId.toString())
        .stream()
        .filter(row -> workflowId.equals(row.workflowId()))
        .map(this::versionOfThisProcess)
        .filter(java.util.Objects::nonNull)
        .findFirst()
        .orElse(null);

  }

  /**
   * The record of the given task, looked for under every BPMN process id which this workflow
   * service serves, the own id first. The first one found wins. A task id belongs to one
   * activation of one process, so there is nothing to choose between.
   *
   * @param deliveryLog The store to ask
   * @param workflowAggregateId The workflow aggregate in serialized form
   * @param taskId The BPMS' identity of the task
   * @return The record or <code>null</code> where no id holds one
   */
  private TaskDelivery recordOfTaskUnderAnyServedId(
      final TaskDeliveryLog deliveryLog,
      final String workflowAggregateId,
      final String taskId) {

    for (final var candidate : bpmnProcessIdsToReadUnder) {
      final var record = deliveryLog
          .recordOfTask(workflowModuleId, candidate, workflowAggregateId, taskId)
          .orElse(null);
      if (record != null) {
        return record;
      }
    }
    return null;

  }

  /**
   * Marks the record of the given task closed, under whichever BPMN process id holds it. It
   * stops at the first id whose record was marked. So a service which serves one process
   * pays exactly the one update it always paid.
   *
   * @param deliveryLog The store to write to
   * @param workflowAggregateId The workflow aggregate in serialized form
   * @param taskId The BPMS' identity of the closed task
   */
  private void markTaskClosedWhereTheRecordSits(
      final TaskDeliveryLog deliveryLog,
      final String workflowAggregateId,
      final String taskId) {

    for (final var candidate : bpmnProcessIdsToReadUnder) {
      if (deliveryLog.markTaskClosed(workflowModuleId, candidate, workflowAggregateId, taskId) > 0) {
        return;
      }
    }

  }

  /**
   * The task which a call names, or <code>null</code> where it names none. This decides
   * whether the record of a task can be asked at all.
   */
  private static String theTaskNamedBy(
      final Map<String, String> args) {

    final var taskId = args.get(PhaseTwoCall.ARG_TASK_ID);
    return ((taskId == null) || taskId.isBlank())
        ? null
        : taskId;

  }

}
