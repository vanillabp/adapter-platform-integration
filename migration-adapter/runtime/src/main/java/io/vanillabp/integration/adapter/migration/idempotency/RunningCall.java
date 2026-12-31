package io.vanillabp.integration.adapter.migration.idempotency;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import io.vanillabp.integration.adapter.spi.workflowend.WorkflowEndedContext;
import io.vanillabp.integration.adapter.spi.workflowtask.TaskInvocationContext;
import io.vanillabp.integration.extension.spi.handler.HandlerCall;
import io.vanillabp.integration.spi.IdempotentCalls;

/**
 * Which method of the application VanillaBP calls on this thread right now, as far as
 * {@link IdempotentCalls#keyOf} needs it. The core opens it around each place where it calls
 * application code:
 * <ul>
 * <li>a <code>&#64;WorkflowTask</code> method ({@link #ofTask}),</li>
 * <li>a <code>&#64;WorkflowEnded</code> method ({@link #ofWorkflowEnd}),</li>
 * <li>a method of an extension ({@link #ofExtension}),</li>
 * <li>a <code>&#64;WorkflowStartedByBpms</code> method ({@link #ofWorkflowStart}), which has no
 * key.</li>
 * </ul>
 * It is bound to the thread and only to it, for the reasons given at
 * {@link io.vanillabp.integration.spi.RunningActivation}. An application passes nothing, and a
 * thread of a pool never carries a task into other work. The previous value is put back at the
 * end, because an embedded engine can call a second method within the first one.
 * <p>
 * <strong>Why the key of a task does not take the id of the activation.</strong> A key has to
 * stay the same when the BPMS repeats a task after a rollback, and has to differ for the next
 * round of a loop. {@link TaskInvocationContext#getRepetitionId()} promises both.
 * {@link TaskInvocationContext#getActivationId()} does not promise the first. Camunda 7 gives the
 * activity instance a new id after a rollback. A card would be charged twice then. Where an
 * adapter has no such value, two rounds of a loop get the same key. {@link #roundsLookAlike()}
 * says so, and {@link StoredIdempotentCalls} warns when it skips a call. The reasons are in
 * {@code DECISIONS.pending/a-call-of-the-application-which-comes-twice-is-done-once.md}.
 */
public final class RunningCall implements AutoCloseable {

  /**
   * What the keys of VanillaBP start with. It decides how long a key is kept, so it is also there
   * where the key is hashed.
   */
  static final String PREFIX = "vanillabp|";

  private static final ThreadLocal<RunningCall> CURRENT = new ThreadLocal<>();

  private final RunningCall previous;

  private final Supplier<List<String>> parts;

  private final String whyThereIsNoKey;

  private final BooleanSupplier roundsLookAlike;

  /**
   * The names of the calls which this method made so far. Only the thread of the method reads it.
   */
  private final Set<String> usedNames = new HashSet<>();

  private RunningCall(
      final Supplier<List<String>> parts,
      final String whyThereIsNoKey) {

    this(parts, whyThereIsNoKey, () -> false);

  }

  private RunningCall(
      final Supplier<List<String>> parts,
      final String whyThereIsNoKey,
      final BooleanSupplier roundsLookAlike) {

    this.previous = CURRENT.get();
    this.parts = parts;
    this.whyThereIsNoKey = whyThereIsNoKey;
    this.roundsLookAlike = roundsLookAlike;
    CURRENT.set(this);

  }

  /**
   * Opens the scope around a <code>&#64;WorkflowTask</code> method.
   *
   * @param workflowModuleId The workflow module
   * @param bpmnProcessId The BPMN process
   * @param context What the adapter says about the delivery. It is read when somebody asks for a
   *          key, so a delivery without such a call costs nothing
   * @return The scope, to be closed when the method returned
   */
  public static RunningCall ofTask(
      final String workflowModuleId,
      final String bpmnProcessId,
      final TaskInvocationContext context) {

    return new RunningCall(() -> {
      final var element = blankToNull(context.getBpmnElementId());
      final var repetitionId = blankToNull(context.getRepetitionId());
      return List
          .of(
              "task",
              text(workflowModuleId),
              text(bpmnProcessId),
              text(context.getWorkflowAggregateId()),
              element != null
                  ? element
                  : "definition:%s".formatted(context.getTaskDefinition()),
              iterations(context),
              text(context.getTaskEvent()),
              repetitionId == null
                  ? ""
                  : "%s:%s".formatted(context.getAdapterId(), repetitionId));
    }, null, () -> blankToNull(context.getRepetitionId()) == null);

  }

  /**
   * Opens the scope around a <code>&#64;WorkflowEnded</code> method.
   *
   * @param workflowModuleId The workflow module
   * @param bpmnProcessId The BPMN process
   * @param context What the adapter says about the end
   * @return The scope, to be closed when the method returned
   */
  public static RunningCall ofWorkflowEnd(
      final String workflowModuleId,
      final String bpmnProcessId,
      final WorkflowEndedContext context) {

    return new RunningCall(() -> List
        .of(
            "workflow-end",
            text(workflowModuleId),
            text(bpmnProcessId),
            text(context.getWorkflowAggregateId()),
            text(context.getWorkflowId())), null);

  }

  /**
   * Opens the scope around a method of an extension.
   *
   * @param extensionId The extension
   * @param call The call of the extension
   * @return The scope, to be closed when the method returned
   */
  public static RunningCall ofExtension(
      final String extensionId,
      final HandlerCall call) {

    if (blankToNull(call.getEventId()) == null) {
      return new RunningCall(null, """
          Extension '%s' called this method, but it does not say which event it reports \
          (HandlerCall.Builder#eventId). Two events about one workflow would get the same key."""
          .formatted(extensionId));
    }
    return new RunningCall(() -> List
        .of(
            "extension",
            text(call.getWorkflowModuleId()),
            text(call.getBpmnProcessId()),
            text(call.getWorkflowAggregateId()),
            text(extensionId),
            call.getAnnotationType().getSimpleName(),
            call.getEventId()), null);

  }

  /**
   * Opens the scope around a <code>&#64;WorkflowStartedByBpms</code> method. There is no key: the
   * workflow aggregate does not exist yet, and an embedded engine gives the instance a new id when
   * it repeats the start after a rollback. The scope still hides one which is open around it.
   *
   * @return The scope, to be closed when the method returned
   */
  public static RunningCall ofWorkflowStart() {

    return new RunningCall(null, """
        This is a @WorkflowStartedByBpms method. The workflow aggregate does not exist yet, so \
        nothing here is sure to be the same when the BPMS repeats the start.""");

  }

  /**
   * The key of a call with that name in the method which runs on this thread. A part which
   * contains the separator is escaped, so two different calls never build the same text.
   *
   * @param name What the call does
   * @return The key as it was built, however long it is
   * @throws IllegalStateException If there is no key here, with both ways out
   */
  static String keyOf(
      final String name) {

    final var running = CURRENT.get();
    if ((running == null) || (running.parts == null)) {
      throw new IllegalStateException(
          """
              VanillaBP cannot build a key for the call '%s'! %s Either
              - make the call in a @WorkflowTask or @WorkflowEnded method, on the thread on which \
              VanillaBP called it. For a thread of your own, call IdempotentCalls#keyOf before you \
              hand the work over, and pass the key to it. Or
              - bring a key of your own: IdempotentCalls#onceForKey or #firstTimeForKey. It has to \
              be the same for each repetition of the call, for example the Idempotency-Key header \
              of an HTTP request or the id of a message."""
              .formatted(
                  name,
                  running == null
                      ? "It did not call the code which runs on this thread."
                      : running.whyThereIsNoKey));
    }
    return "%s%s|%s"
        .formatted(
            PREFIX,
            running.parts
                .get()
                .stream()
                .map(RunningCall::escaped)
                .collect(Collectors.joining("|")),
            escaped(name));

  }

  /**
   * Notes that the running method makes the call with that name. A method which uses one name
   * twice has a mistake: a loop over several items, or a call inside of the same call. The second
   * one would count as a repetition, and its work would be skipped. So it is refused.
   *
   * @param name What the call does
   * @throws IllegalStateException If the method used the name before
   */
  static void use(
      final String name) {

    final var running = CURRENT.get();
    if ((running == null) || running.usedNames.add(name)) {
      return;
    }
    throw new IllegalStateException(
        """
            One method made the call '%s' of IdempotentCalls twice! Both have the same key, so the \
            second one would count as a repetition, and its work would be skipped. Give each call a \
            name of its own. In a loop, add what tells the items apart, for example \
            "%s-" + item.getId()."""
            .formatted(name, name));

  }

  /**
   * Takes back {@link #use(String)}, because the work failed. The method may try the same call
   * again.
   *
   * @param name What the call does
   */
  static void failed(
      final String name) {

    final var running = CURRENT.get();
    if (running != null) {
      running.usedNames.remove(name);
    }

  }

  /**
   * Whether the key of the running task is the same for a retry and for the next round of a loop,
   * because the adapter reports nothing which tells them apart.
   *
   * @return <code>false</code> also where no task runs
   */
  static boolean roundsLookAlike() {

    final var running = CURRENT.get();
    return (running != null) && running.roundsLookAlike.getAsBoolean();

  }

  private static String escaped(
      final String part) {

    return part
        .replace("\\", "\\\\")
        .replace("|", "\\|");

  }

  /**
   * The index of each multi-instance element around the task. They are sorted by the element, so
   * the key does not depend on the order in which an adapter names them.
   */
  private static String iterations(
      final TaskInvocationContext context) {

    final Map<String, Integer> indexes = new TreeMap<>();
    context
        .getMultiInstances()
        .forEach((
            element,
            iteration) -> indexes.put(element, iteration.index()));
    return indexes
        .entrySet()
        .stream()
        .map(index -> "%s#%d".formatted(index.getKey(), index.getValue()))
        .collect(Collectors.joining(","));

  }

  private static String blankToNull(
      final String value) {

    return (value == null) || value.isBlank()
        ? null
        : value;

  }

  private static String text(
      final Object value) {

    return value == null
        ? ""
        : value.toString();

  }

  @Override
  public void close() {

    if (previous == null) {
      CURRENT.remove();
    } else {
      CURRENT.set(previous);
    }

  }

}
