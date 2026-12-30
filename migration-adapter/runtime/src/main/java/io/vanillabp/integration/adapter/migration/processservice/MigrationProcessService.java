package io.vanillabp.integration.adapter.migration.processservice;

import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.slf4j.MDC;

import io.vanillabp.integration.adapter.migration.config.DeliveryProperties;
import io.vanillabp.integration.adapter.migration.config.MigrationAdapterProperties;
import io.vanillabp.integration.adapter.migration.observability.CoreStep;
import io.vanillabp.integration.adapter.migration.observability.VanillaBpMetrics;
import io.vanillabp.integration.adapter.migration.transaction.AggregateWrite;
import io.vanillabp.integration.adapter.migration.transaction.TransactionForm;
import io.vanillabp.integration.adapter.migration.workflowtask.WorkflowTaskHandler;
import io.vanillabp.integration.adapter.spi.MigratableProcessService;
import io.vanillabp.integration.adapter.spi.PhaseOneRequest;
import io.vanillabp.integration.adapter.spi.PhaseOperationHandler;
import io.vanillabp.integration.adapter.spi.PhaseOperationNotSupported;
import io.vanillabp.integration.adapter.spi.PhaseTwoFailureKind;
import io.vanillabp.integration.adapter.spi.PhaseTwoRequest;
import io.vanillabp.integration.adapter.spi.WorkflowAwareness;
import io.vanillabp.integration.adapter.spi.WorkflowScope;
import io.vanillabp.integration.adapter.spi.WorkflowVisibilityDelay;
import io.vanillabp.integration.adapter.spi.workflowtask.DeliveryOfAnUnknownWorkflowException;
import io.vanillabp.integration.adapter.spi.workflowtask.TaskInvocationContext;
import io.vanillabp.integration.adapter.spi.workflowtask.TaskKind;
import io.vanillabp.integration.adapter.spi.workflowtask.WorkflowTaskOutcome;
import io.vanillabp.integration.extension.spi.resolver.PhaseTwoOutboxResolver;
import io.vanillabp.integration.extension.spi.resolver.TaskDeliveryLogResolver;
import io.vanillabp.integration.extension.spi.resolver.TransactionRunnerResolver;
import io.vanillabp.integration.spi.AggregatePersistenceAware;
import io.vanillabp.integration.spi.Election;
import io.vanillabp.integration.spi.PhaseOperation;
import io.vanillabp.integration.spi.PhaseTwoBpmsBusy;
import io.vanillabp.integration.spi.PhaseTwoCall;
import io.vanillabp.integration.spi.PhaseTwoOutbox;
import io.vanillabp.integration.spi.PhaseTwoPermanentFailure;
import io.vanillabp.integration.spi.PhaseTwoRetryLater;
import io.vanillabp.integration.spi.RunningActivation;
import io.vanillabp.integration.spi.TaskDelivery;
import io.vanillabp.integration.spi.TaskDeliveryLog;
import io.vanillabp.integration.spi.TransactionRunner;
import io.vanillabp.integration.spi.WorkflowAdapterCache;
import io.vanillabp.integration.spi.observability.DebugTrail;
import io.vanillabp.integration.spi.observability.LogContext;
import io.vanillabp.spi.process.ProcessDefinition;
import io.vanillabp.spi.process.TaskNotFoundException;
import io.vanillabp.spi.process.WorkflowHistory;
import io.vanillabp.spi.process.WorkflowNotFoundException;
import io.vanillabp.spi.service.TaskException;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

/**
 * Every {@code ProcessService} call of an application ends up here. There is one instance per
 * workflow module and BPMN process. It saves the workflow aggregate, elects the adapter which
 * holds the workflow, runs the part of the operation which may run before the caller commits,
 * and hands the rest to the phase-two outbox.
 * <p>
 * The methods below share an order, and that order is the order of the guarantees. The
 * aggregate is saved in the caller's transaction. So an operation which the application rolls
 * back leaves no trace anywhere. What follows only ASKS the BPMS. That keeps a guiding error
 * synchronous: it is thrown where the application made the call (decision 3 in the
 * repository's DECISIONS.md). What changes the BPMS is planned as an outbox entry and executed
 * after the commit (decision 2 in the repository's DECISIONS.md). That is why every one of
 * those steps has to survive being executed twice.
 * <p>
 * Two more rules of this class are written down, because other places rely on them. The
 * adapter classifies a failure of phase two, and this class judges it (decision 12 in the
 * repository's DECISIONS.md). And the work runs in the transaction resolved for THIS
 * aggregate, not in the platform's (decision 11 in the repository's DECISIONS.md).
 *
 * @param <A> The workflow-aggregate type of this BPMN process: the class which a
 *          <code>&#64;WorkflowService</code> of the application names
 */
@Slf4j
// see decision 1 in the repository's DECISIONS.md
@SuppressWarnings("LombokGetterMayBeUsed")
public class MigrationProcessService<A> {

  @Getter
  private final String workflowModuleId;

  @Getter
  private final String bpmnProcessId;

  @Getter
  private final Class<A> workflowAggregateClass;

  /**
   * The known adapters. The key is the adapter id, the value is the adapter type.
   */
  @Getter
  private final Map<String, String> adapters;

  /**
   * The adapter ids, sorted by priority.
   */
  @Getter
  private final List<String> prioritizedAdapters;

  private final List<MigratableProcessService<A>> adapterProcessServices;

  /**
   * The process services of every adapter to which the workflow module is DEPLOYED. These
   * are more than the prioritized adapters of this process whenever another workflow of the
   * module elects a different BPMS. A broadcast signal goes to all of them. While a migration
   * runs, workflows which wait for the signal may well live in more than one BPMS.
   */
  private final List<MigratableProcessService<A>> deploymentAdapterProcessServices;

  private final AggregatePersistenceAware<A> aggregatePersistenceSupport;

  /**
   * The type of the aggregate's ID property, or <code>null</code> if it cannot be found out
   * (a custom persistence which owns the serialized form). It is found once at construction.
   * It is also checked that it survives the String serialization of the outbox without loss
   * (see {@link AggregateIdRoundTrip}).
   */
  private final Class<?> aggregateIdType;

  /**
   * Resolves the outbox in which phase two of every outbound operation is planned. The
   * platform integration provides it. It may be <code>null</code> in tests.
   * {@link #validatePhaseTwoOutboxAtStartup()} fails the startup with a guiding message when
   * no outbox can be resolved.
   */
  private final PhaseTwoOutboxResolver phaseTwoOutboxResolver;

  /**
   * The outbox resolved for the aggregate of this process service. It is <code>null</code>
   * until it is resolved, at startup in {@link #validatePhaseTwoOutboxAtStartup()}, or
   * lazily as a safety net.
   */
  private volatile PhaseTwoOutbox phaseTwoOutbox;

  /**
   * The election for operations on existing workflows (see {@link WorkflowLocator}).
   */
  private final WorkflowLocator workflowLocator;

  /**
   * The bound <code>vanillabp.*</code> tree. It is kept because adapter-scoped properties
   * are resolved per DELIVERY (workflow module &gt; workflow &gt; task, see
   * {@link MigrationAdapterProperties#resolveForAdapter}).
   */
  private final MigrationAdapterProperties properties;

  /**
   * The leftovers of an adapter id which is gone from the configuration, as far as they were
   * named already. The box folds what a start finds. But a dispatch which meets a stale entry
   * reports after the box was written. There it is a line of its own. A backlog of a
   * thousand entries is owed one message per adapter id and store, not a thousand.
   */
  private final Set<String> leftoversAlreadyNamed = ConcurrentHashMap.newKeySet();

  /**
   * Where a startup check of this process service reports what it found. So the whole start
   * says it once, instead of one line per BPMN process.
   */
  private final io.vanillabp.integration.adapter.migration.startup.StartupFindings findings;

  /**
   * The reading half: what a viewer shows about a workflow. That is the process definitions
   * it uses, their BPMN XML, and its execution history.
   */
  private final WorkflowViewer<A> workflowViewer;

  /**
   * What VanillaBP remembers about the task deliveries of this BPMN process: the
   * deduplication of a repeated delivery, the age of a task left open, and which adapter
   * delivered a task which the application names later.
   */
  private final DeliveryRecords deliveryRecords;

  /**
   * Resolves the transaction in which VanillaBP runs the work on this aggregate. The platform
   * integration provides it. It may be <code>null</code> in tests, and for adapters which hand
   * in their runner directly. Then the runner passed by the caller is used.
   */
  private final TransactionRunnerResolver transactionRunnerResolver;

  /**
   * The runner resolved for the aggregate of this process service. It is <code>null</code>
   * until it is resolved, at startup in {@link #validateTransactionRunnerAtStartup()}, or
   * lazily as a safety net.
   */
  private volatile TransactionRunner transactionRunner;

  /**
   * What the application counts about its deliveries. The platform integration hands it in
   * after construction, because it exists once per application, while process services exist
   * per BPMN process. It is {@link VanillaBpMetrics#NONE} until then, and for an application
   * without a metrics backend.
   */
  private volatile VanillaBpMetrics metrics = VanillaBpMetrics.NONE;

  /**
   * The messages which the adapters reported as starting their processes. A call of
   * {@link #startWorkflowByMessage} is checked against them. The workflow-task registry hands
   * them in when it registers this process service, because the adapters report to the
   * registry. It is <code>null</code> until then, and in a test which builds this service
   * alone. Then nothing is checked.
   */
  private volatile io.vanillabp.integration.adapter.migration.workflowstart.StartMessages startMessages;

  /**
   * Hands over the messages against which a call of {@link #startWorkflowByMessage} is
   * checked. The workflow-task registry calls it when it registers this process service.
   *
   * @param startMessages The messages the adapters reported, never <code>null</code>
   */
  public void checkStartMessagesAgainst(
      final io.vanillabp.integration.adapter.migration.workflowstart.StartMessages startMessages) {

    this.startMessages = startMessages;

  }

  /**
   * Hands over what to count into. The platform integration calls it once the metrics of the
   * application are known. It passes them on to the delivery records. So both count into the
   * same place, and the platform does not have to know that there are two.
   *
   * @param metrics What to count deliveries into, never <code>null</code>
   */
  public void setMetrics(
      final VanillaBpMetrics metrics) {

    this.metrics = metrics == null
        ? VanillaBpMetrics.NONE
        : metrics;
    deliveryRecords.setMetrics(this.metrics);

  }

  /**
   * Starts a process service for one BPMN process of one workflow module. What follows on the
   * builder is what the platform integration knows about that process. See {@link Builder},
   * which refuses to build a service that misses something no application can work
   * without.
   *
   * @param <A> The workflow-aggregate type, taken from the class handed in
   * @param workflowModuleId The workflow module the process belongs to
   * @param bpmnProcessId The plain BPMN process id
   * @param workflowAggregateClass The workflow aggregate of that process
   * @return The builder
   */
  public static <A> Builder<A> forBpmnProcess(
      final String workflowModuleId,
      final String bpmnProcessId,
      final Class<A> workflowAggregateClass) {

    return new Builder<>(workflowModuleId, bpmnProcessId, workflowAggregateClass);

  }

  private MigrationProcessService(
      final Builder<A> builder) {

    final var workflowModuleId = builder.workflowModuleId;
    final var bpmnProcessId = builder.bpmnProcessId;
    final var workflowAggregateClass = builder.workflowAggregateClass;
    final var properties = builder.properties;
    final var aggregatePersistenceSupport = builder.aggregatePersistence;
    final var processServices = builder.processServices;

    this.transactionRunnerResolver = builder.transactionRunnerResolver;
    this.properties = properties;
    this.workflowModuleId = workflowModuleId;
    this.bpmnProcessId = bpmnProcessId;
    this.workflowAggregateClass = workflowAggregateClass;
    this.adapters = properties.adapterTypes();
    this.prioritizedAdapters = properties.getPrioritizedAdaptersFor(workflowModuleId, bpmnProcessId);
    this.aggregatePersistenceSupport = aggregatePersistenceSupport;
    // fail fast: EVERY prioritized adapter id must have a matching process service.
    // Silently dropping one would make workflows start in the wrong BPMS, which is exactly
    // the error VanillaBP is meant to prevent
    this.adapterProcessServices = prioritizedAdapters
        .stream()
        .map(adapterId -> processServices
            .stream()
            .filter(processService -> processService.getAdapterId().equals(adapterId))
            .findFirst()
            .orElseThrow(() -> new IllegalStateException(
                """
                    No VanillaBP adapter serves the prioritized adapter id '%s' configured for BPMN \
                    process '%s' of workflow module '%s'! Likely causes: the adapter's dependency \
                    is missing on the classpath, the adapter id is a typo in \
                    'vanillabp.prioritized-adapters' (or its overrides \
                    'vanillabp.workflow-modules.%s.prioritized-adapters' / \
                    'vanillabp.workflow-modules.%s.workflows.%s.prioritized-adapters'), or the \
                    adapter serves a different adapter id than configured."""
                    .formatted(
                        adapterId,
                        bpmnProcessId,
                        workflowModuleId,
                        workflowModuleId,
                        workflowModuleId,
                        bpmnProcessId))))
        .toList();
    this.deploymentAdapterProcessServices = properties
        .getDeploymentAdaptersFor(workflowModuleId)
        .stream()
        .map(adapterId -> processServices
            .stream()
            .filter(processService -> processService.getAdapterId().equals(adapterId))
            .findFirst()
            .orElse(null))
        .filter(Objects::nonNull)
        .toList();
    this.phaseTwoOutboxResolver = builder.phaseTwoOutboxResolver;

    // startup check: the aggregate's ID has to survive the String serialization of the
    // outbox without loss. Otherwise this fails with a guiding message. A null ID type means
    // that a custom persistence layer owns the serialized form
    this.aggregateIdType = aggregatePersistenceSupport.getAggregateIdType();
    AggregateIdRoundTrip.validateIdTypeConvertible(workflowAggregateClass, aggregateIdType);

    this.findings = MigrationAdapterProperties.startupFindingsOf(properties);

    this.workflowLocator = new WorkflowLocator(workflowModuleId, bpmnProcessId, builder.workflowAdapterCache);

    this.deliveryRecords = new DeliveryRecords(
        workflowModuleId, bpmnProcessId, workflowAggregateClass, properties, builder.taskDeliveryLogResolver);

    this.workflowViewer = new WorkflowViewer<>(
        workflowModuleId, bpmnProcessId, prioritizedAdapters, adapterProcessServices, aggregatePersistenceSupport, workflowLocator, this::workflowScope, this::writtenDownAbout);

  }

  /**
   * Checks AT STARTUP that an outbox is available. A configuration defect must not show up
   * first at runtime. Every adapter needs an outbox, because phase two of every outbound
   * operation is dispatched through it (decision 26 in the repository's DECISIONS.md). The
   * platform integration calls this once the application context is ready, and not while the
   * beans are built. So no persistence infrastructure is created early.
   * <p>
   * A missing outbox is reported, not thrown. It is collected with every other reason not to
   * start and thrown once, at the end of the start. So an application with ten workflows
   * learns about all ten of them in one start.
   */
  public void validatePhaseTwoOutboxAtStartup() {

    if (resolvePhaseTwoOutbox() == null) {
      findings
          .refuse(
              io.vanillabp.integration.spi.startup.StartupTopic.CODE,
              "process '%s' of workflow module '%s'".formatted(bpmnProcessId, workflowModuleId),
              buildNoOutboxMessage(
                  adapterProcessServices
                      .getFirst()
                      .getAdapterId()));
    }

  }

  /**
   * The adapters which serve this workflow, in the order in which they are elected. The
   * startup checks which have to ask every BPMS of a workflow the same question read this.
   *
   * @return The process services of the prioritized adapters, never <code>null</code>
   */
  public List<MigratableProcessService<A>> getAdaptersOfThisWorkflow() {

    return adapterProcessServices;

  }

  /**
   * Checks AFTER THE DEPLOYMENT that every prioritized adapter of this BPMN process can
   * find workflows. It refuses a combination in which one of them cannot.
   * <p>
   * An adapter which cannot ask its BPMS answers the election optimistically. That is right
   * while it is the only BPMS configured, and a guess as soon as it is not. The walk stops at
   * the first <code>ACTIVE</code>. So the guessing adapter takes the operations of every
   * adapter behind it in the list. That is a migration which silently routes half of its
   * workflows to the wrong BPMS.
   * <p>
   * This runs after the deployment and not with the other startup checks. An adapter may only
   * learn what its BPMS can do while it deploys. Camunda 8 finds out about the query API from
   * the first query which fails. It still runs before the workflow processing starts. So
   * nothing has touched a workflow when the message arrives.
   * <p>
   * Where the module does not accept the guessing, the reason is reported and not thrown. It
   * is collected with every other reason not to start, and thrown once, at the end of the
   * start.
   */
  public void validateElectionCapabilityAfterDeployment() {

    if (adapterProcessServices.size() < 2) {
      // nothing to guess between. Whatever the single adapter answers, it is the only BPMS
      // which could hold the workflow
      return;
    }

    final var guessing = adapterProcessServices
        .stream()
        .filter(adapter -> !adapter.canLocateWorkflows())
        .map(MigratableProcessService::getAdapterId)
        .toList();
    if (guessing.isEmpty()) {
      return;
    }

    final var message = """
        The adapter(s) %s cannot ask their BPMS whether it holds a workflow, and BPMN process '%s' \
        of workflow module '%s' is served by %s adapters (%s)! Such an adapter answers the BPMS \
        election optimistically, the election stops at the first adapter saying yes, and the \
        operations of every adapter behind it in the list end up in the wrong BPMS - a migration \
        which loses half of its workflows without saying so. To solve this either
        - give that BPMS what it needs to answer (Camunda 8: configure secondary storage / the \
        query API; the Process-Engine-API has no query API at all, so it cannot be part of a \
        migration setup), or
        - prioritize exactly one adapter for this workflow module, or
        - accept the routing by list order with '%s: ACCEPTED' (or globally, \
        'vanillabp.election.guessing-adapters: ACCEPTED') - the message stays as a WARN."""
        .formatted(
            guessing,
            bpmnProcessId,
            workflowModuleId,
            adapterProcessServices.size(),
            prioritizedAdapters,
            MigrationAdapterProperties.guessingAdaptersProperty(workflowModuleId));

    final var scope = "process '%s' of workflow module '%s'".formatted(bpmnProcessId, workflowModuleId);
    if (properties.acceptsGuessingAdapters(workflowModuleId)) {
      findings.warn(io.vanillabp.integration.spi.startup.StartupTopic.CONFIGURATION, scope, message);
      return;
    }
    findings.refuse(io.vanillabp.integration.spi.startup.StartupTopic.CONFIGURATION, scope, message);

  }

  /**
   * Says once, after the deployment, that {@link #startWorkflowByMessage} is not checked for
   * this process. That is so where the adapter which starts its workflows reported no
   * messages for it. Such an adapter either cannot read its model, or does not know about the
   * report yet. The calls go to the BPMS unchecked, as before.
   * <p>
   * This runs after the deployment, because the adapters report while they wire the
   * models.
   */
  public void sayWhereStartMessagesAreNotCheckedAfterDeployment() {

    if ((startMessages == null) || adapterProcessServices.isEmpty()) {
      return;
    }
    startMessages
        .sayWhereMessagesAreNotChecked(
            adapterProcessServices
                .getFirst()
                .getAdapterId(),
            workflowModuleId,
            bpmnProcessId);

  }

  /**
   * The transaction runner which serves the aggregate of this process service: the most
   * specific {@link io.vanillabp.integration.spi.TransactionRunnerAware} bean, a
   * {@link TransactionRunner} bean of the application, or the platform's own runner. It is
   * resolved once and cached. Resolving it per delivery would ask the bean container on every
   * task.
   *
   * @param fallback The runner which the caller would use. It is taken where no resolver was
   *          provided, or where the resolver knows nothing better (adapters and tests which
   *          hand in their runner directly)
   * @return The runner in which to run work on this aggregate
   */
  public TransactionRunner getTransactionRunner(
      final TransactionRunner fallback) {

    if (transactionRunnerResolver == null) {
      return fallback;
    }
    if (transactionRunner == null) {
      transactionRunner = transactionRunnerResolver.resolveFor(workflowAggregateClass);
    }
    return transactionRunner != null
        ? transactionRunner
        : fallback;

  }

  /**
   * Checks AT STARTUP that the work which VanillaBP does on this aggregate has a transaction
   * to run in, and reports what that transaction covers.
   * <p>
   * There are three outcomes. No runner at all ends the boot. Such an application cannot
   * start a single workflow, because the aggregate and the outbox entry have to be written in
   * one transaction. A green boot would only move the failure to the first workflow. A store
   * which the platform can tell is not covered gets a warning, which names what is given up.
   * A combination for which the platform can name a fix ends the boot as well. The exception
   * is an application which accepts unguarded writes
   * (<code>vanillabp.transactions.unguarded-aggregate-writes</code>). Then the message stays
   * a warning, because a decision like this has to stay visible.
   * <p>
   * What ends the boot is reported and not thrown. It is collected with the other reasons,
   * and thrown once at the end of the start. So an application with ten workflows learns
   * about all ten of them in one start.
   */
  public void validateTransactionRunnerAtStartup() {

    if (transactionRunnerResolver == null) {
      return;
    }
    final var runner = getTransactionRunner(null);
    if (runner == null) {
      findings
          .refuse(
              io.vanillabp.integration.spi.startup.StartupTopic.CODE,
              aggregateScope(),
              buildNoTransactionRunnerMessage());
      // nothing below can be answered without a runner. And the refusal ends this start at
      // its end anyway
      return;
    }
    log.debug(
        "Workflow aggregate '{}' (BPMN process '{}' of workflow module '{}') is processed in the "
            + "transaction of: {}",
        workflowAggregateClass.getName(),
        bpmnProcessId,
        workflowModuleId,
        transactionRunnerResolver.describeResolutionFor(workflowAggregateClass));

    final var coverage = transactionRunnerResolver.coverageOf(workflowAggregateClass);
    switch (coverage.verdict()) {
      case COVERED, UNKNOWN -> {
      }
      // where the aggregate's store is the trouble, the fix is a machine (a MongoDB which is
      // no replica set). Where the two stores cannot be held together, the fix is a bean of
      // the application
      case UNGUARDED -> findings
          .warn(
              io.vanillabp.integration.spi.startup.StartupTopic.INFRASTRUCTURE,
              aggregateScope(),
              coverage.message());
      case UNCOVERABLE -> {
        if (properties.acceptsUnguardedAggregateWrites(workflowModuleId)) {
          findings
              .warn(
                  io.vanillabp.integration.spi.startup.StartupTopic.CODE,
                  aggregateScope(),
                  """
                      %s This was accepted by setting '%s' - VanillaBP does not stop the \
                      application, and the guarantees named above are the ones you have."""
                      .formatted(
                          coverage.message(),
                          MigrationAdapterProperties
                              .unguardedAggregateWritesProperty(workflowModuleId)));
        } else {
          findings
              .refuse(
                  io.vanillabp.integration.spi.startup.StartupTopic.CODE,
                  aggregateScope(),
                  """
                      %s
                      If this is what you want, state it by setting '%s' to 'accepted' (or \
                      '%s.transactions.unguarded-aggregate-writes' for the whole application) - \
                      the message stays as a warning then."""
                      .formatted(
                          coverage.message(),
                          MigrationAdapterProperties
                              .unguardedAggregateWritesProperty(workflowModuleId),
                          MigrationAdapterProperties.PREFIX));
        }
      }
    }

  }

  /**
   * How a finding about the transaction of this workflow aggregate names its subject.
   *
   * @return The scope of such a finding
   */
  private String aggregateScope() {

    return "workflow aggregate '%s' of process '%s' of workflow module '%s'"
        .formatted(workflowAggregateClass.getName(), bpmnProcessId, workflowModuleId);

  }

  /**
   * The guiding message for a workflow aggregate for which nothing can open a
   * transaction.
   */
  private String buildNoTransactionRunnerMessage() {

    return """
        No transaction is available to process workflows of BPMN process '%s' (workflow module \
        '%s', workflow aggregate '%s')! VanillaBP loads the workflow aggregate, invokes the \
        @WorkflowTask method and saves the aggregate within ONE transaction, and nothing provides \
        one. To solve this either
        %s
        - define a bean implementing io.vanillabp.integration.spi.TransactionRunner, which serves \
        every workflow aggregate of this application, or
        - define a bean implementing io.vanillabp.integration.spi.TransactionRunnerAware to \
        provide a runner for this aggregate (or for an interface all your aggregates \
        implement)."""
        .formatted(
            bpmnProcessId,
            workflowModuleId,
            workflowAggregateClass.getName(),
            transactionRunnerResolver.remediesDescription());

  }

  /**
   * Converts the serialized (String) workflow-aggregate ID of an outbox entry back into the
   * aggregate's ID type. If the ID type cannot be found out (custom persistence), the String
   * is passed through unchanged. Then the custom persistence layer handles the serialized
   * form.
   *
   * @param serializedAggregateId The aggregate ID in serialized form
   * @return The aggregate ID in the aggregate's ID type
   */
  public Object convertAggregateId(
      final String serializedAggregateId) {

    return AggregateIdRoundTrip.convert(serializedAggregateId, aggregateIdType);

  }

  /**
   * The name of the aggregate's ID property (see
   * {@link AggregatePersistenceAware#getAggregateIdName()}). A remote BPMS stores the
   * aggregate's ID as a process variable of this name.
   *
   * @return The ID property's name
   */
  public String getAggregateIdName() {

    return aggregatePersistenceSupport.getAggregateIdName();

  }

  /**
   * Loads the workflow aggregate by its serialized ID, within the CALLER's transaction. It is
   * used to resolve aggregate attributes which BPMN expressions of an embedded BPMS refer to.
   * The expression is evaluated inside an engine transaction, and the aggregate has to join
   * it.
   *
   * @param serializedAggregateId The aggregate ID in serialized form
   * @return The aggregate or <code>null</code>
   */
  public A loadWorkflowAggregate(
      final String serializedAggregateId) {

    return aggregatePersistenceSupport.loadById(convertAggregateId(serializedAggregateId));

  }

  /**
   * The type of the workflow aggregate's ID attribute, or <code>null</code> if the
   * persistence layer does not report one. Then it owns the serialized form.
   *
   * @return The ID type or <code>null</code>
   */
  public Class<?> getAggregateIdType() {

    return aggregateIdType;

  }

  /**
   * Loads the workflow aggregate by its ID in the aggregate's own ID type. It is used where
   * the ID was not serialized in the first place (a workflow which the BPMS started on its
   * own).
   *
   * @param workflowAggregateId The ID in the aggregate's ID type
   * @return The aggregate or <code>null</code> if there is none
   */
  public A loadWorkflowAggregateById(
      final Object workflowAggregateId) {

    return aggregatePersistenceSupport.loadById(workflowAggregateId);

  }

  /**
   * Saves the workflow aggregate through the persistence of the application. An operation
   * which changes a workflow does this first, in the caller's transaction. So an operation
   * which the application rolls back leaves neither a changed aggregate nor an outbox
   * entry.
   *
   * @param workflowAggregate The aggregate to persist
   * @return The persisted aggregate (attached, in case of an ORM)
   */
  public A saveWorkflowAggregate(
      final A workflowAggregate) {

    return aggregatePersistenceSupport.save(workflowAggregate);

  }

  /**
   * Reads the id of a workflow aggregate. It asks the persistence and not the class, because
   * the id may sit in a field which the core knows nothing about. Every operation is keyed by
   * this value, the election and the outbox entry included.
   *
   * @param workflowAggregate The aggregate to investigate
   * @return Its ID
   */
  public Object getWorkflowAggregateId(
      final A workflowAggregate) {

    return aggregatePersistenceSupport.getAggregateId(workflowAggregate);

  }

  /**
   * Whether the persistence of this workflow aggregate notices a second writer instead of
   * writing over it. The checks which warn about an aggregate that nothing can protect ask
   * this while the application starts. They ask the persistence and not an annotation,
   * because a store may notice a second writer in a way of its own.
   *
   * @return What the aggregate's persistence answers
   */
  public boolean detectsConcurrentModification() {

    return aggregatePersistenceSupport.detectsConcurrentModification();

  }

  /**
   * Processes a BPMN task. It loads the workflow aggregate by the serialized ID of the
   * context, calls the given <code>&#64;WorkflowTask</code> handler, and saves the aggregate.
   * All of that happens in one transaction which the given {@link TransactionRunner} runs: a
   * new transaction, or the caller's if {@link TaskInvocationContext#runInCurrentTransaction()}.
   * <p>
   * The three outcomes of the restored V1 contract:
   * <ul>
   * <li>normal return: the aggregate is saved, and the transaction commits. The outcome is
   * {@link WorkflowTaskOutcome.Kind#COMPLETED} (or
   * {@link WorkflowTaskOutcome.Kind#COMPLETION_PENDING} for methods which declare a
   * <code>&#64;TaskId</code> parameter).</li>
   * <li>{@link TaskException}: the aggregate is saved anyway, and the transaction COMMITS.
   * {@link WorkflowTaskOutcome.Kind#BPMN_ERROR} carries the error code, so that an error
   * boundary event can catch it.</li>
   * <li>any other exception: it leaves the transactional work, the transaction rolls back,
   * and the exception reaches the adapter. The task is not completed, and the BPMS retries
   * the way it always does.</li>
   * </ul>
   *
   * @param handler The handler resolved by the
   *          {@link io.vanillabp.integration.adapter.migration.workflowtask.WorkflowTaskRegistry}
   * @param context The invocation context supplied by the adapter
   * @param platformTransactionRunner The platform's transaction runner. It is used unless the
   *          application contributed one for this aggregate
   * @param rollbackRuleRemedies How a rollback rule which excludes a {@link TaskException} is
   *          written on this platform. The failure of the rollback-only check names them
   * @return The outcome which the adapter maps to the BPMS
   */
  public WorkflowTaskOutcome executeWorkflowTask(
      final WorkflowTaskHandler handler,
      final TaskInvocationContext context,
      final TransactionRunner platformTransactionRunner,
      final List<String> rollbackRuleRemedies) {

    // here, because this is the one place which every BPMS passes through: the delivery is
    // counted and measured, and the running activation can be read
    final var startedAt = System.nanoTime();
    WorkflowTaskOutcome outcome = null;
    // what the application plans from inside this handler is planned by THIS activation. That
    // tells multi-instance siblings apart
    try (var activation = RunningActivation
        .of(context.getActivationId())) {
      outcome = deliverWorkflowTask(handler, context, platformTransactionRunner, rollbackRuleRemedies);
      DebugTrail
          .step(
              CoreStep.ADAPTER_ANSWERED,
              "{}{}{}",
              outcome.kind(),
              outcome.kind() == WorkflowTaskOutcome.Kind.BPMN_ERROR
                  ? " with the error code '%s'".formatted(outcome.errorCode())
                  : "",
              context.runInCurrentTransaction()
                  ? ", and the transaction of the BPMS is still open"
                  : ", and the transaction of the delivery is over");
      return outcome;
    } finally {
      metrics
          .taskDelivered(
              context.getAdapterId(),
              workflowModuleId,
              bpmnProcessId,
              context.getTaskDefinition(),
              deliveryOutcomeOf(outcome),
              System.nanoTime() - startedAt);
    }

  }

  /**
   * How a delivery ended, as the metrics see it. A delivery which produced no outcome threw.
   * That means the transaction was rolled back, and the BPMS gets the work back.
   *
   * @param outcome The outcome or <code>null</code> if the delivery threw
   * @return The outcome to count
   */
  private static VanillaBpMetrics.DeliveryOutcome deliveryOutcomeOf(
      final WorkflowTaskOutcome outcome) {

    if (outcome == null) {
      return VanillaBpMetrics.DeliveryOutcome.FAILED;
    }
    return switch (outcome.kind()) {
      case COMPLETED ->
        VanillaBpMetrics.DeliveryOutcome.COMPLETED;
      case COMPLETION_PENDING ->
        VanillaBpMetrics.DeliveryOutcome.PENDING;
      case BPMN_ERROR ->
        VanillaBpMetrics.DeliveryOutcome.BPMN_ERROR;
    };

  }

  /**
   * What a delivery is answered with where the handler did not raise a BPMN error. The task
   * stays open where the method promised to complete it later. Otherwise it is over.
   * <p>
   * A delivery which reports that the BPMS took the task away is over, whatever the method
   * promised. {@code isAsynchronousTask} is true for every method with a
   * <code>&#64;TaskId</code> parameter, a user-task method included. So answering by the
   * method alone wrote a second OPEN record for a task which nobody can complete any more.
   * And the election then read the younger of the two.
   *
   * @param handler The method serving the delivery
   * @param context The invocation context of the delivery
   * @return The outcome reported to the adapter
   */
  private static WorkflowTaskOutcome outcomeOf(
      final WorkflowTaskHandler handler,
      final TaskInvocationContext context) {

    if (theBpmsEndedTheTask(context)) {
      return WorkflowTaskOutcome.completed();
    }
    return handler.isAsynchronousTask()
        ? WorkflowTaskOutcome.completionPending()
        : WorkflowTaskOutcome.completed();

  }

  /**
   * Whether this delivery says that the BPMS ended the task by itself. That is what a
   * cancellation is: a boundary event fired, the scope around the task was left, or the
   * workflow was canceled.
   *
   * @param context The invocation context of the delivery
   * @return Whether the task is over because the BPMS took it away
   */
  private static boolean theBpmsEndedTheTask(
      final TaskInvocationContext context) {

    return context.getTaskEvent() == io.vanillabp.spi.service.TaskEvent.Event.CANCELED;

  }

  /**
   * Remembers this delivery. Where it reported a cancellation, it also closes the record
   * which the task had left open. Both writes belong to the transaction of the delivery, so a
   * rollback takes them together.
   * <p>
   * The mark runs on the DELIVERY path, and not where the application asks for something,
   * because nobody in the application asked for this one. It is safe here, for the same
   * reason it is not safe when a caller merely asks. A task which the BPMS cancelled is never
   * handed out again. So no redelivery is left which would need the record to renew its
   * lock.
   *
   * @param deliveryLog The store to write to, <code>null</code> where there is none
   * @param deliveryKey The identity of the delivery
   * @param context The invocation context of the delivery
   * @param outcome What the handler produced
   */
  private void recordTheDelivery(
      final TaskDeliveryLog deliveryLog,
      final String deliveryKey,
      final TaskInvocationContext context,
      final WorkflowTaskOutcome outcome) {

    deliveryRecords.record(deliveryLog, deliveryKey, context, outcome);
    if (theBpmsEndedTheTask(context)) {
      deliveryRecords.writeDownThatTheBpmsEndedTheTask(deliveryLog, context);
    }

  }

  private WorkflowTaskOutcome deliverWorkflowTask(
      final WorkflowTaskHandler handler,
      final TaskInvocationContext context,
      final TransactionRunner platformTransactionRunner,
      final List<String> rollbackRuleRemedies) {

    // the runner of the application where it contributed one for this aggregate, the
    // platform's otherwise. The process service resolves it once and caches it
    final var runner = getTransactionRunner(platformTransactionRunner);

    // a delivery proves which BPMS holds this workflow. It is recorded before anything else,
    // so it also holds for a delivery to which the handler does not subscribe
    rememberWorkflowAdapter(
        context.getWorkflowAggregateId(), context.getAdapterId(), context.getWorkflowId());

    // filter by lifecycle event. A delivery of an event to which the method does not
    // subscribe (for example CANCELED to a method without a @TaskEvent parameter) is skipped
    // entirely: no transaction, no access to the aggregate, no side effects
    if (!handler.acceptsEvent(context.getTaskEvent())) {
      DebugTrail
          .step(
              CoreStep.DELIVERY_SKIPPED,
              "the method '{}' does not subscribe to the task event '{}'",
              handler.describe(),
              context.getTaskEvent());
      return outcomeOf(handler, context);
    }

    // a BPMS which repeats a delivery whose result it never learned must not run the
    // business code twice. What was processed is remembered, and a redelivery is answered
    // with the recorded outcome. Leaving the task open instead would keep it open forever.
    // A delivery whose adapter reports no identity is remembered as well, and it simply
    // answers no repetition. The row still says which BPMS holds the task, and which kind of
    // id its id is
    final var identity = deliveryRecords.identityOf(context);
    final var deliveryKey = identity == null
        ? null
        : identity.key();
    final var deliveryLog = identity == null
        ? null
        : deliveryRecords.resolveLog();
    if ((identity != null) && identity.deduplicates() && (deliveryLog == null)) {
      deliveryRecords.reportMissingLog(context.getAdapterId());
    }

    final Supplier<WorkflowTaskOutcome> transactionalWork = () -> {
      if ((deliveryLog != null) && identity.deduplicates()) {
        final var recorded = deliveryRecords.answerToARepeatedDelivery(deliveryLog, deliveryKey, context);
        if (recorded.isPresent()) {
          return recorded.get();
        }
      }
      final var aggregateId = convertAggregateId(context.getWorkflowAggregateId());
      final var workflowAggregate = aggregatePersistenceSupport.loadById(aggregateId);
      if (workflowAggregate == null) {
        // the hint written when this delivery arrived is taken back. It says which adapter
        // holds an aggregate id which this application never had. The next caller who asks
        // for that id would wait for a BPMS because of it
        forgetWorkflowAdapter(context.getWorkflowAggregateId());
        // the delivery is refused, and no record of it is written. The record would sit in
        // the application which wrongly received the task. But whoever investigates reads the
        // records of the application which owns the workflow. The row written at the start
        // is read instead, because it says which of the two situations this is
        final var startRecord = deliveryRecords
            .startRecordOfAnUnknownWorkflow(context.getWorkflowAggregateId(), context.getWorkflowId());
        metrics
            .taskDeliveredForAnUnknownWorkflow(
                context.getAdapterId(),
                workflowModuleId,
                bpmnProcessId,
                context.getTaskDefinition());
        throw new DeliveryOfAnUnknownWorkflowException(
            context.getAdapterId(), workflowModuleId, bpmnProcessId, context.getTaskDefinition(), workflowAggregateClass
                .getName(), context.getWorkflowAggregateId(), context.getWorkflowId(), startRecord);
      }
      DebugTrail.step(CoreStep.AGGREGATE_LOADED, "'{}'", workflowAggregateClass.getName());
      try {
        handler.invoke(workflowAggregate, context);
        aggregatePersistenceSupport.save(workflowAggregate);
        DebugTrail.step(CoreStep.AGGREGATE_SAVED, "'{}'", workflowAggregateClass.getName());
        final var outcome = outcomeOf(handler, context);
        recordTheDelivery(deliveryLog, deliveryKey, context, outcome);
        failIfRollbackOnly(handler, context, runner, rollbackRuleRemedies);
        return outcome;
      } catch (final TaskException taskException) {
        // the restored V1 contract: a TaskException is a BPMN error, not a failure. The
        // changes of the aggregate are persisted, and the transaction commits. V1
        // applications used @Transactional(noRollbackFor = TaskException.class) for exactly
        // this
        aggregatePersistenceSupport.save(workflowAggregate);
        DebugTrail.step(CoreStep.AGGREGATE_SAVED, "'{}'", workflowAggregateClass.getName());
        final var outcome = WorkflowTaskOutcome
            .bpmnError(taskException.getErrorCode(), taskException.getErrorName());
        recordTheDelivery(deliveryLog, deliveryKey, context, outcome);
        failIfRollbackOnly(handler, context, runner, rollbackRuleRemedies);
        return outcome;
      }
    };

    return AggregateWrite
        .inTransaction(
            runner,
            TransactionForm.askedForBy(context.runInCurrentTransaction()),
            workflowModuleId,
            bpmnProcessId,
            context.getWorkflowAggregateId(),
            "processing task '%s'".formatted(context.getTaskDefinition()),
            transactionalWork);

  }

  /**
   * The store with the delivery records of this workflow aggregate, resolved once and kept.
   * The derivation of a cancellation reads and claims in it.
   *
   * @return The store or <code>null</code> where the application has none
   */
  public TaskDeliveryLog resolveTaskDeliveryLog() {

    return deliveryRecords.resolveLog();

  }

  /**
   * Whether an ended workflow of this BPMN process releases the records of its processed
   * task deliveries (<code>vanillabp.delivery.release-on-workflow-end</code>, which can be
   * set per workflow module). The end-of-workflow path asks this, and so do the adapters
   * through
   * {@link io.vanillabp.integration.adapter.spi.workflowend.WorkflowEndedInvoker#workflowEndedHandlerExists}.
   * Where it is on, the end has to be reported even without a handler of the application.
   *
   * @return Whether the records are released when a workflow ends
   */
  public boolean releasesDeliveryRecordsOnWorkflowEnd() {

    return deliveryRecords.releasesOnWorkflowEnd();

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
  public int releaseDeliveryRecords(
      final String workflowAggregateId,
      final Instant recordedBefore) {

    return deliveryRecords.release(workflowAggregateId, recordedBefore);

  }

  /**
   * Reports AT STARTUP an adapter id which the persisted state still names, although the
   * application does not configure it any more.
   * <p>
   * VanillaBP persists the adapter id in two places. An outbox entry of a START operation
   * names the adapter elected in phase one. And the key of every delivery record is built
   * from the delivering adapter. So an id which is gone from the configuration can mean two
   * things, and both cost the application something:
   * <ul>
   * <li>the id was RENAMED. Nothing serves the old name any more. So an outbox entry fails,
   * is repeated and is finally blocked. The aggregate was persisted, but its workflow never
   * started. And a redelivery finds no record, so the <code>&#64;WorkflowTask</code> method
   * runs a second time;</li>
   * <li>the id was removed while entries or open tasks were still left. That is the last
   * step of a migration done one step too early.</li>
   * </ul>
   * Nothing else reports either case until the entry is dispatched, or the task is delivered
   * again. That is why this asks the stores instead of waiting. It WARNS and does not fail the
   * boot. The entries are not lost, they wait. And a boot failure would stop the very
   * application which is about to repair its configuration.
   * <code>vanillabp.retired-adapters</code> states that the leftovers are known, and turns
   * the message into a DEBUG line.
   * <p>
   * Only stores which are already resolved are asked. This runs after the checks of the
   * outbox and of the delivery log. So an application which needs neither is not made to
   * create one for a question about it. A store which cannot answer (the SPI default, an
   * empty set) is not asked twice, and nothing is invented. What it would have said is said
   * when one of its entries is read for its dispatch, see
   * {@link #reportUnconfiguredAdapterIdOfADispatch(String)}.
   * <p>
   * There are three questions per BPMN process, whatever the stores hold. Each of them is a
   * number, or a set of adapter ids which the database reduced. It is never the entries
   * themselves. Decision 19 in the repository's DECISIONS.md says why a start must not grow
   * with what an application has been through.
   * <p>
   * One more question compares the identity of each BPMS with the one written down at an
   * earlier start. Unlike the others it ends the start, see
   * {@link DeliveryRecords#compareTheIdentityOfEachBpms(List, TransactionRunner)}.
   */
  public void validatePersistedAdapterIdsAtStartup() {

    deliveryRecords.reportOpenTasksNobodyRemembers(adapterProcessServices);
    deliveryRecords.compareTheIdentityOfEachBpms(adapterProcessServices, getTransactionRunner(null));
    reportUnconfiguredAdapterIds(
        phaseTwoOutbox == null
            ? Set.<String>of()
            : phaseTwoOutbox.adapterIdsOfPendingCalls(workflowModuleId, bpmnProcessId),
        "waiting phase-two outbox entries",
        "the workflow was persisted and never started");
    reportUnconfiguredAdapterIds(
        deliveryRecords.adapterIdsOfOpenTasks(),
        "records of tasks which are still open",
        "a redelivery runs the @WorkflowTask method a second time");

  }


  /**
   * Reports an adapter id which an outbox entry named although the configuration does not. It
   * was found at the moment that entry was read for its dispatch.
   * <p>
   * It is the same finding as in {@link #validatePersistedAdapterIdsAtStartup()}, said in the
   * same words. Some stores cannot name the adapter ids of their waiting entries at a start.
   * Gruelbox keeps a call as a serialized invocation, so naming them would mean reading the
   * table which the start must not read (decision 47 in the repository's DECISIONS.md). Such
   * a store answers the question here instead, where the entry is read anyway and the id is
   * at hand. The answer then arrives one dispatch later, and not never. And it costs nothing,
   * because what is read was going to be read.
   * <p>
   * It is said once per adapter id, however many entries name it. That keeps a backlog of a
   * thousand stale entries from writing a thousand messages. The box folds the repetitions
   * of the start. A dispatch after the box was written writes its line where it stands,
   * because there is no box left to fold it into.
   */
  private void reportUnconfiguredAdapterIdOfADispatch(
      final String adapterId) {

    reportUnconfiguredAdapterIds(
        adapterId == null
            ? Set.<String>of()
            : Set.of(adapterId),
        "waiting phase-two outbox entries",
        "the workflow was persisted and never started");

  }

  /**
   * Says once per adapter id and store what the persisted state names and the configuration
   * does not.
   *
   * @param persistedAdapterIds What the store answered
   * @param whatIsLeftOver How the leftovers are named in the message
   * @param whatItCosts What happens if nothing is done about it
   */
  private void reportUnconfiguredAdapterIds(
      final Set<String> persistedAdapterIds,
      final String whatIsLeftOver,
      final String whatItCosts) {

    if ((persistedAdapterIds == null) || persistedAdapterIds.isEmpty()) {
      return;
    }
    final var configuredAdapterIds = properties.adapterTypes().keySet();
    persistedAdapterIds
        .stream()
        .filter(Objects::nonNull)
        .filter(adapterId -> !configuredAdapterIds.contains(adapterId))
        // the add answers whether nobody has named this leftover yet. That turns a backlog of
        // entries which name one adapter id into a single message
        .filter(adapterId -> leftoversAlreadyNamed.add(whatIsLeftOver
            + " of "
            + adapterId))
        .sorted()
        .forEach(adapterId -> {
          if (properties.getRetiredAdapters().contains(adapterId)) {
            log
                .debug(
                    "The adapter id '{}' is not configured any more and has {} of BPMN process '{}' "
                        + "(workflow module '{}'). Retired deliberately ('{}.retired-adapters').",
                    adapterId,
                    whatIsLeftOver,
                    bpmnProcessId,
                    workflowModuleId,
                    MigrationAdapterProperties.PREFIX);
            return;
          }
          findings
              .warn(
                  io.vanillabp.integration.spi.startup.StartupTopic.STORED_STATE,
                  "adapter id '%s', process '%s' of workflow module '%s'"
                      .formatted(adapterId, bpmnProcessId, workflowModuleId),
                  """
                      The adapter id '%s' is NOT configured any more, but it still has %s. \
                      VanillaBP persists the adapter id to know what belongs to which BPMS, so \
                      there are two readings and both cost you something: the id was RENAMED - \
                      then %s - or it was removed while its BPMS still had work left. To solve \
                      this either
                        - configure '%s.adapters.%s.*' again (a rename: put the old name back; a \
                      migration: keep the old BPMS until nothing of it is left), or
                        - state that you know about the leftovers: %s.retired-adapters: [%s]
                      An adapter id is a name to choose once: see the wiki, 'BPMS migration' - \
                      'Naming adapter ids, and never renaming them'."""
                      .formatted(
                          adapterId,
                          whatIsLeftOver,
                          whatItCosts,
                          MigrationAdapterProperties.PREFIX,
                          adapterId,
                          MigrationAdapterProperties.PREFIX,
                          adapterId));
        });

  }

  /**
   * Checks AT STARTUP that a delivery log is available, if any prioritized adapter may
   * repeat a delivery ({@link MigratableProcessService#deliversTasksAtLeastOnce()}) and
   * deduplication is switched on. Unlike the outbox, this does NOT fail the boot. Without a
   * log VanillaBP behaves exactly as before the feature existed: at-least-once, and the rule
   * to base business decisions on the aggregate's state covers the case. So a guiding
   * warning which names both remedies is the honest answer. It goes into the block of the
   * start, instead of showing up per delivery.
   * <p>
   * Nothing is resolved where no adapter can repeat a delivery. An application which only
   * uses an embedded BPMS must not be pushed towards a store which it does not need.
   */
  public void validateTaskDeliveryLogAtStartup() {

    deliveryRecords.validateAtStartup(adapterProcessServices);

  }

  /**
   * Records which adapter holds the workflow of the given aggregate. That happens at the
   * moments when VanillaBP knows it without asking anybody: when a start is scheduled (the
   * elected adapter is decided then), in phase two of that start, and at every inbound
   * delivery (a task, a user task, a start which the BPMS performed). The end of a workflow
   * is the exception and goes to {@link #rememberWorkflowEnded(Object, String)}.
   * <p>
   * Recording when the start is SCHEDULED is what makes an operation right after the start
   * work at all. On a remote BPMS the instance is created after the commit. So an operation
   * in the next transaction would otherwise find no hint, and fail instead of waiting. The
   * entry is a hint like every other one. A start which is rolled back leaves one behind. The
   * price is one waited-out window the next time somebody asks for that aggregate ID.
   * <p>
   * The next operation on that workflow probes the recorded adapter first. An adapter whose
   * BPMS is eventually consistent gets a second look there, instead of an immediate failure.
   * Nothing is recorded where the caller knows no adapter id (an adapter written before the
   * inbound contexts carried it).
   *
   * @param workflowAggregateId The ID of the workflow aggregate
   * @param adapterId The ID of the adapter holding the workflow or <code>null</code>
   */
  public void rememberWorkflowAdapter(
      final Object workflowAggregateId,
      final String adapterId) {

    workflowLocator.remember(workflowAggregateId, adapterId);

  }

  /**
   * The same, with the BPMS' own id of the workflow where the moment knew one. A delivery
   * carries it. That is why the hint of a workflow which VanillaBP ever heard from names
   * both.
   *
   * @param workflowAggregateId The ID of the workflow aggregate
   * @param adapterId The ID of the adapter holding the workflow or <code>null</code>
   * @param workflowId The BPMS' own id of the workflow or <code>null</code>
   */
  public void rememberWorkflowAdapter(
      final Object workflowAggregateId,
      final String adapterId,
      final String workflowId) {

    workflowLocator.remember(workflowAggregateId, adapterId, workflowId);

  }

  /**
   * Writes down to which workflow of the BPMS the given aggregate belongs. It is called where
   * a workflow was started and both values are known in one transaction.
   * <p>
   * The application's own start does it after phase two reported the id. A workflow which the
   * BPMS started on its own does it in the transaction which persists the aggregate. There
   * the notification already carries the id of the instance. Nothing is written where no
   * store serves this aggregate, or where the adapter names no workflow.
   *
   * @param adapterId The ID of the adapter which started the workflow
   * @param workflowAggregateId The workflow aggregate of the started workflow
   * @param workflowId The BPMS' own id of the started workflow or <code>null</code>
   * @param processVersion The version of the process definition on which the workflow was
   *          started, or <code>null</code> where the adapter does not say
   */
  public void recordWorkflowStart(
      final String adapterId,
      final Object workflowAggregateId,
      final String workflowId,
      final String processVersion) {

    deliveryRecords.recordWorkflowStart(adapterId, workflowAggregateId, workflowId, processVersion);

  }

  /**
   * Takes back the hint of a delivery which turned out to be about a workflow of another
   * application. The hint is written before the aggregate is read, because it has to hold
   * for a delivery to which the handler does not subscribe as well. Only the read tells
   * whether this application owns the workflow at all.
   *
   * @param workflowAggregateId The ID of the workflow aggregate the delivery named
   */
  public void forgetWorkflowAdapter(
      final Object workflowAggregateId) {

    workflowLocator.forget(workflowAggregateId);

  }

  /**
   * Records that the workflow of the given aggregate ENDED in the given adapter. The
   * notification which the BPMS sends at that moment calls it. The hint stays readable,
   * because an operation which crossed the end still has to become the warned no-op it was
   * before. But it is not refreshed. The end was the one inbound delivery which extended the
   * life of a hint at the very moment it became useless.
   * <p>
   * The cache decides how long a marked hint lives. The in-memory default keeps it for
   * <code>vanillabp.workflow-adapter-cache.ended-time-to-live</code>. An application's own
   * cache keeps it as long as it says by implementing
   * {@link io.vanillabp.integration.spi.WorkflowAdapterCache#putEnded}.
   *
   * @param workflowAggregateId The ID of the workflow aggregate
   * @param adapterId The ID of the adapter which held the ended workflow or
   *        <code>null</code>
   */
  public void rememberWorkflowEnded(
      final Object workflowAggregateId,
      final String adapterId) {

    workflowLocator.rememberWorkflowEnded(workflowAggregateId, adapterId);

  }

  /**
   * The startup check cannot see a transactional proxy three calls down the handler's call
   * chain, but the state of the transaction can. It is asked on both paths, the normal one
   * included. A handler which swallows an exception thrown by a nested transactional bean
   * returns normally. It would otherwise report the task as completed while nothing was
   * persisted.
   * <p>
   * Throwing costs nothing which is not lost already, because the transaction cannot commit
   * either way. What it buys is that the failure which the BPMS reports names the cause. It
   * does not leave the developer with the wording of Arjuna or Spring, one layer away from
   * it.
   */
  private void failIfRollbackOnly(
      final WorkflowTaskHandler handler,
      final TaskInvocationContext context,
      final TransactionRunner transactionRunner,
      final List<String> rollbackRuleRemedies) {

    if (!transactionRunner.isRollbackOnly()) {
      return;
    }
    throw new IllegalStateException(
        """
            The transaction of workflow task '%s' (BPMN process '%s' of workflow module '%s') was \
            marked rollback-only while the @WorkflowTask method '%s' was running, so neither the \
            changes to the workflow aggregate nor the state of the BPMS can be committed! A \
            transaction annotation of the application, on the method or on any bean it called, saw \
            an exception and requested the rollback; VanillaBP's TaskException is the usual \
            candidate, since it is a business outcome for VanillaBP but an ordinary \
            RuntimeException for the transaction interceptor. To solve this either remove that \
            annotation from the call path of the workflow task or exclude \
            io.vanillabp.spi.service.TaskException from its rollback rules%s"""
            .formatted(
                context.getTaskDefinition(),
                bpmnProcessId,
                workflowModuleId,
                handler.describe(),
                describeRollbackRuleRemedies(rollbackRuleRemedies)));

  }

  /**
   * How the rollback rules are written on THIS platform, supplied by the platform
   * integration. An annotation which Quarkus does not honor is none of the developer's
   * options there. The core does not know the names of the annotations' attributes. And the
   * annotation which marked the transaction cannot be identified at all, because it sits on
   * some bean of the call chain, not on the handler.
   */
  private static String describeRollbackRuleRemedies(
      final List<String> rollbackRuleRemedies) {

    if ((rollbackRuleRemedies == null) || rollbackRuleRemedies.isEmpty()) {
      return ".";
    }
    return ": "
        + String.join(" or ", rollbackRuleRemedies)
        + ".";

  }

  private PhaseTwoOutbox resolvePhaseTwoOutbox() {

    if ((phaseTwoOutbox == null) && (phaseTwoOutboxResolver != null)) {
      phaseTwoOutbox = phaseTwoOutboxResolver.resolveFor(workflowAggregateClass);
    }
    return phaseTwoOutbox;

  }

  /**
   * The adapter id an operation is about: the elected one, or the one the hint names where
   * nothing reported the workflow yet.
   */
  private String adapterIdOf(
      final WorkflowLocator.Location<A> location) {

    return location.adapter() != null
        ? location.adapter().getAdapterId()
        : location.hintedAdapterId();

  }

  /**
   * Says that an operation is planned although no BPMS reports the workflow yet.
   * <p>
   * This is the ordinary case on an eventually consistent BPMS. VanillaBP started the
   * workflow seconds ago (or got a delivery for it), so it exists. But the read model which
   * the probe searches is a moment behind. Phase one refuses to wait for that inside the
   * caller's transaction. So the operation is planned, and the dispatch asks again. The
   * dispatch may take the time (decision 5 in the repository's DECISIONS.md).
   *
   * @param hintedAdapterId The adapter which should hold the workflow
   * @param subject The workflow the operation is about
   * @param operationDescription What is being planned
   */
  private void reportNotVisibleYet(
      final String hintedAdapterId,
      final String subject,
      final String operationDescription) {

    log.debug(
        "Adapter '{}' should hold the {} but does not report it yet - {} is planned and dispatched "
            + "once its BPMS caught up",
        hintedAdapterId,
        subject,
        operationDescription);

  }

  /**
   * What phase two throws while the workflow still cannot be found. The entry is worth
   * repeating, because the hint says the workflow exists. Nobody waits for it here. The lane
   * which dispatches it serves the other entries it got. One workflow whose BPMS lags behind
   * must not hold up operations of workflows which can be found perfectly well. So the entry
   * goes back with the window of the adapter which should hold it. That is the time which
   * that adapter itself says its read model may need.
   * <p>
   * For a workflow which never becomes visible, TIME ends this, not the number of
   * repetitions. A store counts no attempt for this answer. It blocks the entry once
   * <code>vanillabp.outbox.wait-for-visibility-at-most</code> has passed since the entry was
   * written. That is where an exporter which nobody noticed becomes visible. The due time only
   * decides how often the question is asked in between. Counting the repetitions blocked an
   * entry after fifty windows, which were eight minutes of a stopped Camunda 8 exporter.
   * <p>
   * The window is asked for THIS workflow. An adapter which knows the workflow by its own id
   * may name a shorter window than a newly started workflow needs. Then the entry comes back
   * sooner.
   *
   * @param hintedAdapterId The adapter which should hold the workflow
   * @param subject The workflow the operation is about
   * @param operationDescription What could not be dispatched
   * @param workflowId The BPMS' own id of the workflow, or <code>null</code> where
   *          VanillaBP holds none
   * @return The failure to throw
   */
  private RuntimeException stillNotVisible(
      final String hintedAdapterId,
      final String subject,
      final String operationDescription,
      final String workflowId) {

    final var message = """
        Phase two of %s cannot run yet: adapter '%s' should hold the %s - VanillaBP started it \
        there or was handed a delivery for it - but its BPMS still does not report the \
        workflow. The entry is repeated. A workflow which really is gone ends up as a blocked \
        entry; a read model which stopped catching up (a Camunda 8 exporter, for instance) is \
        what to look at first."""
        .formatted(operationDescription, hintedAdapterId, subject);

    final var window = visibilityWindowOf(hintedAdapterId, workflowId);
    return window == null
        ? new IllegalStateException(message)
        : new PhaseTwoRetryLater(message, window);

  }

  /**
   * How long the given adapter says its BPMS may need until a workflow which it holds can be
   * searched for. It is <code>null</code> where the BPMS needs no time at all (an embedded
   * BPMS), or where the adapter is not configured any more. Both leave the store with its
   * own backoff. That is the right answer for a failure for which nothing knows a better
   * moment.
   *
   * @param adapterId The adapter to ask
   * @param workflowId The BPMS' own id of the workflow, or <code>null</code> where
   *          VanillaBP holds none
   * @return The visibility window or <code>null</code>
   */
  private Duration visibilityWindowOf(
      final String adapterId,
      final String workflowId) {

    return adapterProcessServices
        .stream()
        .filter(adapter -> adapter.getAdapterId().equals(adapterId))
        .map(adapter -> adapter.workflowVisibilityDelay(workflowId))
        .filter(delay -> (delay != null) && delay.isWaiting())
        .map(WorkflowVisibilityDelay::window)
        .findFirst()
        .orElse(null);

  }

  private String buildNoOutboxMessage(
      final String adapterId) {

    return """
        Everything BPMN process '%s' of workflow module '%s' sends to its BPMS is dispatched \
        through a PhaseTwoOutbox after the caller's transaction committed, but none is available \
        for aggregate '%s' (adapter '%s')! To solve this either
        %s
        - define your own bean implementing io.vanillabp.integration.spi.PhaseTwoOutbox \
        (assign it to specific aggregates via a io.vanillabp.integration.spi.PhaseTwoOutboxAware bean)."""
        .formatted(
            bpmnProcessId,
            workflowModuleId,
            workflowAggregateClass.getName(),
            adapterId,
            phaseTwoOutboxResolver == null
                ? "- provide a PhaseTwoOutboxResolver (platform integration), or"
                : phaseTwoOutboxResolver.remediesDescription());

  }

  /**
   * Executes an operation on the workflow of the given aggregate. The aggregate is saved, the
   * BPMS which serves the operation is elected, the operation's phase one runs inside the
   * caller's transaction, and its phase two is planned in the outbox.
   * <p>
   * Every outbound call of an application ends up in this one method. What differs per
   * operation is the operation itself: which BPMS serves it ({@link Election}), what its
   * handler asks and does, and how its idempotency key is built. So an operation added later
   * is a constant in {@link PhaseOperation} plus a handler per adapter, and nothing here.
   *
   * @param operation The operation to execute
   * @param workflowAggregate The workflow aggregate, <code>null</code> for an operation
   *          which is not about one workflow (a broadcast signal)
   * @param args The operation's arguments, see {@link PhaseTwoCall#args()}
   * @return The attached workflow aggregate, <code>null</code> where none was given
   */
  public A execute(
      final PhaseOperation operation,
      final A workflowAggregate,
      final Map<String, String> args) {

    final var calledFrom = whereTheApplicationCallsFrom();
    try (var ignored = logContextOf(operation, idOfTheAggregateIfItHasOne(workflowAggregate))
        .with(LogContext.TASK_ID, args.get(PhaseTwoCall.ARG_TASK_ID))) {
      DebugTrail.step(CoreStep.CALLED_BY_APPLICATION, "{}{}", operation.describe(args), calledFrom);
      // a catch of the outer try would run after the context is closed, and its line would name
      // no workflow
      try {
        return switch (operation.election()) {
          case STARTS_THE_WORKFLOW -> startWorkflow(operation, workflowAggregate, args);
          case HOLDS_THE_TASK, HOLDS_THE_USER_TASK, HOLDS_THE_WORKFLOW -> addressWorkflow(
              operation, workflowAggregate, args);
          case EVERY_DEPLOYED_BPMS -> broadcast(operation, args);
          case OWN_DISPATCH -> throw notAProcessServiceOperation(operation);
        };
      } catch (final RuntimeException e) {
        DebugTrail.step(CoreStep.CALL_FAILED, "{}", e.getClass().getName());
        throw e;
      }
    }

  }

  /**
   * Opens the logging context of a call. A call made inside a task of the same workflow keeps
   * what is known about that task. A start does not. It creates another workflow, and the BPMS's
   * id of the running one would be wrong for it.
   */
  private LogContext logContextOf(
      final PhaseOperation operation,
      final String workflowAggregateId) {

    return operation.election() == Election.STARTS_THE_WORKFLOW
        ? LogContext.open(operation.name(), workflowModuleId, bpmnProcessId, workflowAggregateId)
        : LogContext.openInside(operation.name(), workflowModuleId, bpmnProcessId, workflowAggregateId);

  }

  /**
   * Names the delivery inside which the application calls the <code>ProcessService</code>. It is
   * for the first line of the call. The lines after it name the workflow the call is about, and
   * that may be another one than the workflow whose task is running.
   *
   * @return The phrase to add, empty where no delivery is running
   */
  private static String whereTheApplicationCallsFrom() {

    final var action = MDC.get(LogContext.ACTION);
    if (action == null) {
      return "";
    }
    final var iteration = MDC.get(LogContext.MULTI_INSTANCE);
    return ", called inside %s of the workflow aggregate '%s'%s%s"
        .formatted(
            action,
            MDC.get(LogContext.WORKFLOW_AGGREGATE_ID),
            MDC.get(LogContext.TASK_DEFINITION) == null
                ? ""
                : ", task '%s'".formatted(MDC.get(LogContext.TASK_DEFINITION)),
            iteration == null
                ? ""
                : ", iteration %s".formatted(iteration));

  }

  /**
   * The id of a workflow aggregate for the logging context, before the aggregate is saved. An
   * aggregate whose id is given by its persistence has none yet. A persistence which cannot read
   * the id of an unsaved aggregate must not end the call for the sake of a log line. The save
   * which follows says what is wrong.
   */
  private String idOfTheAggregateIfItHasOne(
      final A workflowAggregate) {

    if (workflowAggregate == null) {
      return null;
    }
    try {
      final var aggregateId = aggregatePersistenceSupport.getAggregateId(workflowAggregate);
      return aggregateId == null
          ? null
          : aggregateId.toString();
    } catch (final RuntimeException e) {
      return null;
    }

  }

  /**
   * Notes in the trail that the aggregate was saved, and puts its id into the logging context. A
   * generated id is known from this moment on.
   */
  private void aggregateSaved(
      final Object workflowAggregateId) {

    LogContext
        .add(
            LogContext.WORKFLOW_AGGREGATE_ID,
            workflowAggregateId == null
                ? null
                : workflowAggregateId.toString());
    DebugTrail.step(CoreStep.AGGREGATE_SAVED, "'{}'", workflowAggregateClass.getName());

  }

  /**
   * Starts the workflow of a newly saved aggregate.
   *
   * @param workflowAggregate The workflow aggregate
   * @return The attached workflow aggregate
   */
  public A startWorkflow(
      final A workflowAggregate) {

    return execute(PhaseOperation.START_WORKFLOW, workflowAggregate, Map.of());

  }

  /**
   * Starts a new workflow by a message start event. The start works like
   * {@link #startWorkflow(Object)}: the FIRST prioritized adapter starts, its ID is persisted
   * with the outbox entry, and a workflow is started at most once per aggregate.
   * <p>
   * The message has to start THIS process. A message which starts another process is refused
   * before anything is saved, where the adapter which starts the workflow reported the
   * messages of its model (see
   * {@link io.vanillabp.integration.adapter.migration.workflowstart.StartMessages}).
   *
   * @param workflowAggregate The workflow aggregate
   * @param messageName The BPMN message name of the message start event, plain as the
   *          application knows it
   * @return The attached workflow aggregate
   * @throws IllegalArgumentException If the message does not start this process
   */
  public A startWorkflowByMessage(
      final A workflowAggregate,
      final String messageName) {

    if ((startMessages != null) && !adapterProcessServices.isEmpty()) {
      startMessages
          .refuseAMessageWhichStartsAnotherProcess(
              adapterProcessServices
                  .getFirst()
                  .getAdapterId(),
              workflowModuleId,
              bpmnProcessId,
              messageName);
    }

    return execute(
        PhaseOperation.START_WORKFLOW_BY_MESSAGE,
        workflowAggregate,
        Map.of(PhaseTwoCall.ARG_MESSAGE_NAME, messageName));

  }

  /**
   * Completes an asynchronous task (a <code>&#64;WorkflowTask</code> method with a
   * <code>&#64;TaskId</code> parameter, which returned without completing).
   *
   * @param workflowAggregate The workflow aggregate
   * @param taskId The task's ID (as reported to the <code>&#64;TaskId</code> parameter)
   * @return The attached workflow aggregate
   */
  public A completeTask(
      final A workflowAggregate,
      final String taskId) {

    return execute(PhaseOperation.COMPLETE_TASK, workflowAggregate, Map.of(PhaseTwoCall.ARG_TASK_ID, taskId));

  }

  /**
   * Cancels an asynchronous task by BPMN error.
   *
   * @param workflowAggregate The workflow aggregate
   * @param taskId The task's ID
   * @param bpmnErrorCode The error code to be caught by BPMN error boundary events
   * @return The attached workflow aggregate
   */
  public A cancelTask(
      final A workflowAggregate,
      final String taskId,
      final String bpmnErrorCode) {

    return execute(
        PhaseOperation.CANCEL_TASK,
        workflowAggregate,
        Map.of(PhaseTwoCall.ARG_TASK_ID, taskId, PhaseTwoCall.ARG_BPMN_ERROR_CODE, bpmnErrorCode));

  }

  /**
   * Completes a USER task. User-task IDs live in a namespace of their own, so this is an
   * operation of its own.
   *
   * @param workflowAggregate The workflow aggregate
   * @param taskId The user task's ID
   * @return The attached workflow aggregate
   */
  public A completeUserTask(
      final A workflowAggregate,
      final String taskId) {

    return execute(PhaseOperation.COMPLETE_USER_TASK, workflowAggregate, Map.of(PhaseTwoCall.ARG_TASK_ID, taskId));

  }

  /**
   * Cancels a USER task by BPMN error.
   *
   * @param workflowAggregate The workflow aggregate
   * @param taskId The user task's ID
   * @param bpmnErrorCode The error code to be caught by BPMN error boundary events
   * @return The attached workflow aggregate
   */
  public A cancelUserTask(
      final A workflowAggregate,
      final String taskId,
      final String bpmnErrorCode) {

    return execute(
        PhaseOperation.CANCEL_USER_TASK,
        workflowAggregate,
        Map.of(PhaseTwoCall.ARG_TASK_ID, taskId, PhaseTwoCall.ARG_BPMN_ERROR_CODE, bpmnErrorCode));

  }

  /**
   * Correlates a message with the aggregate's workflow. PAYLOAD DOCTRINE: no message content
   * travels to the BPMS, only the message name and the optional correlation id.
   *
   * @param workflowAggregate The workflow aggregate
   * @param messageName The BPMN message name
   * @param correlationId The correlation id or <code>null</code>
   * @return The attached workflow aggregate
   */
  public A correlateMessage(
      final A workflowAggregate,
      final String messageName,
      final String correlationId) {

    final var args = new LinkedHashMap<String, String>();
    args.put(PhaseTwoCall.ARG_MESSAGE_NAME, messageName);
    if (correlationId != null) {
      args.put(PhaseTwoCall.ARG_CORRELATION_ID, correlationId);
    }
    return execute(PhaseOperation.CORRELATE_MESSAGE, workflowAggregate, args);

  }

  /**
   * Pushes a changed workflow aggregate to the BPMS which holds its workflow.
   * <p>
   * WHICH values travel is the business of the sync model ({@code @SyncWithBPMS}), not of
   * this method. WHERE they land depends on the task ID. <code>null</code> means the global
   * scope of the workflow. A task ID means the scope of that task instance only. A push to
   * the scope of a task deliberately leaves the global values as they were.
   * <p>
   * Called from inside the <code>&#64;WorkflowStartedByBpms</code> method of this BPMN
   * process, for the aggregate which that method builds, it does nothing. It returns the
   * aggregate as it was handed over, see {@link #isInsideTheStartOf(Object)}.
   *
   * @param workflowAggregate The workflow aggregate
   * @param taskId The ID of the task whose scope receives the values, or
   *        <code>null</code> for the workflow's global scope
   * @return The attached workflow aggregate
   */
  public A aggregateChanged(
      final A workflowAggregate,
      final String taskId) {

    if (isInsideTheStartOf(workflowAggregate)) {
      log.debug(
          "Skipped pushing the changed aggregate '{}' (BPMN process '{}' of workflow module '{}'): it "
              + "is reported from inside the @WorkflowStartedByBpms method which builds it, and the "
              + "start hands its values to the BPMS when it ends",
          aggregatePersistenceSupport.getAggregateId(workflowAggregate),
          bpmnProcessId,
          workflowModuleId);
      return workflowAggregate;
    }
    return execute(
        PhaseOperation.AGGREGATE_CHANGED,
        workflowAggregate,
        taskId == null
            ? Map.of()
            : Map.of(PhaseTwoCall.ARG_TASK_ID, taskId));

  }

  /**
   * Tells whether the given aggregate is the one which the <code>&#64;WorkflowStartedByBpms</code>
   * method of this BPMN process builds right now, on this thread.
   * <p>
   * That is the case where such a method runs and the aggregate is NEW: it has no id yet, or
   * an id which the persistence does not know. Often the id is not known before the start
   * saves the aggregate after the method returned. That is the normal case for a generated
   * id. An aggregate which the persistence knows already is NOT new. The method may return an
   * existing aggregate, which may have other workflows and open tasks. So a report about it
   * runs as always. So does every report where the persistence cannot load by id, because
   * then nothing tells a new aggregate from an existing one.
   * <p>
   * Skipping a report about a new aggregate loses nothing. Phase two would push the values to
   * a workflow whose start job has not finished. And finishing that job hands the same values
   * to the BPMS. An extension which observes the start reports it on its own, see
   * {@link io.vanillabp.integration.extension.spi.election.WorkflowElection#isInsideTheStartOf}.
   *
   * @param workflowAggregate The aggregate a report is about
   * @return Whether it is the aggregate which the running start of this BPMN process
   *         builds
   */
  public boolean isInsideTheStartOf(
      final Object workflowAggregate) {

    if ((workflowAggregate == null) || !RunningBpmsInitiatedStart.isRunningFor(workflowModuleId,
        bpmnProcessId) || !workflowAggregateClass.isInstance(workflowAggregate)) {
      return false;
    }
    final var aggregateId = aggregatePersistenceSupport.getAggregateId(workflowAggregateClass.cast(workflowAggregate));
    if ((aggregateId == null) || aggregateId.toString().isBlank()) {
      return true;
    }
    try {
      return aggregatePersistenceSupport.loadById(aggregateId) == null;
    } catch (final UnsupportedOperationException e) {
      return false;
    }

  }

  /**
   * Broadcasts a BPMN signal to every BPMS the workflow module is deployed to.
   * <p>
   * A signal is not addressed to a workflow. So nothing is probed, and no aggregate is loaded
   * or saved. Every deployed BPMS is asked, not only the first-priority one. During a
   * migration the workflows which wait for the signal are spread across them. A broadcast
   * which reached half of them would be worse than none.
   *
   * @param signalName The PLAIN BPMN signal name
   */
  public void sendSignal(
      final String signalName) {

    if ((signalName == null) || signalName.isBlank()) {
      throw new IllegalArgumentException(
          """
              No signal name given (BPMN process '%s' of workflow module '%s')! Pass the signal name \
              as it is modelled - VanillaBP applies the name scoping of the workflow module."""
              .formatted(bpmnProcessId, workflowModuleId));
    }
    execute(PhaseOperation.SEND_SIGNAL, null, Map.of(PhaseTwoCall.ARG_SIGNAL_NAME, signalName));

  }

  /**
   * Executes phase two of an operation. The {@link PhaseTwoRouter} dispatches it after the
   * local transaction was committed. The BPMS is elected the way the operation says
   * ({@link Election}). Operations which chose an adapter in phase one use the adapter
   * persisted with the entry. Operations which address whichever BPMS holds the workflow now
   * probe again.
   *
   * @param operation The operation to execute
   * @param workflowAggregateId The ID of the workflow aggregate in its own type, or
   *          <code>null</code> for an operation which is not about one workflow
   * @param adapterId The adapter ID persisted with the entry, or <code>null</code>
   * @param args The operation's arguments as they were scheduled
   * @param previouslyAttempted Whether the outbox entry was dispatched before
   */
  public void executePhaseTwo(
      final PhaseOperation operation,
      final Object workflowAggregateId,
      final String adapterId,
      final Map<String, String> args,
      final boolean previouslyAttempted) {

    switch (operation.election()) {
      case STARTS_THE_WORKFLOW -> startWorkflowPhaseTwo(
          operation, workflowAggregateId, adapterId, args, previouslyAttempted);
      case HOLDS_THE_TASK, HOLDS_THE_USER_TASK, HOLDS_THE_WORKFLOW -> addressWorkflowPhaseTwo(
          operation, workflowAggregateId, args);
      case EVERY_DEPLOYED_BPMS -> broadcastPhaseTwo(operation, adapterId, args);
      case OWN_DISPATCH -> throw notAProcessServiceOperation(operation);
    }

  }

  /**
   * Phase one of an operation which STARTS a workflow. There is nothing to probe yet. So the
   * first prioritized adapter is elected, and its id travels with the entry. Phase two uses
   * exactly this adapter, and does not elect one again from the priorities of that later
   * moment.
   */
  private A startWorkflow(
      final PhaseOperation operation,
      final A workflowAggregate,
      final Map<String, String> args) {

    // persist to get the ID in case of @Id @GeneratedValue, or to force optimistic locking
    // exceptions before the workflow runs, if the aggregate was already persisted before
    final var attachedAggregate = aggregatePersistenceSupport
        .save(workflowAggregate);

    final var aggregateId = aggregatePersistenceSupport
        .getAggregateId(attachedAggregate);

    // checked ONCE here for all adapters. The aggregate's ID is the identifier of the
    // workflow (business key or process variable), and the idempotency key of the outbox
    if ((aggregateId == null) || aggregateId.toString().isBlank()) {
      throw new IllegalStateException(
          """
              The ID of the workflow aggregate of class '%s' is null or blank after saving! The ID \
              identifies the workflow in the BPMS (business key / process variable) and is part of \
              the start's idempotency key - assign it before %s or use a generated ID which is \
              assigned on save."""
              .formatted(workflowAggregateClass.getName(), operation.describe(args)));
    }
    aggregateSaved(aggregateId);

    final var adapter = adapterProcessServices
        .getFirst();
    LogContext.add(LogContext.ADAPTER, adapter.getAdapterId());
    DebugTrail.step(CoreStep.BPMS_ELECTED, "the first of the prioritized adapters starts a workflow");

    handlerOf(adapter, operation, args)
        .phaseOne(phaseOneRequest(attachedAggregate, args));
    DebugTrail.step(CoreStep.CHECKED_BY_ADAPTER, "{}", operation.describe(args));

    schedulePhaseTwo(operation, aggregateId, adapter.getAdapterId(), adapter.getAdapterId(), args);

    // the workflow belongs to this adapter from now on. The next operation on it has to know
    // that BEFORE phase two ran. On a remote BPMS the start is dispatched asynchronously. So
    // an operation which follows right away would otherwise find no hint at all, and fail
    // instead of waiting for the BPMS to catch up
    rememberWorkflowAdapter(aggregateId, adapter.getAdapterId());

    return attachedAggregate;

  }

  /**
   * The workflow aggregates whose start is dispatched at the moment, each with the end of the
   * workflow if it was reported before the dispatch is over. An engine in the same process may
   * run a short workflow to its end while the adapter starts it. A remote one may report the end
   * before the transaction of the dispatch committed. In both cases there is no row yet which
   * could take the end.
   */
  private final Map<String, java.util.concurrent.atomic.AtomicReference<ReportedEnd>> startsBeingDispatched = new ConcurrentHashMap<>();

  private record ReportedEnd(
                             String workflowId) {
  }

  /**
   * Says that a dispatch is over. Where it started a workflow which has ended meanwhile, the end
   * is written into the row which the dispatch wrote. The router calls it after every dispatch,
   * outside of the transaction it opened.
   *
   * @param workflowAggregateId The workflow aggregate of the dispatched call, or <code>null</code>
   * @param succeeded Whether the dispatch wrote what it had to write
   */
  void theDispatchIsOver(
      final String workflowAggregateId,
      final boolean succeeded) {

    final var reported = workflowAggregateId == null
        ? null
        : startsBeingDispatched.remove(workflowAggregateId);
    final var end = reported == null
        ? null
        : reported.get();
    if (succeeded && (end != null)) {
      // the row is younger than the end. So this moment is taken, or an end without the id of
      // its workflow would look like the one of an earlier workflow
      writeDownTheWorkflowEnd(workflowAggregateId, end.workflowId(), Instant.now());
    }

  }

  /**
   * Writes the end of a workflow into the row about its start, inside the transaction which runs
   * on this thread.
   *
   * @param workflowAggregateId The workflow aggregate of the workflow
   * @param workflowId The BPMS' own id of the workflow, <code>null</code> where it is not known
   * @param endedAt When the workflow ended
   */
  private void recordWorkflowEnd(
      final Object workflowAggregateId,
      final String workflowId,
      final Instant endedAt) {

    if (workflowAggregateId == null) {
      return;
    }
    final var startBeingDispatched = startsBeingDispatched.get(workflowAggregateId.toString());
    if (startBeingDispatched != null) {
      // before the row is looked for. So either the row is there, or the dispatch finds this
      startBeingDispatched.set(new ReportedEnd(workflowId));
    }
    deliveryRecords
        .recordWorkflowEnd(
            workflowAggregateId,
            workflowId,
            endedAt == null
                ? Instant.now()
                : endedAt);

  }

  /**
   * Writes down that a workflow ended. It takes the transaction which runs, or one of its own. An
   * embedded BPMS ends a workflow in a transaction. If that rolls back, the workflow has not
   * ended, and the end is not written either.
   * <p>
   * A failure does not reach the caller, unless it ended the caller's transaction. The row is only
   * a hint, and without the end in it the BPMS is asked one day.
   *
   * @param workflowAggregateId The workflow aggregate of the workflow
   * @param workflowId The BPMS' own id of the workflow, <code>null</code> where it is not known
   * @param endedAt When the workflow ended
   */
  public void writeDownTheWorkflowEnd(
      final Object workflowAggregateId,
      final String workflowId,
      final Instant endedAt) {

    final Supplier<Void> work = () -> {
      recordWorkflowEnd(workflowAggregateId, workflowId, endedAt);
      return null;
    };
    final var runner = getTransactionRunner(null);
    final var joins = (runner != null) && runner.isTransactionActive();
    try {
      if (runner == null) {
        work.get();
      } else if (joins) {
        runner.inCurrent(work);
      } else {
        runner.requireNew(work);
      }
    } catch (final RuntimeException e) {
      if (joins && io.vanillabp.integration.adapter.migration.transaction.TransactionLoss.endedTheTransaction(e)) {
        throw e;
      }
      log.debug(
          "The end of the workflow of aggregate '{}' (BPMN process '{}' of workflow module '{}') could not be "
              + "written down - its BPMS is asked whether it ended once the row about its start gets old",
          workflowAggregateId,
          bpmnProcessId,
          workflowModuleId,
          e);
    }

  }

  /**
   * Asks the adapter which a start row names whether that workflow still runs. The cleanup of the
   * start rows calls it, on a thread and without a transaction.
   *
   * @param workflowStart The row
   * @return What the BPMS knows about the workflow, or <code>null</code> where this application
   *         has no such adapter any more, or where the adapter cannot find workflows at all
   */
  public WorkflowAwareness awarenessOfRecordedWorkflow(
      final TaskDelivery workflowStart) {

    final var adapter = Stream
        .concat(adapterProcessServices.stream(), deploymentAdapterProcessServices.stream())
        .filter(candidate -> candidate.getAdapterId().equals(workflowStart.adapterId()))
        .findFirst()
        .orElse(null);
    if ((adapter == null) || !adapter.canLocateWorkflows()) {
      return null;
    }
    return adapter
        .awarenessOfWorkflow(
            workflowScope(),
            aggregatePersistenceSupport,
            convertAggregateId(workflowStart.workflowAggregateId()),
            workflowStart.workflowId());

  }

  /**
   * Phase two of an operation which STARTS a workflow. The adapter elected in phase one was
   * persisted with the outbox entry, and it is used here. It is not elected again from the
   * priorities of that later moment. If the entry was dispatched before (a recovered or
   * retried entry), the re-dispatch mitigation first asks whether the previous dispatch
   * already started the workflow. The row written when the recorded adapter started it says
   * so without asking anybody. Where there is no such row,
   * {@link MigratableProcessService#awarenessOfWorkflowForRedispatch} is probed on that
   * adapter. If the workflow is known already, the entry is consumed without starting a
   * second instance. A remaining at-least-once window is ACCEPTED: a crash between the remote
   * start and marking the entry done, before any lag of the awareness caught up. This
   * mitigation makes duplicates rare, it does not close the window.
   */
  private void startWorkflowPhaseTwo(
      final PhaseOperation operation,
      final Object workflowAggregateId,
      final String adapterId,
      final Map<String, String> args,
      final boolean previouslyAttempted) {

    final var subject = subjectOf(workflowAggregateId);
    final var adapter = adapterProcessServices
        .stream()
        .filter(processService -> processService.getAdapterId().equals(adapterId))
        .findFirst()
        .orElseThrow(() -> {
          // the entry has just been read. So the id for which it waits is known now, even
          // where a start could not ask for it. That is the whole answer which a store like
          // gruelbox gives to that question
          reportUnconfiguredAdapterIdOfADispatch(adapterId);
          return new IllegalStateException(
              """
                  Cannot execute phase two of %s of %s: adapter '%s' is not (or no longer) configured! \
                  The outbox entry is stale - the adapter was probably removed from the configuration \
                  (property 'vanillabp.prioritized-adapters' or its module-/workflow-level overrides) \
                  after the entry was scheduled. Restore the adapter's configuration or remove the \
                  entry from the outbox store."""
                  .formatted(operation.describe(args), subject, adapterId));
        });

    if (previouslyAttempted && skipRedispatchedStart(adapter, workflowAggregateId, operation.describe(args),
        plannedAtOf(args))) {
      DebugTrail.step(CoreStep.DISPATCH_SKIPPED, "an earlier attempt started the workflow already");
      return;
    }
    startsBeingDispatched
        .put(workflowAggregateId.toString(), new java.util.concurrent.atomic.AtomicReference<>());
    // where the adapter says which workflow it created, this is the one moment when anybody
    // ever learns it. Phase two returns nothing, and the instance was created on the other
    // side of the commit. The version of the process definition comes along where the
    // adapter names it
    final var startedWorkflow = new StartedWorkflow();
    runPhaseTwo(
        adapter,
        "%s of %s".formatted(operation.describe(args), subject),
        () -> handlerOf(adapter, operation, args)
            .phaseTwo(phaseTwoRequest(workflowAggregateId, args, startedWorkflow)));
    final var startedWorkflowId = startedWorkflow.workflowId;
    // the workflow exists now, and this adapter created it. The next operation on it (the
    // classic one is correlating the message which lets it continue) probes this adapter
    // first, and waits for the visibility delay of its BPMS instead of failing
    rememberWorkflowAdapter(workflowAggregateId, adapterId, startedWorkflowId.get());
    // and it is written down, because a cache is limited and does not survive a restart,
    // while the question "which workflow does this aggregate belong to" outlives both
    deliveryRecords
        .recordWorkflowStart(adapterId, workflowAggregateId, startedWorkflowId.get(),
            startedWorkflow.processVersion.get());

  }

  /**
   * What phase two of a START says about the workflow it created. Both methods of the sink
   * are implemented. So an adapter which names no version reports the id all the same, and
   * leaves the version empty.
   */
  private static final class StartedWorkflow implements io.vanillabp.integration.adapter.spi.workflowstart.WorkflowStartReport {

    private final java.util.concurrent.atomic.AtomicReference<String> workflowId = new java.util.concurrent.atomic.AtomicReference<>();

    private final java.util.concurrent.atomic.AtomicReference<String> processVersion = new java.util.concurrent.atomic.AtomicReference<>();

    @Override
    public void startedWorkflow(
        final String workflowId) {

      startedWorkflow(workflowId, null);

    }

    @Override
    public void startedWorkflow(
        final String workflowId,
        final String processVersion) {

      this.workflowId.set(workflowId);
      this.processVersion.set(processVersion);
      LogContext.add(LogContext.WORKFLOW_ID, workflowId);

    }

  }

  /**
   * When the START in the given arguments was planned.
   *
   * @return The moment, or <code>null</code> for an entry planned before the moment was
   *         recorded, or for one whose value nobody can read
   */
  private Instant plannedAtOf(
      final Map<String, String> args) {

    final var plannedAt = args.get(PhaseTwoCall.ARG_PLANNED_AT);
    if (plannedAt == null) {
      return null;
    }
    try {
      return Instant.parse(plannedAt);
    } catch (final java.time.format.DateTimeParseException e) {
      // without the moment every workflow of the aggregate counts. The re-dispatch did that
      // before the moment was recorded
      log.debug("Ignored unreadable planning moment '{}' of a start of BPMN process '{}'", plannedAt,
          bpmnProcessId, e);
      return null;
    }

  }

  /**
   * The re-dispatch mitigation: whether the recorded adapter already knows the workflow of a
   * START entry which was tried before. The start row is read first. It is written once the
   * adapter reported the workflow it created. So it answers in the window in which a BPMS
   * that answers from a read model does not know the workflow yet.
   * <p>
   * An aggregate may have a second workflow once its first one ended. So the row and the probe
   * may both be about that earlier workflow. Only a workflow started at or after the moment
   * the entry was planned counts. The row counts where it was written then, and the adapter
   * gets the moment for its probe.
   *
   * @param plannedAt When the entry was planned, <code>null</code> where nobody knows
   * @return Whether the start has to be SKIPPED (the workflow already exists, so the previous
   *         dispatch succeeded)
   * @throws IllegalStateException If the BPMS is unavailable. The outbox entry stays pending
   *         and is retried
   */
  private boolean skipRedispatchedStart(
      final MigratableProcessService<A> adapter,
      final Object workflowAggregateId,
      final String operationDescription,
      final Instant plannedAt) {

    // the row written when this adapter started the workflow is the answer which a search
    // cannot give while the BPMS' read model is behind. Asking anyway would start a second
    // instance
    final var started = deliveryRecords.workflowStartRowOf(workflowAggregateId);
    if ((started != null) && adapter.getAdapterId().equals(started.adapterId()) && writtenForThisEntry(started,
        plannedAt)) {
      log.debug(
          "Skipped re-dispatched phase two of {} of aggregate '{}' (BPMN process '{}' of "
              + "workflow module '{}'): VanillaBP wrote down that adapter '{}' started workflow "
              + "'{}' for it - the previous dispatch attempt succeeded, the outbox entry is "
              + "consumed without starting a second instance",
          operationDescription,
          workflowAggregateId,
          bpmnProcessId,
          workflowModuleId,
          adapter.getAdapterId(),
          started.workflowId());
      return true;
    }
    final var awareness = adapter.awarenessOfWorkflowForRedispatch(workflowScope(), aggregatePersistenceSupport,
        workflowAggregateId, plannedAt);
    switch (awareness) {
      case ACTIVE, COMPLETED -> {
        log.debug(
            "Skipped re-dispatched phase two of {} of aggregate '{}' (BPMN process '{}' of "
                + "workflow module '{}'): adapter '{}' already knows the workflow ({}) - the "
                + "previous dispatch attempt succeeded, the outbox entry is consumed without "
                + "starting a second instance",
            operationDescription,
            workflowAggregateId,
            bpmnProcessId,
            workflowModuleId,
            adapter.getAdapterId(),
            awareness);
        return true;
      }
      case BPMS_UNAVAILABLE -> throw new IllegalStateException(
          """
              The BPMS of adapter '%s' is unavailable while probing whether the workflow of \
              aggregate '%s' (BPMN process '%s' of workflow module '%s') was already started by a \
              previous dispatch attempt! The outbox entry stays pending and is retried."""
              .formatted(adapter.getAdapterId(), workflowAggregateId, bpmnProcessId, workflowModuleId));
      default -> {
        // UNKNOWN_TO_BPMS: the previous attempt did not start the workflow (or the adapter
        // cannot tell). Go on, because the adapter's phase two is idempotent
      }
    }
    return false;

  }

  /**
   * Whether the start row was written by an earlier attempt of the entry planned at the given
   * moment. A row older than the entry belongs to an earlier workflow of the same aggregate.
   * <p>
   * Both moments are read from the clocks of the application's nodes. The row is written
   * after the entry was dispatched. So for this entry's own workflow it is younger, by the
   * time which the dispatch took. Where the clocks of two nodes differ by more than that, the
   * row looks older. Then the adapter's probe answers instead. The workflow exists, so the
   * probe finds it. At worst it starts a duplicate.
   */
  private static boolean writtenForThisEntry(
      final TaskDelivery started,
      final Instant plannedAt) {

    if ((plannedAt == null) || (started.recordedAt() == null)) {
      return true;
    }
    return !started.recordedAt().isBefore(plannedAt);

  }

  /**
   * Phase one of an operation addressed to whichever BPMS holds the task or the workflow. The
   * aggregate is saved, and the adapters are probed the way the operation's election says.
   * The elected adapter's handler asks its question, and the operation is planned in the
   * outbox.
   */
  private A addressWorkflow(
      final PhaseOperation operation,
      final A workflowAggregate,
      final Map<String, String> args) {

    // persist changes made before the operation, the same as for a workflow start. The
    // aggregate uses the caller's transaction
    final var attachedAggregate = aggregatePersistenceSupport
        .save(workflowAggregate);
    final var aggregateId = aggregatePersistenceSupport
        .getAggregateId(attachedAggregate);

    aggregateSaved(aggregateId);

    final var subject = subjectOf(aggregateId);

    final var recordedLocation = deliveryRecords.locate(operation, aggregateId, args, adapterProcessServices);
    final var location = recordedLocation != null
        ? recordedLocation
        : elect(operation, aggregateId, args, subject, WorkflowLocator.Patience.NONE);
    elected(
        location,
        recordedLocation != null
            ? "the delivery record of the task names it"
            : "the adapters were asked");

    switch (location.awareness()) {
      case COMPLETED -> {
        // what the operation would move forward is over: a no-op with a warning. The
        // aggregate is saved either way, and that is what the caller mainly wanted
        log.warn(
            "Ignored {} of {}: adapter '{}' reports it as already completed",
            operation.describe(args),
            subject,
            location.adapter().getAdapterId());
        return attachedAggregate;
      }
      case UNKNOWN_TO_BPMS -> {
        if (!addressesTheWorkflow(operation) || !location.isUnknownButExpected()) {
          throw unknownToEveryBpms(operation, aggregateId, args, subject);
        }
        // the workflow exists, because the hinted adapter holds it. But its read model has
        // not caught up. Plan the operation and let the dispatch ask again. There waiting
        // costs an attempt, not the caller's database connection
        reportNotVisibleYet(location.hintedAdapterId(), subject, operation.describe(args));
      }
      default -> {
        // ACTIVE: go on below
      }
    }

    final var adapter = location.adapter();
    if (adapter != null) {
      handlerOf(adapter, operation, args)
          .phaseOne(phaseOneRequest(attachedAggregate, args));
      DebugTrail.step(CoreStep.CHECKED_BY_ADAPTER, "{}", operation.describe(args));
    }

    // NO adapter id is persisted. The BPMS which holds the workflow is asked again at
    // dispatch time, because a migration may have moved it between the two phases
    schedulePhaseTwo(operation, aggregateId, null, adapterIdOf(location), args);

    return attachedAggregate;

  }

  /**
   * Phase two of an operation addressed to whichever BPMS holds the task or the workflow.
   * The election runs again here. What is gone by now is a stale entry, which is logged and
   * consumed.
   */
  private void addressWorkflowPhaseTwo(
      final PhaseOperation operation,
      final Object workflowAggregateId,
      final Map<String, String> args) {

    final var subject = subjectOf(workflowAggregateId);

    // an unreachable BPMS is worth a second question here, where no application
    // transaction is open. A read model which has not caught up is not waited for. This
    // thread dispatches the entries of every workflow of this store. The entry of the one
    // workflow which nobody can find yet is given back with a due time instead
    final var location = elect(
        operation, workflowAggregateId, args, subject, WorkflowLocator.Patience.RETRY_UNAVAILABLE);
    elected(location, "the adapters were asked");

    switch (location.awareness()) {
      case UNKNOWN_TO_BPMS -> {
        if (addressesTheWorkflow(operation) && location.isUnknownButExpected()) {
          throw stillNotVisible(
              location.hintedAdapterId(),
              subject,
              operation.describe(args),
              workflowIdOf(workflowAggregateId));
        }
        log.warn(
            "Skipped phase two of {} of {}: no configured BPMS knows it any more (a stale outbox "
                + "entry - it disappeared between scheduling and dispatch); the entry is consumed",
            operation.describe(args),
            subject);
        DebugTrail.step(CoreStep.DISPATCH_SKIPPED, "no BPMS knows it");
      }
      case COMPLETED -> {
        log.warn(
            "Skipped phase two of {} of {}: it has ended already; the entry is consumed",
            operation.describe(args),
            subject);
        DebugTrail.step(CoreStep.DISPATCH_SKIPPED, "it has ended already");
      }
      // BPMS_UNAVAILABLE cannot get here (locate throws). The outbox retries
      default -> {
        final var workflowId = addressesTheWorkflow(operation)
            ? workflowIdStartedBy(location.adapter(), workflowAggregateId)
            : null;
        final var taskRow = addressesTheWorkflow(operation)
            ? taskRowDeliveredBy(location.adapter(), workflowAggregateId, args)
            : null;
        // where VanillaBP knows no id of the workflow, the adapter has to search for it. What
        // it finds is written down, so the next operation does not search again
        final var foundWorkflow = addressesTheWorkflow(operation) && (workflowId == null)
            ? new FoundWorkflow()
            : null;
        runPhaseTwo(
            location.adapter(),
            "%s of %s".formatted(operation.describe(args), subject),
            () -> handlerOf(location.adapter(), operation, args)
                .phaseTwo(phaseTwoRequestAbout(workflowAggregateId, args, workflowId, taskRow, foundWorkflow)));
        if ((foundWorkflow != null) && (foundWorkflow.workflowId.get() != null)) {
          deliveryRecords
              .recordFoundWorkflow(
                  location.adapter().getAdapterId(),
                  workflowAggregateId,
                  foundWorkflow.workflowId.get(),
                  getTransactionRunner(null));
        }
        deliveryRecords
            .writeDownThatTheTaskIsClosed(operation, workflowAggregateId, args, subject);
      }
    }

  }

  /**
   * Notes in the trail which adapter holds what an operation is about, and puts the adapter into
   * the logging context.
   *
   * @param location What the election found
   * @param how What the answer comes from
   */
  private void elected(
      final WorkflowLocator.Location<A> location,
      final String how) {

    LogContext.add(LogContext.ADAPTER, adapterIdOf(location));
    DebugTrail.step(CoreStep.BPMS_ELECTED, "{}, and the answer is {}", how, location.awareness());

  }

  /**
   * Phase one of an operation which every deployed BPMS gets: one outbox entry per BPMS, each
   * with the adapter for which it was written.
   */
  private A broadcast(
      final PhaseOperation operation,
      final Map<String, String> args) {

    final var targets = deploymentAdapterProcessServices.isEmpty()
        ? adapterProcessServices
        : deploymentAdapterProcessServices;

    RuntimeException failure = null;
    for (final var adapter : targets) {
      LogContext.add(LogContext.ADAPTER, adapter.getAdapterId());
      try {
        handlerOf(adapter, operation, args)
            .phaseOne(phaseOneRequest(null, args));
        DebugTrail.step(CoreStep.CHECKED_BY_ADAPTER, "{}", operation.describe(args));
        schedulePhaseTwo(operation, null, adapter.getAdapterId(), adapter.getAdapterId(), args);
      } catch (final RuntimeException e) {
        // every BPMS is asked before the first failure is reported. A broadcast which
        // stopped at the first unreachable BPMS would leave the others waiting. And the
        // outbox retries what was scheduled anyway
        log.error(
            "{} of workflow module '{}' through adapter '{}' failed",
            operation.describe(args),
            workflowModuleId,
            adapter.getAdapterId(),
            e);
        if (failure == null) {
          failure = e;
        }
      }
    }
    if (failure != null) {
      throw failure;
    }
    return null;

  }

  /**
   * Phase two of an operation which every deployed BPMS gets. The adapter of the entry is
   * the one for which it was written. There is no election, because a broadcast is not about
   * a workflow.
   */
  private void broadcastPhaseTwo(
      final PhaseOperation operation,
      final String adapterId,
      final Map<String, String> args) {

    final var adapter = deploymentAdapterProcessServices
        .stream()
        .filter(candidate -> candidate.getAdapterId().equals(adapterId))
        .findFirst()
        .orElseThrow(() -> {
          // an entry with an adapter id is part of what a start asks the store about. So the
          // dispatch of this one answers that question too, where the start could not
          reportUnconfiguredAdapterIdOfADispatch(adapterId);
          return new IllegalStateException(
              """
                  Cannot execute phase two of %s of BPMN process '%s' (workflow module '%s'): the \
                  adapter '%s' the outbox entry was written for is not configured (any more)! Either \
                  restore the adapter's configuration or remove the entry from the outbox store."""
                  .formatted(operation.describe(args), bpmnProcessId, workflowModuleId, adapterId));
        });

    runPhaseTwo(
        adapter,
        "%s of %s".formatted(operation.describe(args), subjectOf(null)),
        () -> handlerOf(adapter, operation, args).phaseTwo(phaseTwoRequest(null, args)));

  }

  /**
   * Plans phase two of an operation in the outbox of this aggregate.
   *
   * @param operation The operation being planned
   * @param workflowAggregateId The aggregate the operation is about, or
   *          <code>null</code> where it is about none
   * @param persistedAdapterId The adapter which has to execute phase two, or
   *          <code>null</code> where it is elected at dispatch time
   * @param electedAdapterId The adapter to which phase one talked. The message about a
   *          missing outbox names it, where the persisted one is null
   * @param args The operation's arguments
   */
  private void schedulePhaseTwo(
      final PhaseOperation operation,
      final Object workflowAggregateId,
      final String persistedAdapterId,
      final String electedAdapterId,
      final Map<String, String> args) {

    final var scheduledArgs = withPlannedAt(operation, withActivation(operation, args));

    // only a safety net. The outbox was already resolved and checked at startup
    // (validatePhaseTwoOutboxAtStartup). This only fires if that was skipped
    final var outbox = resolvePhaseTwoOutbox();
    if (outbox == null) {
      throw new IllegalStateException(
          buildNoOutboxMessage(electedAdapterId));
    }

    final var scheduled = outbox
        .schedule(
            PhaseTwoCall
                .of(
                    operation,
                    workflowModuleId,
                    bpmnProcessId,
                    workflowAggregateId == null
                        ? null
                        : workflowAggregateId.toString(),
                    persistedAdapterId,
                    scheduledArgs));
    if (!scheduled) {
      reportDiscardedSchedule(
          operation,
          "%s of %s".formatted(operation.describe(scheduledArgs), subjectOf(workflowAggregateId)));
      return;
    }
    final var activationId = scheduledArgs.get(PhaseTwoCall.ARG_ACTIVATION_ID);
    DebugTrail
        .step(
            CoreStep.PLANNED_IN_OUTBOX,
            "{}{}",
            operation.describe(args),
            activationId == null
                ? ""
                : ", planned by activation '%s'".formatted(activationId));

  }

  /**
   * Adds the moment when a START or a correlation is planned to its arguments, see
   * {@link PhaseTwoCall#ARG_PLANNED_AT}. The dispatch which repeats a start can then tell an
   * earlier workflow of the same aggregate from the one this entry starts. An adapter which
   * keeps a message for a while counts that time from this moment, so a repeated dispatch
   * does not make the wait longer.
   */
  private static Map<String, String> withPlannedAt(
      final PhaseOperation operation,
      final Map<String, String> args) {

    if ((operation.election() != Election.STARTS_THE_WORKFLOW) && (operation != PhaseOperation.CORRELATE_MESSAGE)) {
      return args;
    }
    final var withPlannedAt = new LinkedHashMap<>(args);
    // milliseconds, because the stores keep the moment of a start row in milliseconds. A
    // finer moment would make a row written in the same millisecond look older
    withPlannedAt.put(PhaseTwoCall.ARG_PLANNED_AT, Instant.now().truncatedTo(ChronoUnit.MILLIS).toString());
    return withPlannedAt;

  }

  /**
   * Adds the activation in which the call is planned to the arguments of an operation which
   * asked to carry it.
   * <p>
   * It is read HERE, and not while the idempotency key is derived. This is the one path on
   * which such an operation is planned, and it runs on the thread of the handler. The value
   * has to reach the adapter at dispatch time as well, and by then nothing remembers that
   * thread.
   */
  private static Map<String, String> withActivation(
      final PhaseOperation operation,
      final Map<String, String> args) {

    if (!operation.carriesActivation()) {
      return args;
    }
    final var activationId = RunningActivation.current();
    if (activationId == null) {
      return args;
    }
    final var withActivation = new LinkedHashMap<>(args);
    withActivation.put(PhaseTwoCall.ARG_ACTIVATION_ID, activationId);
    return withActivation;

  }

  /**
   * The election of an operation on an existing workflow, in both phases.
   * <p>
   * An operation about the workflow itself reads the row written when the workflow started,
   * before it asks anybody. That row is durable. The election cache lives in the memory of
   * one node. After a restart, on a second node, and once the cache forgot, the row is the
   * only thing which still says that the workflow exists. Without the row, an adapter which
   * answers from a read model that has not caught up reads as "nobody knows this workflow".
   * Then the operation fails in phase one, or is consumed as stale in phase two. With the
   * row, the same answer reads as "not visible yet", just like with a cached hint. A row
   * which names an adapter that is no longer configured for this workflow does not count.
   * See decision 5 in the repository's DECISIONS.md.
   * <p>
   * The BPMS' own id of the workflow goes to the probe as well. So an adapter can ask its
   * engine by key instead of searching. An operation about a task asks by the task's id, and
   * reads no row.
   */
  private WorkflowLocator.Location<A> elect(
      final PhaseOperation operation,
      final Object workflowAggregateId,
      final Map<String, String> args,
      final String subject,
      final WorkflowLocator.Patience patience) {

    if (!addressesTheWorkflow(operation)) {
      return workflowLocator.locate(
          adapterProcessServices,
          adapter -> probe(operation, adapter, workflowAggregateId, args, null),
          workflowAggregateId,
          subject,
          patience);
    }
    final var writtenDown = writtenDownAbout(workflowAggregateId);
    LogContext.add(LogContext.WORKFLOW_ID, writtenDown.workflowId());
    return workflowLocator.locate(
        adapterProcessServices,
        adapter -> probe(operation, adapter, workflowAggregateId, args, writtenDown.workflowId()),
        workflowAggregateId,
        subject,
        patience,
        writtenDown.recordedStart());

  }

  /**
   * What VanillaBP wrote down about the workflow of the given aggregate. It is read before an
   * election of the workflow asks any adapter. The election of an operation uses it, and so
   * does the {@link WorkflowViewer}. So a read and an operation find a young workflow the same
   * way, also on a node whose election cache never saw it.
   * <p>
   * The start row comes first. Where it names an adapter among which this workflow is
   * elected, it gives the adapter and the id. Where there is no row, the id comes from
   * {@link #workflowIdOf(Object)}, which also reads the rows of open tasks.
   */
  private WorkflowLocator.WrittenDown writtenDownAbout(
      final Object workflowAggregateId) {

    final var started = deliveryRecords.workflowStartRowOf(workflowAggregateId);
    if ((started != null) && isAdapterOfThisWorkflow(started.adapterId())) {
      return new WorkflowLocator.WrittenDown(
          new WorkflowLocator.RecordedStart(started.adapterId(), started.workflowId()), started.workflowId());
    }
    if (started != null) {
      // the row is about an adapter among which this workflow is no longer elected. So its id
      // would go to adapters which never knew that workflow
      return new WorkflowLocator.WrittenDown(null, workflowLocator.rememberedWorkflowId(workflowAggregateId));
    }
    return new WorkflowLocator.WrittenDown(null, workflowIdOf(workflowAggregateId));

  }

  /**
   * Asks one adapter the question which the operation's election is about.
   *
   * @param workflowId The BPMS' own id of the workflow, handed to a probe about the
   *          workflow, or <code>null</code> where VanillaBP holds none
   */
  private WorkflowAwareness probe(
      final PhaseOperation operation,
      final MigratableProcessService<A> adapter,
      final Object workflowAggregateId,
      final Map<String, String> args,
      final String workflowId) {

    return switch (operation.election()) {
      case HOLDS_THE_TASK -> adapter
          .awarenessOfTask(workflowScope(), workflowAggregateId, args.get(PhaseTwoCall.ARG_TASK_ID));
      case HOLDS_THE_USER_TASK -> adapter
          .awarenessOfUserTask(workflowScope(), workflowAggregateId, args.get(PhaseTwoCall.ARG_TASK_ID));
      case HOLDS_THE_WORKFLOW -> adapter
          .awarenessOfWorkflow(workflowScope(), aggregatePersistenceSupport, workflowAggregateId, workflowId);
      default -> throw new IllegalStateException(
          "The election '%s' of operation '%s' asks no adapter anything!"
              .formatted(operation.election(), operation.name()));
    };

  }

  /**
   * Whether the operation addresses the workflow itself and not a task of it. That decides
   * three things: how patiently the BPMS is looked for, whether an operation may be planned
   * although no BPMS reports the workflow yet, and what a failure is called. A workflow is
   * SEARCHED for. So on an eventually consistent BPMS, a read model which is a moment behind
   * is the ordinary case. A task is asked about by its ID, which is an exact question. So an
   * unknown task is a definite answer.
   */
  private static boolean addressesTheWorkflow(
      final PhaseOperation operation) {

    return operation.election() == Election.HOLDS_THE_WORKFLOW;

  }

  /**
   * What phase one throws where every configured BPMS says that it does not know what the
   * operation addresses.
   */
  private RuntimeException unknownToEveryBpms(
      final PhaseOperation operation,
      final Object workflowAggregateId,
      final Map<String, String> args,
      final String subject) {

    final var hint = operation.wording().hintWhenUnknown();
    final var message = """
        No configured BPMS can serve %s of %s (probed adapters, in prioritized order: %s)! The \
        aggregate itself was saved. %s%s"""
        .formatted(
            operation.describe(args),
            subject,
            prioritizedAdapters,
            whyNobodyKnowsIt(operation, workflowAggregateId, args),
            hint.isEmpty()
                ? ""
                : " "
                    + hint);
    return addressesTheWorkflow(operation)
        ? new WorkflowNotFoundException(message)
        : new TaskNotFoundException(message);

  }

  /**
   * Why no BPMS knows what the operation addressed. Where the delivery record holds the id, it
   * says what the record SAYS about it. Where it does not, it gives the list of likely
   * causes.
   * <p>
   * The record is read only for an operation about a TASK. An operation about the workflow
   * may name a task as well, for example a push of a changed aggregate into the scope of one.
   * But then what was not found is the workflow, and the record of a task says nothing about
   * that.
   * <p>
   * This reads the same table as the deduplication of a delivery, but it is not that
   * question. The deduplication decides whether a delivery ran before. This looks up what a
   * caller's id is known as. Nothing about idempotency depends on it. A missing record costs
   * nothing but the sharper sentence.
   *
   * @param operation The operation no BPMS could serve
   * @param workflowAggregateId The workflow aggregate it was about
   * @param args The operation's arguments, which name the task
   * @return The part of the message which says why
   */
  private String whyNobodyKnowsIt(
      final PhaseOperation operation,
      final Object workflowAggregateId,
      final Map<String, String> args) {

    if (addressesTheWorkflow(operation)) {
      return "Likely causes: "
          + likelyCausesOfUnknownWorkflow();
    }
    final var askedAbout = DeliveryRecords.kindAskedAboutBy(operation);
    final var recorded = deliveryRecords.recordedKindOfTheTaskNamedBy(workflowAggregateId, args);
    if ((askedAbout != null) && (recorded != null) && (recorded != askedAbout)) {
      return theIdBelongsToAnotherKindOfTask(operation, args, recorded, askedAbout);
    }
    return "Likely causes: "
        + likelyCausesOfUnknownTask()
        + whatAMissingRecordCannotSay();

  }

  /**
   * What the record answers where the id which a caller named is the id of the other kind of
   * task. That is the mistake for which this message was written: <code>completeTask</code>
   * called with the id of a user task, and the BPMS answers "not found", because no job has
   * that key.
   * <p>
   * It says what the id is, and which method asks for that kind of key. It does NOT say that
   * the other method would succeed. Whether the task is still there is a question which only
   * that call can answer, and this one must not pretend otherwise.
   *
   * @param operation The operation no BPMS could serve
   * @param args The operation's arguments, which name the task
   * @param recorded The kind the record says the id belongs to
   * @param askedAbout The kind the operation asked a BPMS about
   * @return The sentences naming the kind and the method
   */
  private static String theIdBelongsToAnotherKindOfTask(
      final PhaseOperation operation,
      final Map<String, String> args,
      final TaskKind recorded,
      final TaskKind askedAbout) {

    final var methodToUse = METHOD_ASKING_ABOUT_THE_OTHER_KIND.get(operation);
    final var whatTheIdIs = """
        VanillaBP wrote down that '%s' is the id of %s, while this operation asks a BPMS about \
        %s. The two kinds of id live in namespaces of their own, so no BPMS finds %s under the \
        id of %s."""
        .formatted(
            args.get(PhaseTwoCall.ARG_TASK_ID),
            spellOut(recorded),
            spellOut(askedAbout),
            spellOut(askedAbout),
            spellOut(recorded));
    if (methodToUse == null) {
      return whatTheIdIs;
    }
    return whatTheIdIs + """
         The method which asks about %s is %s. Whether that task is still open is another \
        question, and only the call itself answers it."""
        .formatted(spellOut(recorded), methodToUse);

  }

  /**
   * Which method of the <code>ProcessService</code> asks about the OTHER kind of task than
   * the named operation. Four operations and four counterparts: every mix-up of a task and a
   * user task, in both directions, has a method it was meant for.
   * <p>
   * An operation which an EXTENSION contributed is not in here, although its election may
   * ask about a task. Such an operation has no method of its own in the
   * <code>ProcessService</code>. So the message names the kind, and leaves the method out
   * instead of inventing one.
   */
  private static final Map<PhaseOperation, String> METHOD_ASKING_ABOUT_THE_OTHER_KIND = Map
      .of(
          PhaseOperation.COMPLETE_TASK, "completeUserTask",
          PhaseOperation.CANCEL_TASK, "cancelUserTask",
          PhaseOperation.COMPLETE_USER_TASK, "completeTask",
          PhaseOperation.CANCEL_USER_TASK, "cancelTask");

  /**
   * A kind of task, as a reader of the message would say it.
   *
   * @param kind The kind to spell out
   * @return The words for it
   */
  private static String spellOut(
      final TaskKind kind) {

    return switch (kind) {
      case TASK -> "a task";
      case USER_TASK -> "a user task";
    };

  }

  private static String likelyCausesOfUnknownTask() {

    return "the task ID is wrong or outdated, the task was already completed long ago, or the "
        + "workflow was canceled. If a BPMS was reported unavailable, this operation would have "
        + "failed differently - an unknown task is a definite answer of all adapters.";

  }

  /**
   * Why the answer stayed a list of causes, although VanillaBP keeps a record per delivery.
   * The record of this id is gone or was never written. So what the id is cannot be read back
   * any more.
   * <p>
   * The retention is named, because it is the reason why a task completed a while ago gets
   * the list and not the sentence. An application without a store hears nothing about a
   * record, because there is none to miss.
   *
   * @return One sentence, or nothing where the application keeps no records
   */
  private String whatAMissingRecordCannotSay() {

    final var retention = deliveryRecords.retentionOfTheRecords();
    if ((deliveryRecords.resolveLog() == null) || (retention == null)) {
      return "";
    }
    return """
         VanillaBP keeps no record of this id, so it cannot say which kind of task the id \
        belongs to: a record is kept for %s after the task was last seen ('%s'), and a task \
        completed longer ago than that is a task nobody remembers."""
        .formatted(retention, DeliveryProperties.RETENTION_PROPERTY);

  }

  /**
   * The adapter which holds the workflow of the given aggregate. An EXTENSION needs this
   * election before it talks to a BPMS about a running workflow.
   * <p>
   * It is the read shape of the election, not the operation shape. A COMPLETED workflow is a
   * regular answer, because an extension may well have something to say about a workflow
   * which ended, the way the viewer API reads its history. And like a read, it waits out the
   * visibility window of an adapter which a hint points to. Nobody repeats the question for an
   * extension either.
   * <p>
   * But this caller may pay something which a read does not pay. An extension which REPORTS
   * something asks this while the transaction which wrote what it reports is still open. So
   * the wait holds that transaction, its database connection and the locks on the workflow
   * aggregate. Take the ten-second window of a Camunda 8 cluster whose exporter is behind.
   * Then as few concurrent reports as the connection pool is wide empty it for everybody. The
   * measurement is in {@code migration-adapter/README.md}, under "What an election costs a
   * caller which holds a transaction". Where the row about the start of the workflow is
   * there, nothing of this is paid: see {@link #locationOfWorkflow(Object)}.
   *
   * @param workflowAggregateId The ID of the workflow aggregate
   * @return The id of the adapter holding the workflow
   * @throws IllegalStateException If there is no start row which names a configured adapter,
   *           and no configured BPMS knows the workflow, or the BPMS which should hold it
   *           cannot be reached
   */
  public String adapterIdOfWorkflow(
      final Object workflowAggregateId) {

    return locationOfWorkflow(workflowAggregateId).adapterId();

  }

  /**
   * The same election. It answers the adapter id AND the BPMS' own id of the workflow, see
   * {@link io.vanillabp.integration.extension.spi.election.WorkflowElection#locationOfWorkflow}.
   * <p>
   * Both values are in the same place. Handing back only one of them, and making the caller
   * ask again, would be odd. The id is read from what VanillaBP already holds, and nothing
   * new is asked of any BPMS for it: first the record of a task delivery of that workflow,
   * then the election cache. A <code>null</code> id is a regular answer.
   * <p>
   * The row written when the workflow started is read FIRST. Its adapter started the
   * workflow, and a workflow does not change its BPMS. A new workflow starts in the first
   * adapter of the list, and a running one stays where it is. So where that adapter is still
   * one of this workflow's adapters, its id and the workflow id of the row are the answer.
   * No BPMS is asked, and nobody waits for a read model. That is also why this does not
   * throw after the workflow ended, for as long as the row lives
   * (<code>vanillabp.delivery.workflow-start-retention</code>). The row says who started the
   * workflow, not whether it still runs. Without such a row the election runs as it always
   * did. That is the case for a workflow started before the row existed, a row past its
   * period, an adapter which reports no workflow id, or an adapter which is not configured
   * any more.
   *
   * @param workflowAggregateId The ID of the workflow aggregate
   * @return Where the workflow is
   * @throws IllegalStateException If there is no start row which names a configured adapter,
   *           and no configured BPMS knows the workflow, or the BPMS which should hold it
   *           cannot be reached
   */
  public io.vanillabp.integration.extension.spi.election.WorkflowLocation locationOfWorkflow(
      final Object workflowAggregateId) {

    // the adapter which started the workflow holds it until its end. So the row about the
    // start answers without a round trip, and without waiting for a read model. The election
    // would give the same answer later. On a BPMS which forgot an ended workflow, it would
    // throw instead
    final var started = deliveryRecords.workflowStartRowOf(workflowAggregateId);
    if ((started != null) && isAdapterOfThisWorkflow(started.adapterId())) {
      return new io.vanillabp.integration.extension.spi.election.WorkflowLocation(
          started.adapterId(), started.workflowId());
    }

    final var subject = subjectOf(workflowAggregateId);
    final var workflowId = workflowIdOf(workflowAggregateId);
    final var location = workflowLocator
        .locate(
            adapterProcessServices,
            adapter -> adapter
                .awarenessOfWorkflow(
                    workflowScope(), aggregatePersistenceSupport, workflowAggregateId, workflowId),
            workflowAggregateId,
            subject,
            WorkflowLocator.Patience.WAIT_FOR_VISIBILITY);

    if (location.awareness() == WorkflowAwareness.UNKNOWN_TO_BPMS) {
      throw new IllegalStateException(
          """
              No configured BPMS knows the workflow of %s, so no extension can be told which BPMS \
              holds it (probed adapters, in prioritized order: %s)! Either the workflow was never \
              started, or its BPMS has forgotten it already.%s"""
              .formatted(
                  subject,
                  prioritizedAdapters,
                  location.isUnknownButExpected()
                      ? (" The adapter '%s' was expected to hold it and still did not report it "
                          + "after its workflowVisibilityDelay had passed - if that BPMS answers "
                          + "from a read model, its exporter is behind or has stopped.")
                          .formatted(location.hintedAdapterId())
                      : ""));
    }
    return new io.vanillabp.integration.extension.spi.election.WorkflowLocation(
        location
            .adapter()
            .getAdapterId(), workflowId);

  }

  /**
   * Where the workflow is, read from the delivery log alone
   * ({@link io.vanillabp.integration.extension.spi.election.WorkflowElection#recordedLocationOfWorkflow}).
   * The election cache is not asked. It is only a hint, and it would have to be probed.
   *
   * @param workflowAggregateId The ID of the workflow aggregate
   * @return Where the workflow is, or <code>null</code> where no row names an adapter which is
   *         configured for it
   */
  public io.vanillabp.integration.extension.spi.election.WorkflowLocation recordedLocationOfWorkflow(
      final Object workflowAggregateId) {

    final var recorded = deliveryRecords.workflowStartOf(workflowAggregateId);
    return (recorded != null) && isAdapterOfThisWorkflow(recorded.adapterId())
        ? new io.vanillabp.integration.extension.spi.election.WorkflowLocation(
            recorded.adapterId(), recorded.workflowId())
        : null;

  }

  /**
   * The BPMS' own id of the given workflow, as far as VanillaBP holds one. It is a hint
   * handed to an adapter, so that it can ask its engine by key instead of searching a read
   * model. It is also handed to an extension which asked where a workflow is, or which only
   * asked for the id
   * ({@link io.vanillabp.integration.extension.spi.election.WorkflowElection#workflowIdOf}).
   * <p>
   * There are two sources, in this order. The record of a task delivery of that workflow is
   * the first. It is written per delivery, it survives a restart, and it names the id which
   * the BPMS reported. The election cache is the second. It is free to read, but limited and
   * expiring, so it knows less. Nothing new is asked of any BPMS.
   * <p>
   * It is <code>null</code> where neither knew one. An adapter which reports no workflow id
   * looks like that, and so does a workflow for which nobody ever delivered anything.
   *
   * @param workflowAggregateId The ID of the workflow aggregate
   * @return The workflow's id in the BPMS or <code>null</code>
   */
  public String workflowIdOf(
      final Object workflowAggregateId) {

    final var recorded = deliveryRecords.workflowIdOf(workflowAggregateId);
    return recorded != null
        ? recorded
        : workflowLocator.rememberedWorkflowId(workflowAggregateId);

  }

  /**
   * Whether this workflow is elected among the given adapter. A start row names the adapter
   * which started the workflow. An id which the configuration dropped since would send an
   * extension to an adapter which is not there.
   */
  private boolean isAdapterOfThisWorkflow(
      final String adapterId) {

    return (adapterId != null) && adapterProcessServices
        .stream()
        .anyMatch(adapter -> adapterId.equals(adapter.getAdapterId()));

  }

  /**
   * The BPMS' own id of the given workflow, together with the version of the process
   * definition on which it runs, as far as VanillaBP holds them. It also says whether an empty
   * version may still come
   * ({@link io.vanillabp.integration.extension.spi.election.WorkflowElection#workflowStartOf}).
   * <p>
   * The same two sources as {@link #workflowIdOf(Object)}, in the same order. The election
   * cache knows no version and no adapter of a row. So an id which only the cache knows is
   * answered without an adapter and without a version, and with no promise that one will
   * come.
   *
   * @param workflowAggregateId The ID of the workflow aggregate
   * @return What VanillaBP holds about the workflow, or <code>null</code> where it holds no id
   */
  public io.vanillabp.integration.extension.spi.election.WorkflowStart workflowStartOf(
      final Object workflowAggregateId) {

    final var recorded = deliveryRecords.workflowStartOf(workflowAggregateId);
    if (recorded != null) {
      return recorded;
    }
    final var remembered = workflowLocator.rememberedWorkflowId(workflowAggregateId);
    return remembered == null
        ? null
        : new io.vanillabp.integration.extension.spi.election.WorkflowStart(null, remembered, null, false);

  }

  /**
   * The open user tasks of the workflow of the given aggregate, as far as the delivery log
   * holds them
   * ({@link io.vanillabp.integration.extension.spi.election.WorkflowElection#openUserTasksOf}).
   * The election cache knows no tasks, so the log is the only source.
   *
   * @param workflowAggregateId The ID of the workflow aggregate
   * @return The open user tasks, oldest delivery first, never <code>null</code>
   */
  public List<io.vanillabp.integration.extension.spi.election.OpenUserTask> openUserTasksOf(
      final Object workflowAggregateId) {

    return deliveryRecords.openUserTasksOf(workflowAggregateId);

  }

  /**
   * Hands over what the adapters said about the versions of their BPMN processes. The
   * registry of the workflow tasks calls it when it registers this process. The adapters
   * report their catalogs to that registry while they wire their BPMN.
   *
   * @param processVersions What the adapters registered
   */
  public void setProcessVersions(
      final io.vanillabp.integration.adapter.migration.workflowtask.ProcessVersions processVersions) {

    deliveryRecords.setProcessVersions(processVersions);

  }

  /**
   * What every message about an operation names: the workflow it happened to. The
   * operation's own words say what happened ({@link PhaseOperation#describe(Map)}).
   */
  private String subjectOf(
      final Object workflowAggregateId) {

    return workflowAggregateId == null
        ? "BPMN process '%s' of workflow module '%s'".formatted(bpmnProcessId, workflowModuleId)
        : "aggregate '%s' (BPMN process '%s' of workflow module '%s')"
            .formatted(workflowAggregateId, bpmnProcessId, workflowModuleId);

  }

  private PhaseOneRequest<A> phaseOneRequest(
      final A workflowAggregate,
      final Map<String, String> args) {

    return new PhaseOneRequest<>(
        workflowModuleId, bpmnProcessId, aggregatePersistenceSupport, workflowAggregate, args);

  }

  private PhaseTwoRequest<A> phaseTwoRequest(
      final Object workflowAggregateId,
      final Map<String, String> args) {

    return new PhaseTwoRequest<>(
        workflowModuleId, bpmnProcessId, aggregatePersistenceSupport, workflowAggregateId, args);

  }

  /**
   * The same request, with the BPMS' own id of the workflow where the adapter which runs phase
   * two started that workflow. And with the row of the task which the operation names, where
   * that adapter delivered the task.
   */
  private PhaseTwoRequest<A> phaseTwoRequestAbout(
      final Object workflowAggregateId,
      final Map<String, String> args,
      final String workflowId,
      final TaskDelivery taskRow,
      final FoundWorkflow foundWorkflow) {

    return new PhaseTwoRequest<>(
        workflowModuleId, bpmnProcessId, aggregatePersistenceSupport, workflowAggregateId, args, foundWorkflow, workflowId, taskRow);

  }

  /**
   * What phase two of an operation about a workflow says about the workflow it found. Only the
   * found id is kept. An adapter which reports a start here reports something which did not
   * happen, so that is dropped.
   */
  private static final class FoundWorkflow implements io.vanillabp.integration.adapter.spi.workflowstart.WorkflowStartReport {

    private final java.util.concurrent.atomic.AtomicReference<String> workflowId = new java.util.concurrent.atomic.AtomicReference<>();

    @Override
    public void startedWorkflow(
        final String workflowId) {
    }

    @Override
    public void foundWorkflow(
        final String workflowId) {

      this.workflowId.set(workflowId);
      LogContext.add(LogContext.WORKFLOW_ID, workflowId);

    }

  }

  /**
   * The row of the task which the operation names, where the given adapter is the one which
   * delivered that task. A row which another BPMS wrote names ids which mean nothing to this
   * adapter. So it is not handed over.
   */
  private TaskDelivery taskRowDeliveredBy(
      final MigratableProcessService<A> adapter,
      final Object workflowAggregateId,
      final Map<String, String> args) {

    final var row = deliveryRecords.taskRowOf(workflowAggregateId, args);
    return (row != null) && adapter.getAdapterId().equals(row.adapterId())
        ? row
        : null;

  }

  /**
   * The workflow id which the start row names, where the given adapter is the one which
   * started the workflow. An id which another BPMS gave its workflow means nothing to this
   * adapter. So it is not handed over.
   */
  private String workflowIdStartedBy(
      final MigratableProcessService<A> adapter,
      final Object workflowAggregateId) {

    final var started = deliveryRecords.workflowStartRowOf(workflowAggregateId);
    return (started != null) && adapter.getAdapterId().equals(started.adapterId())
        ? started.workflowId()
        : null;

  }

  /**
   * The same request, with the sink into which phase two of a START says the id of the
   * created workflow. Only a start gets one. Every other operation has nothing to report, and
   * a sink which is never called would only invite an adapter to call it.
   */
  private PhaseTwoRequest<A> phaseTwoRequest(
      final Object workflowAggregateId,
      final Map<String, String> args,
      final io.vanillabp.integration.adapter.spi.workflowstart.WorkflowStartReport startReport) {

    return new PhaseTwoRequest<>(
        workflowModuleId, bpmnProcessId, aggregatePersistenceSupport, workflowAggregateId, args, startReport);

  }

  private static IllegalArgumentException notAProcessServiceOperation(
      final PhaseOperation operation) {

    return new IllegalArgumentException(
        """
            The operation '%s' elects no BPMS (%s): it is dispatched by the extension which \
            contributed it, not through a process service. Register it with a \
            PhaseOperationDispatch of your own instead of routing it here."""
            .formatted(operation.name(), operation.election()));

  }

  /**
   * What ONE adapter does for ONE operation. It is answered from the map which the adapter
   * contributed, and that map is read once per adapter. A handler is a helper of the
   * adapter, not an object per call.
   */
  private PhaseOperationHandler<A> handlerOf(
      final MigratableProcessService<A> adapter,
      final PhaseOperation operation,
      final Map<String, String> args) {

    final var handler = phaseOperationsOf(adapter)
        .get(operation);
    if (handler == null) {
      throw new PhaseOperationNotSupported(
          adapter.getAdapterId(), operation, workflowModuleId, bpmnProcessId, args);
    }
    return handler;

  }

  /**
   * The handlers of one adapter, by operation. They are cached per adapter id. The adapters
   * of a process service are fixed, and an adapter is free to build its map anew.
   */
  private Map<PhaseOperation, PhaseOperationHandler<A>> phaseOperationsOf(
      final MigratableProcessService<A> adapter) {

    return phaseOperations
        .computeIfAbsent(adapter.getAdapterId(), adapterId -> adapter.phaseOperations());

  }

  /**
   * The handlers of every adapter of this process service, by adapter id.
   */
  private final Map<String, Map<PhaseOperation, PhaseOperationHandler<A>>> phaseOperations = new ConcurrentHashMap<>();

  /**
   * Refuses AT STARTUP an adapter which cannot serve an operation that every adapter has to
   * serve.
   * <p>
   * An adapter contributes a handler per operation. The map may miss one for two reasons.
   * Either the BPMS has nothing like the operation. That is fine for an operation which says
   * so ({@link PhaseOperation#requiredOfEveryAdapter()}). Or the adapter was written against
   * an older SPI and never learned about it. The second case would show as a workflow which
   * stands still, hours after the application booted. That is why the boot asks instead.
   * <p>
   * The map is the whole question. Asking the adapter's class whether it implements something
   * would mean reflection. And reflection lies in a native image: a method which nobody
   * registered looks like a method which nobody wrote. So every adapter of a native
   * application would be refused.
   * <p>
   * An adapter which cannot serve an operation is reported, not thrown. The reason is
   * collected with the others and thrown once, at the end of the start.
   */
  public void validateAdapterOperationsAtStartup() {

    Stream
        .concat(adapterProcessServices.stream(), deploymentAdapterProcessServices.stream())
        .distinct()
        .forEach(this::validateOperationsOf);

  }

  private void validateOperationsOf(
      final MigratableProcessService<A> adapter) {

    final var missing = PhaseOperation.CORE_OPERATIONS
        .stream()
        .filter(PhaseOperation::requiredOfEveryAdapter)
        .filter(operation -> !phaseOperationsOf(adapter).containsKey(operation))
        .map(PhaseOperation::name)
        .toList();
    if (missing.isEmpty()) {
      return;
    }
    findings
        .refuse(
            io.vanillabp.integration.spi.startup.StartupTopic.PARTS_AND_VERSIONS,
            "process '%s' of workflow module '%s', adapter '%s'"
                .formatted(bpmnProcessId, workflowModuleId, adapter.getAdapterId()),
            """
                The VanillaBP adapter '%s' cannot serve the operations %s of BPMN process '%s' of \
                workflow module '%s', although every adapter has to: its '%s' contributes no \
                handler for them. Add a PhaseOperationHandler per missing operation - see the \
                javadoc of io.vanillabp.integration.adapter.spi.PhaseOperationHandler - or remove \
                the adapter from the prioritized adapters of this workflow module."""
                .formatted(
                    adapter.getAdapterId(),
                    missing,
                    bpmnProcessId,
                    workflowModuleId,
                    adapter.getClass().getSimpleName()));

  }

  /**
   * The BPMN processes which this process service serves, the primary one first.
   * <p>
   * A {@code @WorkflowService} declares one primary process, and may declare
   * {@code secondaryBpmnProcesses}. All of them run on this aggregate. So an instance of any
   * of them is a valid answer to an awareness probe. The platform integration knows the full
   * list when it registers the process service, and sets it here. Where it is not set, as in
   * a test which builds this service directly, the primary process is the scope. That is the
   * narrowest honest answer.
   */
  private List<String> servedBpmnProcessIds;

  /**
   * Tells this process service which BPMN processes it serves. The platform integration calls
   * it while the beans are built, because only the platform sees every workflow service of the
   * aggregate at once. It also decides under which ids a delivery record and an election hint
   * are looked for. So the three lists can never drift apart.
   *
   * @param servedBpmnProcessIds The plain BPMN process ids of this aggregate's workflow
   *          services, the primary one first
   */
  public void setServedBpmnProcessIds(
      final List<String> servedBpmnProcessIds) {

    this.servedBpmnProcessIds = (servedBpmnProcessIds == null) || servedBpmnProcessIds.isEmpty()
        ? null
        : List.copyOf(servedBpmnProcessIds);

    // a delivery record and an election hint are looked for under the same list. Both are
    // written by the instance of the process which was running, and read by the instance
    // which the application calls
    final var idsToReadUnder = bpmnProcessIdsToReadUnder();
    deliveryRecords.setBpmnProcessIdsToReadUnder(idsToReadUnder);
    workflowLocator.setBpmnProcessIdsToReadUnder(idsToReadUnder);

  }

  /**
   * The BPMN process ids under which something written down about a workflow of this
   * aggregate may be, THIS instance's own id first.
   * <p>
   * A delivery record and an election hint carry the id of the process which was running when
   * VanillaBP learned what they say. That is the process which delivered the task, not the one
   * which the application addresses. An application always calls its operations on the
   * primary process service. But a task of a secondary process is delivered to the instance
   * of the secondary id. All those processes run on one workflow aggregate. So what one of
   * them wrote down is a statement about the same workflow. The own id goes first, because
   * the answer is usually there.
   * <p>
   * The ids which a rename left behind are part of it as well, because they are declared and
   * so served. A task which an application still completes after the rename is exactly the
   * one whose record is under the old id.
   *
   * @return The ids to read under, never empty
   */
  private List<String> bpmnProcessIdsToReadUnder() {

    if (servedBpmnProcessIds == null) {
      return List.of(bpmnProcessId);
    }
    final var idsToReadUnder = new ArrayList<String>(servedBpmnProcessIds.size() + 1);
    idsToReadUnder.add(bpmnProcessId);
    servedBpmnProcessIds
        .stream()
        .filter(servedId -> !servedId.equals(bpmnProcessId))
        .forEach(idsToReadUnder::add);
    return List.copyOf(idsToReadUnder);

  }

  /**
   * What an awareness probe is asked about: this workflow module, and the processes which
   * this service serves. It is built per call and not cached, because the platform sets the
   * process ids after construction.
   *
   * @return The scope handed to every probe
   */
  private WorkflowScope workflowScope() {

    return servedBpmnProcessIds == null
        ? WorkflowScope.of(workflowModuleId, bpmnProcessId)
        : new WorkflowScope(workflowModuleId, servedBpmnProcessIds);

  }

  /**
   * The viewer and history API: returns the process definitions which the workflow of the
   * given aggregate uses. It only reads, so the aggregate is NOT saved (unlike every operation
   * which moves a workflow forward). The BPMS which holds the workflow is elected by probing
   * {@code awarenessOfWorkflow}, like message correlation does. But a COMPLETED workflow is a
   * perfectly valid subject here, because viewers show ended workflows.
   * <p>
   * The definition ids of the adapter are put into a namespace with the id of the answering
   * adapter (see {@link ProcessDefinitionIds}). So {@link #getBpmnXml(String)}, which has no
   * aggregate to elect by, can still resolve them.
   *
   * @param workflowAggregate The workflow aggregate
   * @param historyContext <code>null</code> for the primary process, or a secondary history
   *        context of a call activity
   * @return The process definitions
   */
  public List<ProcessDefinition> getProcessDefinitions(
      final A workflowAggregate,
      final String historyContext) {

    try (var ignored = LogContext
        .openInside(
            LogContext.ACTION_READ_WORKFLOW,
            workflowModuleId,
            bpmnProcessId,
            idOfTheAggregateIfItHasOne(workflowAggregate))) {
      DebugTrail.step(CoreStep.CALLED_BY_APPLICATION, "reading the process definitions");
      return workflowViewer.getProcessDefinitions(workflowAggregate, historyContext);
    }

  }

  /**
   * The viewer and history API: returns the BPMN XML of a process definition which
   * {@link #getProcessDefinitions(Object, String)} reported before. The composite definition
   * id names the adapter which can resolve it, because there is no aggregate to elect by.
   *
   * @param processDefinitionId The composite process definition id
   * @return The BPMN XML
   */
  public InputStream getBpmnXml(
      final String processDefinitionId) {

    try (var ignored = LogContext
        .openInside(LogContext.ACTION_READ_WORKFLOW, workflowModuleId, bpmnProcessId, null)) {
      DebugTrail.step(CoreStep.CALLED_BY_APPLICATION, "reading the BPMN model '{}'", processDefinitionId);
      return workflowViewer.getBpmnXml(processDefinitionId);
    }

  }

  /**
   * The viewer and history API: returns the execution history of the workflow of the given
   * aggregate. Election and read-only behavior are the same as in
   * {@link #getProcessDefinitions(Object, String)}.
   *
   * @param workflowAggregate The workflow aggregate
   * @param historyContext <code>null</code> for the primary process, or a secondary history
   *        context of a call activity
   * @return The workflow history
   */
  public WorkflowHistory getWorkflowHistory(
      final A workflowAggregate,
      final String historyContext) {

    try (var ignored = LogContext
        .openInside(
            LogContext.ACTION_READ_WORKFLOW,
            workflowModuleId,
            bpmnProcessId,
            idOfTheAggregateIfItHasOne(workflowAggregate))) {
      DebugTrail.step(CoreStep.CALLED_BY_APPLICATION, "reading the workflow history");
      return workflowViewer.getWorkflowHistory(workflowAggregate, historyContext);
    }

  }

  /**
   * The tail of a "no BPMS knows this workflow" message: the causes which really apply.
   * <p>
   * A BPMS which answers from an eventually consistent read model gets two more, and both are
   * about the same window. VanillaBP does not wait that window out here. Phase one asks once
   * and never sleeps (decision 5 in the repository's DECISIONS.md). And it only knows that
   * the workflow is worth waiting for where something told it so: it started the workflow
   * itself, or a delivery for it arrived. On a cluster that knowledge stays on the node where
   * it happened, unless the application shares its {@code WorkflowAdapterCache}. That is the
   * difference between "retry in a second" and "this fails on two nodes out of three".
   *
   * @return The cause list, ending in a full stop
   */
  private String likelyCausesOfUnknownWorkflow() {

    final var eventuallyConsistent = adapterProcessServices
        .stream()
        .anyMatch(adapter -> {
          // no workflow to ask about. This message is written where nobody knows one
          final var delay = adapter.workflowVisibilityDelay(null);
          return (delay != null) && delay.isWaiting();
        });
    return eventuallyConsistent
        ? "the workflow was never started, was started through another system, already ended long "
            + "ago, or was started so recently that the BPMS has not made it searchable yet - and "
            + "if another node of this application started it, only a WorkflowAdapterCache shared "
            + "between the nodes tells this node to expect it. Retrying the business operation is "
            + "what the last two causes need."
        : "the workflow was never started, was started through another system, or already ended "
            + "long ago.";

  }

  /**
   * Says that an operation which the application asked for will not happen. The store found
   * an identical one still waiting for its dispatch, and discarded this one.
   * <p>
   * The message names both causes, because nothing can tell them apart here. A repeated
   * dispatch of a call which was recorded already loses nothing. But a second, valid
   * operation with the same key loses everything, and the workflow waits for something which
   * will never arrive.
   * <p>
   * What the message asks for depends on what the running activation is, because that
   * decides which repetitions are told apart already. Inside a call of an adapter which names
   * its activations, multi-instance siblings have different keys. Only a caller which repeats
   * itself WITHIN one activation can collide (see decision 23 in the repository's
   * DECISIONS.md). Outside an activation, for example in a REST endpoint or with an adapter
   * which reports no activation, the correlation id is still the only thing left to vary.
   * <p>
   * It is counted as well as logged, because only somebody who is already looking finds a
   * line in a log. The counter carries the operation. So a discarded correlation and a
   * discarded start can be alarmed on separately.
   *
   * @param operation The operation which was dropped
   * @param subject What was dropped, named so that the caller would recognise it
   */
  private void reportDiscardedSchedule(
      final PhaseOperation operation,
      final String subject) {

    metrics.outboxScheduleDiscarded(operation.name());

    final var activation = RunningActivation.current();
    if (activation == null) {
      log.warn(
          """
              An operation of the same idempotency key is still waiting for its dispatch, so {} was \
              NOT planned! Either this is a redelivery of a call VanillaBP recorded before - then \
              nothing is lost - or it is a second, legitimate operation which lost against the first \
              one, and the BPMS will never see it. Nothing here can tell the two apart. This \
              operation was planned outside any activation of the BPMS - from a REST endpoint, or \
              through an adapter which does not name its activations - so a repeating scope has to \
              vary the correlation id per round or element, and a caller which repeats itself has to \
              keep an idempotency of its own.""",
          subject);
      return;
    }
    log.warn(
        """
            An operation of the same idempotency key is still waiting for its dispatch, so {} was \
            NOT planned! Either this is a redelivery of a call VanillaBP recorded before - then \
            nothing is lost - or it is a second, legitimate operation which lost against the first \
            one, and the BPMS will never see it. Nothing here can tell the two apart. The key names \
            activation '{}', so this is NOT a multi-instance sibling of another one: siblings carry \
            different activations. What collides here is one activation asking twice, which needs an \
            idempotency of its own or a correlation id which varies per round.""",
        subject,
        activation);

  }

  /**
   * Runs a phase-two operation, and lets the adapter classify a failure. The outbox repeats
   * what may succeed on the next attempt. A concurrency conflict is the case this exists for.
   * A failure which repeating cannot fix blocks the entry right away. A conflict which the
   * adapter calls a collision is marked, so the router repeats it at once instead of
   * leaving it to the backoff of the outbox. A refusal of a busy BPMS is marked as well, so
   * the store plans it again without counting an attempt. A start which the core itself refused
   * is permanent, and the adapter is not asked about it.
   *
   * @param adapter The adapter executing the operation
   * @param operationDescription What was attempted, for the message
   * @param operation The phase-two call
   */
  private void runPhaseTwo(
      final MigratableProcessService<A> adapter,
      final String operationDescription,
      final Runnable operation) {

    LogContext.add(LogContext.ADAPTER, adapter.getAdapterId());
    DebugTrail.step(CoreStep.HANDED_TO_ADAPTER, "the adapter calls its BPMS");
    try {
      operation.run();
      DebugTrail.step(CoreStep.ADAPTER_RETURNED, "the adapter is done");
    } catch (final RuntimeException e) {
      if (io.vanillabp.integration.adapter.migration.workflowstart.RefusedStart.isTheCauseOf(e)) {
        throw new PhaseTwoPermanentFailure(
            """
                Phase two of %s failed at adapter '%s', because VanillaBP itself refused to start a \
                workflow in it. Repeating it cannot help, so the outbox entry is blocked after this \
                attempt. Look at the cause, change the model or the application as it says, and then \
                plan the entry again or remove it."""
                .formatted(operationDescription, adapter.getAdapterId()), e);
      }
      if (adapter.isPhaseTwoFailureRepeatable(e)) {
        throw markedWithItsKind(adapter, operationDescription, e);
      }
      throw new PhaseTwoPermanentFailure(
          """
              Phase two of %s failed, and adapter '%s' says that repeating it cannot help. The \
              outbox entry is blocked instead of being retried - look at the cause, fix what it \
              names, and remove the entry."""
              .formatted(operationDescription, adapter.getAdapterId()), e);
    }

  }

  /**
   * Marks a repeatable failure with the kind the adapter gives it. The router reads a
   * {@link PhaseTwoCollision}, the stores read a {@link PhaseTwoBpmsBusy}. Any other failure
   * stays what the adapter threw, so a store sees it as it always did.
   *
   * @param adapter The adapter which executed the operation
   * @param operationDescription What was attempted, for the message
   * @param failure What the adapter threw
   * @return The failure to throw
   */
  private RuntimeException markedWithItsKind(
      final MigratableProcessService<A> adapter,
      final String operationDescription,
      final RuntimeException failure) {

    final var kind = adapter.kindOfPhaseTwoFailure(failure);
    if (kind == PhaseTwoFailureKind.COLLISION) {
      return new PhaseTwoCollision(
          "Phase two of %s lost a race against another change of the same workflow at adapter '%s'"
              .formatted(operationDescription, adapter.getAdapterId()), failure);
    }
    if (kind == PhaseTwoFailureKind.BUSY) {
      // the store writes this message into its WARN line. It names the adapter, because an
      // entry of most operations does not know it, and it keeps the answer of the BPMS
      return new PhaseTwoBpmsBusy(
          "Phase two of %s was refused by adapter '%s', because its BPMS reports backpressure: %s"
              .formatted(operationDescription, adapter.getAdapterId(), failure.getMessage()), failure);
    }
    return failure;

  }


  /**
   * Collects what a process service is built from, and refuses an incomplete set.
   * <p>
   * Three of them are mandatory, because without them a service cannot do anything for which
   * an application would call it. Those are the configuration from which it reads its
   * adapters, the persistence of its workflow aggregate, and the adapters themselves. The
   * platform integrations hand over the rest, and tests which do not need them leave them
   * out: an adapter cache (without one, elections probe every time), a store for the delivery
   * records (without one, deliveries are not deduplicated), a transaction runner resolver (the
   * runner which the caller passes is used), and the outbox resolver.
   * {@link MigrationProcessService#validatePhaseTwoOutboxAtStartup()} reports when that is
   * missing.
   *
   * @param <A> The workflow aggregate
   */
  public static final class Builder<A> {

    private final String workflowModuleId;

    private final String bpmnProcessId;

    private final Class<A> workflowAggregateClass;

    private MigrationAdapterProperties properties;

    private AggregatePersistenceAware<A> aggregatePersistence;

    private List<MigratableProcessService<A>> processServices;

    private PhaseTwoOutboxResolver phaseTwoOutboxResolver;

    private WorkflowAdapterCache workflowAdapterCache;

    private TaskDeliveryLogResolver taskDeliveryLogResolver;

    private TransactionRunnerResolver transactionRunnerResolver;

    private Builder(
        final String workflowModuleId,
        final String bpmnProcessId,
        final Class<A> workflowAggregateClass) {

      this.workflowModuleId = workflowModuleId;
      this.bpmnProcessId = bpmnProcessId;
      this.workflowAggregateClass = workflowAggregateClass;

    }

    /**
     * Mandatory. Everything by which an adapter is chosen and configured is read from here. So
     * a service without it cannot answer a single call.
     *
     * @param properties The bound <code>vanillabp.*</code> tree
     * @return This builder
     */
    public Builder<A> properties(
        final MigrationAdapterProperties properties) {

      this.properties = properties;
      return this;

    }

    /**
     * Mandatory. The id of an aggregate and its type also come from here. The outbox stores
     * them, and the election is keyed by them.
     *
     * @param aggregatePersistence How the workflow aggregate is loaded and saved
     * @return This builder
     */
    public Builder<A> aggregatePersistence(
        final AggregatePersistenceAware<A> aggregatePersistence) {

      this.aggregatePersistence = aggregatePersistence;
      return this;

    }

    /**
     * Mandatory. The whole list is handed over, and the prioritized ones are picked from it
     * while the service is built. So a configured adapter id which no adapter serves ends the
     * boot with a message that names it. Otherwise workflows would silently start in the wrong
     * BPMS.
     *
     * @param processServices The process service of every adapter of this application. The
     *          prioritized ones of this BPMN process have to be among them
     * @return This builder
     */
    public Builder<A> processServices(
        final List<MigratableProcessService<A>> processServices) {

      this.processServices = processServices;
      return this;

    }

    /**
     * A test which plans no operation leaves it out. In an application it is always there.
     * Phase two of every outbound operation is dispatched through the outbox (see decision 2
     * in the repository's DECISIONS.md), and a missing one is reported while the application
     * starts.
     *
     * @param phaseTwoOutboxResolver Resolves the outbox in which phase two of every outbound
     *          operation is planned
     * @return This builder
     */
    public Builder<A> phaseTwoOutboxResolver(
        final PhaseTwoOutboxResolver phaseTwoOutboxResolver) {

      this.phaseTwoOutboxResolver = phaseTwoOutboxResolver;
      return this;

    }

    /**
     * Optional, and only ever an accelerator. What the cache holds is a hint. So an
     * application without one gets the same answers, and pays more probes for them (see
     * decision 5 in the repository's DECISIONS.md).
     *
     * @param workflowAdapterCache Where an elected adapter is remembered. Without one every
     *          election probes
     * @return This builder
     */
    public Builder<A> workflowAdapterCache(
        final WorkflowAdapterCache workflowAdapterCache) {

      this.workflowAdapterCache = workflowAdapterCache;
      return this;

    }

    /**
     * Optional. A record answers a repeated delivery without running the
     * <code>&#64;WorkflowTask</code> method a second time (see decision 6 in the repository's
     * DECISIONS.md). Without a store that method does run again, and the guards in the
     * handlers cover the case, as they did before the records existed.
     *
     * @param taskDeliveryLogResolver Resolves the store of the delivery records. Without one
     *          deliveries are not deduplicated
     * @return This builder
     */
    public Builder<A> taskDeliveryLogResolver(
        final TaskDeliveryLogResolver taskDeliveryLogResolver) {

      this.taskDeliveryLogResolver = taskDeliveryLogResolver;
      return this;

    }

    /**
     * Optional. It lets an aggregate of its own kind be written in a transaction of its own
     * kind (see decision 11 in the repository's DECISIONS.md).
     *
     * @param transactionRunnerResolver Resolves the transaction in which the work on this
     *          aggregate runs. Without one the runner which the caller passes is used
     * @return This builder
     */
    public Builder<A> transactionRunnerResolver(
        final TransactionRunnerResolver transactionRunnerResolver) {

      this.transactionRunnerResolver = transactionRunnerResolver;
      return this;

    }

    /**
     * Builds the process service, or says what is missing. The check happens here and not at
     * the first call. So a wiring defect ends the boot, and not a business transaction.
     *
     * @return The process service
     * @throws IllegalStateException If something mandatory is missing. The message names the
     *           BPMN process and every missing part
     */
    public MigrationProcessService<A> build() {

      final var missing = new ArrayList<String>();
      if (properties == null) {
        missing.add("'properties'");
      }
      if (aggregatePersistence == null) {
        missing.add("'aggregatePersistence'");
      }
      if (processServices == null) {
        missing.add("'processServices'");
      }
      if (!missing.isEmpty()) {
        throw new IllegalStateException(
            ("The process service of BPMN process '%s' (workflow module '%s') cannot be built: %s "
                + "%s missing. Every application needs these, so this is a defect of the code "
                + "registering the process service and not something an application can configure "
                + "away.")
                .formatted(
                    bpmnProcessId,
                    workflowModuleId,
                    String.join(", ", missing),
                    missing.size() == 1
                        ? "is"
                        : "are"));
      }

      return new MigrationProcessService<>(this);

    }

  }

}
