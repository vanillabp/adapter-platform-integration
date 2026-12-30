package io.vanillabp.integration.adapter.migration.processservice;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import io.vanillabp.integration.adapter.migration.observability.CoreStep;
import io.vanillabp.integration.spi.Election;
import io.vanillabp.integration.spi.PhaseOperation;
import io.vanillabp.integration.spi.PhaseOperationDispatch;
import io.vanillabp.integration.spi.PhaseOperationRegistry;
import io.vanillabp.integration.spi.PhaseTwoCall;
import io.vanillabp.integration.spi.PhaseTwoOutbox;
import io.vanillabp.integration.spi.TransactionRunner;
import io.vanillabp.integration.spi.observability.DebugTrail;
import io.vanillabp.integration.spi.observability.LogContext;
import lombok.extern.slf4j.Slf4j;

/**
 * The router, owned by the core, which hands {@link PhaseTwoCall}s planned in the
 * {@link PhaseTwoOutbox} to the {@link MigrationProcessService} of their workflow module and
 * BPMN process:
 *
 * <pre>
 * PhaseTwoOutbox (store)
 *     --&gt; PhaseTwoRouter.dispatch(call)
 *         --&gt; MigrationProcessService (adapter selection)
 *             --&gt; MigratableProcessService (BPMS adapter)
 * </pre>
 *
 * The platform integration registers every process-service bean when the beans are created.
 * The process service itself converts the serialized (String) workflow-aggregate ID of an
 * outbox entry back into the aggregate's ID type
 * ({@link MigrationProcessService#convertAggregateId}). The ID type comes from the
 * persistence support of the aggregate. So the conversion happens exactly once, here.
 * <p>
 * WHICH operations exist is not hard-coded here. The router owns a
 * {@link PhaseOperationRegistry}, and registers the dispatch of VanillaBP's core operations
 * in it while it is built. An extension registers its own operations in the same registry
 * (see {@link #getOperations()}). It receives their calls in its own
 * {@link io.vanillabp.integration.spi.PhaseOperationDispatch}. The routing to process
 * services below applies to core operations only.
 * <p>
 * Decision 2 in the repository's DECISIONS.md says why anything reaches this router at all,
 * instead of running in the caller's transaction. Decision 11 says why every dispatch is
 * wrapped in the transaction runner of ITS aggregate.
 */
// see decision 1 in the repository's DECISIONS.md
@SuppressWarnings("LombokGetterMayBeUsed")
@Slf4j
public final class PhaseTwoRouter {

  private record RegistrationKey(
                                 String workflowModuleId,
                                 String bpmnProcessId) {
  }

  /**
   * The pauses before each repetition of a dispatch which lost a race against another change
   * of the same workflow. Together, with the jitter, they last between 0.75 and 2.25 seconds.
   * A race on Camunda 7 is over in milliseconds. A conflict which lasts longer than that is
   * no race any more, and the backoff of the outbox is the better answer to it.
   */
  public static final java.util.List<java.time.Duration> PAUSES_BEFORE_REPEATING_A_COLLISION = java.util.List
      .of(
          java.time.Duration.ofMillis(100),
          java.time.Duration.ofMillis(200),
          java.time.Duration.ofMillis(400),
          java.time.Duration.ofMillis(800));

  private final Map<RegistrationKey, MigrationProcessService<?>> registrations = new ConcurrentHashMap<>();

  private final PhaseOperationRegistry operations;

  /**
   * Provides the transaction in which the dispatch runs, and whatever else the platform
   * needs, for example an active CDI request context on Quarkus. It is <code>null</code> where
   * the platform hands the router none. Spring Boot hands none. There a dispatch runs in the
   * runner of its own aggregate, which {@link #runnerFor(PhaseTwoCall)} asks the process
   * service for.
   */
  private final TransactionRunner transactionRunner;

  /**
   * What the application counts about its outbox. The platform integration hands it in. It
   * is {@link io.vanillabp.integration.adapter.migration.observability.VanillaBpMetrics#NONE}
   * for an application without a metrics backend.
   */
  private volatile io.vanillabp.integration.adapter.migration.observability.VanillaBpMetrics metrics = io.vanillabp.integration.adapter.migration.observability.VanillaBpMetrics.NONE;

  /**
   * Hands the router what to count into. The platform integration calls it right after the
   * router was built, because the metrics are a bean of their own and may be missing
   * altogether. A missing one is not an error. It becomes
   * {@link io.vanillabp.integration.adapter.migration.observability.VanillaBpMetrics#NONE}. So
   * a dispatch never has to ask whether anybody counts.
   *
   * @param metrics What to count dispatches into, never <code>null</code>
   */
  public void setMetrics(
      final io.vanillabp.integration.adapter.migration.observability.VanillaBpMetrics metrics) {

    this.metrics = metrics == null
        ? io.vanillabp.integration.adapter.migration.observability.VanillaBpMetrics.NONE
        : metrics;

  }

  /**
   * Builds a router with a registry of its own and no transaction runner of its own. A
   * dispatch then runs in the transaction which the process service of the call resolves for
   * its aggregate (see decision 11 in the repository's DECISIONS.md). An entry which routes
   * to no process service runs without one.
   */
  public PhaseTwoRouter() {

    this(new PhaseOperationRegistry(), null);

  }

  /**
   * Builds a router on a registry which somebody else owns. So the operations which an
   * extension registered and the core's own operations end up in one place.
   *
   * @param operations The registry to register the core operations in and to
   *        resolve dispatched operations from
   */
  public PhaseTwoRouter(
      final PhaseOperationRegistry operations) {

    this(operations, null);

  }

  /**
   * Builds a router with the platform's transaction runner. It is the fallback. A dispatch
   * whose aggregate resolves a runner of its own uses that one instead.
   *
   * @param transactionRunner Provides the transaction in which the dispatch runs, see
   *        {@link #transactionRunner}
   */
  public PhaseTwoRouter(
      final TransactionRunner transactionRunner) {

    this(new PhaseOperationRegistry(), transactionRunner);

  }

  /**
   * Builds a router on a given registry, with a given transaction runner. The other three
   * constructors end up here. This is where the core operations are registered. So an
   * extension which registers its own operations later always finds the core ones
   * already there.
   *
   * @param operations The registry to register the core operations in and to
   *        resolve dispatched operations from
   * @param transactionRunner Provides the transaction in which the dispatch runs, see
   *        {@link #transactionRunner}
   */
  public PhaseTwoRouter(
      final PhaseOperationRegistry operations,
      final TransactionRunner transactionRunner) {

    this.operations = operations;
    this.transactionRunner = transactionRunner;
    registerCoreOperations();

  }

  /**
   * The registry of phase-two operations. Extensions register their own operations here (the
   * platform integrations offer it as a bean).
   *
   * @return The operation registry used by this router
   */
  public PhaseOperationRegistry getOperations() {

    return operations;

  }

  /**
   * Registers the process service of a workflow module and BPMN process as a target of the
   * dispatch. The platform integration calls it when the beans are created.
   *
   * @param processService The process service to route calls to
   */
  public void register(
      final MigrationProcessService<?> processService) {

    registrations.put(
        new RegistrationKey(
            processService.getWorkflowModuleId(), processService.getBpmnProcessId()),
        processService);

  }

  /**
   * The names of the operations which start a workflow. Only their dispatch may meet the end of the
   * workflow it is starting.
   */
  private final java.util.Set<String> operationsWhichStartAWorkflow = ConcurrentHashMap.newKeySet();

  /**
   * Whether the application is up: its workflows are processed, and nobody has begun to stop it.
   */
  private volatile boolean applicationRuns = false;

  /**
   * The platform integration says here that the application is up, or that it begins to stop.
   *
   * @param runs <code>true</code> once the workflow processing of every workflow module started,
   *          <code>false</code> before it is stopped
   */
  public void setApplicationRuns(
      final boolean runs) {

    applicationRuns = runs;

  }

  /**
   * Whether what is registered here is complete. While the application starts or stops, a process
   * or an adapter may be missing which belongs to the application. So nobody may conclude from
   * its absence that it is gone.
   *
   * @return Whether the application is up
   */
  public boolean isApplicationRunning() {

    return applicationRuns;

  }

  /**
   * The process service of a BPMN process of a workflow module. A caller outside the
   * dispatch needs this when it has a workflow module and a BPMN process and nothing else.
   * The router is the one place where all of them are collected.
   *
   * @param workflowModuleId The workflow module ID
   * @param bpmnProcessId The BPMN process ID
   * @return The process service, or <code>null</code> if this application serves no such
   *         BPMN process
   */
  public MigrationProcessService<?> processServiceOf(
      final String workflowModuleId,
      final String bpmnProcessId) {

    return registrations.get(new RegistrationKey(workflowModuleId, bpmnProcessId));

  }

  /**
   * The workflow modules and BPMN processes which this application serves, for guiding
   * messages which name what a caller could have meant.
   *
   * @return One <code>&lt;module&gt;/&lt;process&gt;</code> per registration, sorted
   */
  public java.util.List<String> registeredWorkflows() {

    return registrations
        .keySet()
        .stream()
        .map(key -> "%s/%s".formatted(key.workflowModuleId(), key.bpmnProcessId()))
        .sorted()
        .toList();

  }

  /**
   * Dispatches the given phase-two call to the process service registered for its workflow
   * module and BPMN process.
   *
   * @param call The phase-two call to dispatch
   * @throws IllegalStateException If no process service is registered for the call's
   *         workflow module and BPMN process (for example because the BPMN process is no
   *         longer part of this application). The outbox entry stays visible in the outbox
   *         store for operations
   */
  public void dispatch(
      final PhaseTwoCall call) {

    dispatch(call, false);

  }

  /**
   * Dispatches the given phase-two call to the process service registered for its workflow
   * module and BPMN process.
   *
   * @param call The phase-two call to dispatch
   * @param previouslyAttempted Whether the outbox entry was dispatched before (a recovered or
   *        retried entry). START operations then run the re-dispatch mitigation: they probe
   *        the workflow awareness of the recorded adapter first. A workflow which is known
   *        there already consumes the entry without a second start. Stores which cannot tell
   *        pass <code>false</code>. The mitigation is best effort, and the remaining
   *        at-least-once window is accepted.
   * @throws IllegalStateException If no process service is registered for the call's
   *         workflow module and BPMN process (for example because the BPMN process is no
   *         longer part of this application). The outbox entry stays visible in the outbox
   *         store for operations
   */
  public void dispatch(
      final PhaseTwoCall call,
      final boolean previouslyAttempted) {

    final var dispatch = operations
        .dispatchFor(call.operation())
        .orElseThrow(() -> new IllegalStateException(
            """
                Cannot dispatch outbox entry (operation '%s', aggregate ID '%s'): no phase-two \
                operation of that name is registered! Registered operations: %s. Either the entry was \
                written by a newer version of your software, or the extension contributing the \
                operation is no longer part of this application - the entry stays in the outbox store \
                for operations until the operation is available again or the entry is removed."""
                .formatted(
                    call.operation(),
                    call.workflowAggregateId(),
                    String.join(", ", operations.registeredNames()))));

    // phase two runs on the own thread of the outbox dispatcher, and calls back into the
    // application (the aggregate has to be loaded to build what the BPMS is told). Whatever
    // that needs, a transaction or an active CDI request context, VanillaBP provides here,
    // once for every outbox implementation, and not in each of them. The aggregate of the
    // entry decides which transaction it is. An application which stores this aggregate in a
    // system of its own gets its own runner here as well. An entry of an extension, which
    // routes to no process service, gets the platform's runner
    final var runner = runnerFor(call);
    metrics.outboxDispatchStarted(call.operation(), previouslyAttempted);
    // whatever the dispatch logs (and a broken BPMS connection logs a lot) names the
    // workflow it belongs to, exactly like a task delivery does
    try (var ignored = LogContext
        .open(
            call.operation(),
            call.workflowModuleId(),
            call.bpmnProcessId(),
            call.workflowAggregateId())
        .with(LogContext.ADAPTER, call.adapterId())
        .with(LogContext.TASK_ID, call.args().get(PhaseTwoCall.ARG_TASK_ID))) {
      final var activationId = call.args().get(PhaseTwoCall.ARG_ACTIVATION_ID);
      DebugTrail
          .step(
              CoreStep.DISPATCHED_FROM_OUTBOX,
              "{}{}",
              previouslyAttempted
                  ? "an attempt before this one did not finish"
                  : "the first attempt",
              activationId == null
                  ? ""
                  : ", planned by activation '%s'".formatted(activationId));
      try {
        dispatchRepeatingACollision(dispatch, call, previouslyAttempted, runner);
        theDispatchIsOver(call, true);
      } catch (final RuntimeException e) {
        theDispatchIsOver(call, false);
        // the class of the failure and not its message. A BPMS may repeat a value of the
        // application in its answer. The store logs the failure itself
        DebugTrail.step(CoreStep.DISPATCH_FAILED, "{}", e.getClass().getName());
        throw e;
      }
    } catch (final RuntimeException e) {
      metrics
          .outboxDispatchFailed(
              call.operation(),
              io.vanillabp.integration.spi.PhaseTwoPermanentFailure.isPermanent(e));
      throw e;
    }

  }

  /**
   * Dispatches the call, and repeats it a few times at once where it lost a race against
   * another change of the same workflow ({@link PhaseTwoCollision}). Such a race is over in
   * milliseconds. The backoff of the outbox starts at <code>vanillabp.outbox.attempt-frequency</code>,
   * thirty seconds by default, and a user waits for it. Every other failure goes to the store
   * at once, as before.
   * <p>
   * The repetitions happen here, and not in a store, for three reasons. Every store VanillaBP
   * ships dispatches through this method, so all of them behave the same. The store still holds
   * its lease on the entry, which its own renewal keeps alive, so no other node takes the entry
   * in between. And the repetitions use no attempt of the entry, because the store never hears
   * of them.
   * <p>
   * A repetition needs a transaction of its own, because the failed attempt rolled its
   * transaction back. This method can give it one only where it opened the transaction
   * itself. A store
   * which dispatches inside a transaction it opened itself gets the failure at once. Its
   * transaction is rollback-only now and can never commit what a repetition would do. See
   * decision 49 in the repository's DECISIONS.md. When the repetitions do not help, the store
   * gets the failure of the adapter, unwrapped, and counts it as an attempt. Why the pauses are
   * fixed and not configured is said in decision 143 in the repository's
   * DECISIONS.md.
   *
   * @param dispatch The dispatch of the call's operation
   * @param call The call to dispatch
   * @param previouslyAttempted Whether the outbox entry was dispatched before. A repetition
   *        passes the same value: the attempt before it left nothing behind
   * @param runner The runner which provides the transaction, or <code>null</code>
   */
  private void dispatchRepeatingACollision(
      final PhaseOperationDispatch dispatch,
      final PhaseTwoCall call,
      final boolean previouslyAttempted,
      final TransactionRunner runner) {

    final var eachAttemptGetsATransactionOfItsOwn = (runner == null) || !runner.isTransactionActive();
    var repetitions = 0;
    while (true) {
      try {
        dispatchOnce(dispatch, call, previouslyAttempted, runner);
        return;
      } catch (final RuntimeException e) {
        final var collision = PhaseTwoCollision.find(e);
        if (collision == null) {
          throw e;
        }
        if (!eachAttemptGetsATransactionOfItsOwn || (repetitions == PAUSES_BEFORE_REPEATING_A_COLLISION.size())) {
          throw collision.failureOfTheAdapter();
        }
        final var pause = withJitter(PAUSES_BEFORE_REPEATING_A_COLLISION.get(repetitions));
        repetitions += 1;
        log.debug("{} - repeating it in {} ms ({} of {})", collision.getMessage(), pause.toMillis(),
            repetitions, PAUSES_BEFORE_REPEATING_A_COLLISION.size());
        try {
          Thread.sleep(pause);
        } catch (final InterruptedException interrupted) {
          // the node is stopping. The store plans the entry again, as for any failure
          Thread.currentThread().interrupt();
          throw collision.failureOfTheAdapter();
        }
      }
    }

  }

  /**
   * Runs the dispatch once, in the transaction of the runner where there is one.
   */
  private static void dispatchOnce(
      final PhaseOperationDispatch dispatch,
      final PhaseTwoCall call,
      final boolean previouslyAttempted,
      final TransactionRunner runner) {

    if (runner == null) {
      dispatch.dispatch(call, previouslyAttempted);
      return;
    }
    runner.requireTransaction(() -> {
      dispatch.dispatch(call, previouslyAttempted);
      return null;
    });

  }

  /**
   * Spreads the pause between half and one and a half of its planned length. Two nodes which
   * lost against each other should not meet again at the same moment.
   */
  private static java.time.Duration withJitter(
      final java.time.Duration pause) {

    final var factor = 0.5 + java.util.concurrent.ThreadLocalRandom.current().nextDouble();
    return java.time.Duration.ofMillis(Math.round(pause.toMillis() * factor));

  }

  /**
   * Tells the process service that the dispatch of a start is over, see
   * {@link MigrationProcessService#theStartIsDispatched(String, boolean)}. Any other operation says
   * nothing there. It may be dispatched for the same aggregate while the start still runs, and then
   * it would end the wait of the start.
   */
  private void theDispatchIsOver(
      final PhaseTwoCall call,
      final boolean succeeded) {

    if (!operationsWhichStartAWorkflow.contains(call.operation())) {
      return;
    }
    final var processService = registrations
        .get(new RegistrationKey(call.workflowModuleId(), call.bpmnProcessId()));
    if (processService != null) {
      processService.theStartIsDispatched(call.workflowAggregateId(), succeeded);
    }

  }

  /**
   * The runner which provides the transaction of a dispatch: the one which serves the
   * aggregate of the call where a process service is registered for it, otherwise the
   * platform's.
   *
   * @param call The call about to be dispatched
   * @return The runner, or <code>null</code> where neither the platform nor the aggregate's
   *         process service offers one. Then the outbox dispatches inside a transaction which
   *         it opened itself
   */
  private TransactionRunner runnerFor(
      final PhaseTwoCall call) {

    final var processService = registrations
        .get(new RegistrationKey(call.workflowModuleId(), call.bpmnProcessId()));
    if (processService == null) {
      return transactionRunner;
    }
    final var resolved = processService.getTransactionRunner(transactionRunner);
    return resolved != null
        ? resolved
        : transactionRunner;

  }

  /**
   * Registers the dispatch of every operation which the core owns. Each of them routes to the
   * process service of the call's workflow module and BPMN process.
   */
  private void registerCoreOperations() {

    PhaseOperation.CORE_OPERATIONS
        .forEach(this::registerOperation);

  }

  /**
   * Registers an operation which the BPMS adapters execute, and not whoever contributed it.
   * The router resolves the process service of the call's workflow module and BPMN process,
   * converts the aggregate ID, and lets the process service run the operation's phase two
   * through the handler of the elected adapter.
   * <p>
   * The core registers its own operations this way while this router is built. An extension
   * may have an operation which addresses a workflow the way a core operation does. It says
   * so through its {@link PhaseOperation#election()}. Then it registers that operation here as
   * well, and contributes a handler per adapter, instead of registering a dispatch of its own
   * in {@link #getOperations()}.
   *
   * @param operation The operation to route to the process services
   */
  public void registerOperation(
      final PhaseOperation operation) {

    if (operation.election() == Election.STARTS_THE_WORKFLOW) {
      operationsWhichStartAWorkflow.add(operation.name());
    }
    final PhaseOperationDispatch dispatch = (
        call,
        previouslyAttempted) -> dispatchToProcessService(operation, call, previouslyAttempted);
    if (PhaseOperation.coreOperation(operation.name()).isPresent()) {
      operations.registerCoreOperation(operation, dispatch);
    } else {
      operations.register(operation, dispatch);
    }

  }

  /**
   * Resolves the process service of the call's workflow module and BPMN process, converts the
   * serialized aggregate ID, and lets the service execute phase two. This is the shared
   * dispatch of every operation which an adapter executes.
   *
   * @throws IllegalStateException If no process service is registered for the call's
   *         workflow module and BPMN process
   */
  private void dispatchToProcessService(
      final PhaseOperation operation,
      final PhaseTwoCall call,
      final boolean previouslyAttempted) {

    final var processService = registrations
        .get(new RegistrationKey(call.workflowModuleId(), call.bpmnProcessId()));
    if (processService == null) {
      throw new IllegalStateException(
          """
              Cannot dispatch outbox entry (%s): BPMN process '%s' of workflow module '%s' is not \
              (or no longer) part of this application! If the process was removed on purpose, \
              remove the entry from the outbox store - it stays visible there for operations."""
              .formatted(
                  operation.describe(call.args()),
                  call.bpmnProcessId(),
                  call.workflowModuleId()));
    }

    // an operation which is not about ONE workflow has no aggregate ID. There is nothing to
    // convert, and only the routing by module and process applies
    final var workflowAggregateId = call.workflowAggregateId() == null
        ? null
        : processService.convertAggregateId(call.workflowAggregateId());

    processService
        .executePhaseTwo(operation, workflowAggregateId, call.adapterId(), call.args(), previouslyAttempted);

  }

}
