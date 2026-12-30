package io.vanillabp.integration.spi.observability;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import org.slf4j.MDC;

import io.vanillabp.integration.spi.workflowtask.MultiInstanceIteration;

/**
 * The logging context which VanillaBP puts around everything it does for one workflow: a task
 * it delivers to application code, a call of the <code>ProcessService</code>, and the dispatch
 * of such a call to the BPMS. It says which action is running, in which BPMS, for which
 * workflow and which task. Every log line written meanwhile has these values, those of the
 * application included. So a log search can follow one workflow through a system, and the
 * application does not have to pass anything around.
 * <p>
 * The values are in the MDC (mapped diagnostic context) of SLF4J. The wiki lists the keys,
 * together with a log pattern to paste. The keys are the same on every BPMS, because the core
 * sets them. An adapter adds the ids which only it knows, see {@link #add(String, String)}.
 * <p>
 * There is no key for the business key of a workflow. VanillaBP writes the id of the workflow
 * aggregate there and refuses a workflow with another one. So {@link #WORKFLOW_AGGREGATE_ID} is
 * the business key.
 * <p>
 * <b>VanillaBP touches its own keys and nothing else.</b> A context remembers the previous
 * values of exactly these keys and restores them on {@link #close()}. The application may use
 * the thread for other things as well, for example a thread of a job executor or of a request.
 * Afterwards that thread looks the way it looked before. Use it as a resource:
 *
 * <pre>
 * try (var context = LogContext.open(action, workflowModuleId, bpmnProcessId, workflowAggregateId)
 *     .with(LogContext.ADAPTER, adapterId)) {
 *   ...
 * }
 * </pre>
 */
public final class LogContext implements AutoCloseable {

  /**
   * What is going on: the name of the operation for a call of the <code>ProcessService</code>
   * and its dispatch (<code>START_WORKFLOW</code>, <code>CORRELATE_MESSAGE</code>, ...), or one
   * of the <code>ACTION_</code> constants of this class.
   */
  public static final String ACTION = "vanillabp.action";

  /**
   * The id of the adapter, and so of the BPMS instance, which the work came from or goes to.
   */
  public static final String ADAPTER = "vanillabp.adapter";

  /**
   * The id of the workflow module which owns the BPMN process.
   */
  public static final String WORKFLOW_MODULE = "vanillabp.workflow.module";

  /**
   * The BPMN process id as the application wrote it, without any prefix which a
   * name-clash-avoidance mode adds.
   */
  public static final String BPMN_PROCESS = "vanillabp.bpmn.process";

  /**
   * The id of the workflow aggregate in serialized form. It is the business key of the workflow,
   * and the key by which one workflow can be followed.
   */
  public static final String WORKFLOW_AGGREGATE_ID = "vanillabp.workflow.aggregate.id";

  /**
   * The id which the BPMS gave the workflow (the Camunda 8 process instance key, the Camunda 7
   * process instance id). It is absent where nobody knows it.
   */
  public static final String WORKFLOW_ID = "vanillabp.workflow.id";

  /**
   * The task definition which the BPMS delivered.
   */
  public static final String TASK_DEFINITION = "vanillabp.task.definition";

  /**
   * The id of the task, as a <code>&#64;TaskId</code> parameter gets it. It is absent where the
   * action is not about a task, or the BPMS names none.
   */
  public static final String TASK_ID = "vanillabp.task.id";

  /**
   * What the BPMS calls this delivery (the Camunda 8 job key, the task id of a remote
   * engine). It is absent where the BPMS does not name its deliveries. Two log lines of one
   * delivery share it, and a repeated delivery repeats it.
   */
  public static final String DELIVERY_ID = "vanillabp.delivery.id";

  /**
   * The iteration of every multi-instance element around the task, the outermost first, as
   * {@link #describeIterations(Map)} writes it. It is absent where the task runs in none.
   */
  public static final String MULTI_INSTANCE = "vanillabp.multi.instance";

  /**
   * Every key which VanillaBP sets. Build a log pattern from this list. It is also the list
   * which is restored when a context ends.
   */
  public static final List<String> KEYS = List.of(
      ACTION,
      ADAPTER,
      WORKFLOW_MODULE,
      BPMN_PROCESS,
      WORKFLOW_AGGREGATE_ID,
      WORKFLOW_ID,
      TASK_DEFINITION,
      TASK_ID,
      DELIVERY_ID,
      MULTI_INSTANCE);

  /**
   * The {@link #ACTION} while a task is delivered to a <code>&#64;WorkflowTask</code> method.
   */
  public static final String ACTION_TASK_DELIVERY = "TASK_DELIVERY";

  /**
   * The {@link #ACTION} while a workflow which the BPMS started is reported to the application.
   */
  public static final String ACTION_WORKFLOW_STARTED_BY_BPMS = "WORKFLOW_STARTED_BY_BPMS";

  /**
   * The {@link #ACTION} while the end of a workflow is reported to the application.
   */
  public static final String ACTION_WORKFLOW_ENDED = "WORKFLOW_ENDED";

  /**
   * The {@link #ACTION} while the application reads process definitions, a BPMN model or the
   * history of a workflow.
   */
  public static final String ACTION_READ_WORKFLOW = "READ_WORKFLOW";

  /**
   * The start of every key. A line of the trail leaves it out.
   */
  private static final String PREFIX = "vanillabp.";

  /**
   * The context which was opened last on this thread and is still open.
   */
  private static final ThreadLocal<LogContext> CURRENT = new ThreadLocal<>();

  private final Map<String, String> restore;

  private final LogContext enclosing;

  /**
   * The object which describes the delivery this context is about, or <code>null</code> where it
   * is about no delivery. It is only compared, never read.
   */
  private final Object delivery;

  private LogContext() {

    this(null);

  }

  private LogContext(
      final Object delivery) {

    this.delivery = delivery;
    this.enclosing = CURRENT.get();
    this.restore = new HashMap<>();
    KEYS.forEach(key -> restore.put(key, MDC.get(key)));
    CURRENT.set(this);

  }

  /**
   * Opens the context of an action. What an enclosing context said is not visible inside. A key
   * nobody sets is absent, and not left over from another action.
   *
   * @param action What is going on, see {@link #ACTION}
   * @param workflowModuleId The workflow module of the BPMN process
   * @param bpmnProcessId The BPMN process
   * @param workflowAggregateId The id of the workflow aggregate in serialized form,
   *          <code>null</code> where the action is not about one workflow
   * @return The context, to be closed when the action is done
   */
  public static LogContext open(
      final String action,
      final String workflowModuleId,
      final String bpmnProcessId,
      final String workflowAggregateId) {

    final var context = new LogContext();
    KEYS.forEach(MDC::remove);
    return context
        .with(ACTION, action)
        .with(WORKFLOW_MODULE, workflowModuleId)
        .with(BPMN_PROCESS, bpmnProcessId)
        .with(WORKFLOW_AGGREGATE_ID, workflowAggregateId);

  }

  /**
   * Opens the context of an action which application code asks for. Suppose the application asks
   * while a task of the same workflow is delivered to it. Then the context keeps what is known
   * about that task, the iteration of a multi-instance element included. In every other case it
   * is the same as {@link #open(String, String, String, String)}.
   *
   * @param action What is going on, see {@link #ACTION}
   * @param workflowModuleId The workflow module of the BPMN process
   * @param bpmnProcessId The BPMN process
   * @param workflowAggregateId The id of the workflow aggregate in serialized form,
   *          <code>null</code> where the action is not about one workflow
   * @return The context, to be closed when the action is done
   */
  public static LogContext openInside(
      final String action,
      final String workflowModuleId,
      final String bpmnProcessId,
      final String workflowAggregateId) {

    final var sameWorkflow = (workflowAggregateId != null) && workflowAggregateId
        .equals(MDC.get(WORKFLOW_AGGREGATE_ID)) && Objects.equals(workflowModuleId, MDC.get(WORKFLOW_MODULE)) && Objects
            .equals(bpmnProcessId, MDC.get(BPMN_PROCESS));
    return sameWorkflow
        ? new LogContext().with(ACTION, action)
        : open(action, workflowModuleId, bpmnProcessId, workflowAggregateId);

  }

  /**
   * Opens the context of something which a BPMS delivers. The adapter opens one around the
   * delivery, and the core opens one of its own inside. The adapter may know more than it tells
   * the core. So where the enclosing context is about the same delivery, its values stay for
   * every key which has no value here.
   * <p>
   * An embedded engine delivers the next work inside the last one, also for the same workflow
   * aggregate. Such a delivery takes nothing from the enclosing one. So the same workflow is not
   * enough. It is the same delivery where both contexts were opened for the same object. Where
   * the adapter builds a second object, it is the same delivery if the action, the adapter, the
   * process and the given identifying value are the same.
   *
   * @param delivery The object which the adapter hands to the core
   * @param identifiedBy The key whose value names this delivery among all of the same action
   * @param values The values of the context by their key. A <code>null</code> says that the value
   *          is not known
   * @return The context, to be closed when the delivery is done
   */
  public static LogContext openForDelivery(
      final Object delivery,
      final String identifiedBy,
      final Map<String, String> values) {

    final var isTheSameDelivery = isAboutTheSameDelivery(CURRENT.get(), delivery, identifiedBy, values);
    final var context = new LogContext(delivery);
    if (!isTheSameDelivery) {
      KEYS.forEach(MDC::remove);
    }
    values.forEach(context::with);
    return context;

  }

  private static boolean isAboutTheSameDelivery(
      final LogContext enclosing,
      final Object delivery,
      final String identifiedBy,
      final Map<String, String> values) {

    if ((enclosing == null) || !Objects.equals(values.get(ACTION), MDC.get(ACTION))) {
      return false;
    }
    if ((delivery != null) && (enclosing.delivery == delivery)) {
      return true;
    }
    return (values.get(identifiedBy) != null) && List
        .of(identifiedBy, ADAPTER, WORKFLOW_MODULE, BPMN_PROCESS)
        .stream()
        .allMatch(key -> Objects.equals(values.get(key), MDC.get(key)));

  }

  /**
   * Sets one more value of this context.
   *
   * @param key One of {@link #KEYS}
   * @param value The value. <code>null</code> leaves the key as it is
   * @return This context
   */
  public LogContext with(
      final String key,
      final String value) {

    if (!KEYS.contains(key)) {
      throw new IllegalArgumentException(
          "'%s' is no key of VanillaBP's logging context! Known keys: %s".formatted(key, String.join(", ", KEYS)));
    }
    if (value != null) {
      MDC.put(key, value);
    }
    return this;

  }

  /**
   * Sets one more value of the context which is open on this thread. An adapter calls it once it
   * knows an id which the core could not know, for example the id of the workflow the BPMS just
   * started. The value is gone when that context ends. Where no context is open, nothing happens.
   *
   * @param key One of {@link #KEYS}
   * @param value The value. <code>null</code> leaves the key as it is
   */
  public static void add(
      final String key,
      final String value) {

    final var context = CURRENT.get();
    if (context != null) {
      context.with(key, value);
    }

  }

  /**
   * Writes the iterations around a task in one line, the outermost first. For example
   * <code>ApproveEach[index 1, total 3, element of type String]</code>. The index is the one a
   * <code>&#64;MultiInstanceIndex</code> parameter gets, so the first iteration has the index 0.
   * <p>
   * What the BPMS does not tell is named as missing. The element itself is a value of a process
   * variable, and such a value may be personal data. So only its type is named.
   *
   * @param iterations What the BPMS told, by the id of the multi-instance element
   * @return The line, <code>null</code> where the map is <code>null</code> or empty
   */
  public static String describeIterations(
      final Map<String, ? extends MultiInstanceIteration> iterations) {

    if ((iterations == null) || iterations.isEmpty()) {
      return null;
    }
    return iterations
        .entrySet()
        .stream()
        .map(iteration -> describeIteration(iteration.getKey(), iteration.getValue()))
        .collect(Collectors.joining(", "));

  }

  private static String describeIteration(
      final String elementId,
      final MultiInstanceIteration iteration) {

    if (iteration == null) {
      return "%s[the BPMS names no iteration]".formatted(elementId);
    }
    return "%s[%s, %s, %s]"
        .formatted(
            elementId,
            iteration.index() < 0
                ? "index not given by the BPMS"
                : "index %d".formatted(iteration.index()),
            iteration.total() < 0
                ? "total not given by the BPMS"
                : "total %d".formatted(iteration.total()),
            iteration.element() == null
                ? "no element"
                : "element of type %s".formatted(iteration.element().getClass().getSimpleName()));

  }

  /**
   * What the MDC of this thread says at the moment, in one line. It is what every line of the
   * trail ends with. A key without a value is left out.
   *
   * @return For example <code>action=START_WORKFLOW, adapter=c8, workflow.module=loan</code>
   */
  static String describe() {

    return KEYS
        .stream()
        .filter(key -> MDC.get(key) != null)
        .map(key -> "%s=%s".formatted(key.substring(PREFIX.length()), MDC.get(key)))
        .collect(Collectors.joining(", "));

  }

  @Override
  public void close() {

    restore.forEach((
        key,
        value) -> {
      if (value == null) {
        MDC.remove(key);
      } else {
        MDC.put(key, value);
      }
    });
    if (enclosing == null) {
      CURRENT.remove();
    } else {
      CURRENT.set(enclosing);
    }

  }

}
