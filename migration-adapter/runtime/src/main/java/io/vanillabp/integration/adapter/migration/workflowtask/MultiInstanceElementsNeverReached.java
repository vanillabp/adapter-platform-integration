package io.vanillabp.integration.adapter.migration.workflowtask;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import io.vanillabp.integration.adapter.migration.startup.StartupFindings;
import io.vanillabp.integration.adapter.spi.workflowtask.BpmnTaskSpec;
import io.vanillabp.integration.spi.startup.StartupTopic;

/**
 * Warns about a <code>&#64;WorkflowTask</code> method which names a multi-instance element that
 * none of its tasks runs in. The BPMS never supplies that element, so VanillaBP cannot bind the
 * parameter. The delivery of such a task fails before the method runs. A resolver bean which
 * names the element is called without it and decides itself.
 * <p>
 * The adapter reads the chain of multi-instance elements around each task
 * ({@link BpmnTaskSpec#multiInstanceElements()}). The core knows which elements a method names
 * and which versions it serves. The verdict is drawn once the whole workflow module is wired
 * and every held version was read, because it has to respect all of them: an element counts as
 * reachable when ONE task the method serves, in one version it serves, runs in it.
 * <p>
 * The check stays silent where it cannot see everything:
 * <ul>
 * <li>an adapter does not report the chain, or cannot read the model of a held version;</li>
 * <li>the process may be called by another one of the same workflow aggregate. A task of it is
 * told the rounds of its caller as well, and the core does not see the caller's call activities.
 * An element of that id in the called process proves nothing, because the two processes may use
 * the same id.</li>
 * </ul>
 * It is a WARNING and never a refusal. A refusal in a later release would end the start of an
 * application which started the day before on the same code and the same models. See decision
 * 153 in the repository's DECISIONS.md.
 */
class MultiInstanceElementsNeverReached {

  /**
   * One model which an adapter wired or which its BPMS still holds.
   *
   * @param adapterId The adapter, <code>null</code> if it did not name itself
   * @param bpmnProcessId The plain BPMN process ID
   * @param version The version the BPMS gave the model, <code>null</code> if it counts none
   * @param tasks The tasks of the model, <code>null</code> if the adapter cannot read it
   */
  record Model(
               String adapterId,
               String bpmnProcessId,
               String version,
               Collection<BpmnTaskSpec> tasks) {
  }

  /**
   * One method as it is registered for one BPMN process.
   *
   * @param bpmnProcessId The plain BPMN process ID
   * @param handler The method
   * @param resolver Resolves version tags of that process
   * @param mayBeCalled Whether another process of the same workflow aggregate may call this one
   */
  record Registration(
                      String bpmnProcessId,
                      WorkflowTaskHandler handler,
                      VersionRange.ProcessVersionResolver resolver,
                      boolean mayBeCalled) {
  }

  /** Whether a method serves a task by its task definition or element id. */
  @FunctionalInterface
  interface ServesTask {

    boolean test(
        WorkflowTaskHandler handler,
        BpmnTaskSpec task);

  }

  private final StartupFindings findings;

  private final ServesTask servesTask;

  MultiInstanceElementsNeverReached(
      final StartupFindings findings,
      final ServesTask servesTask) {

    this.findings = findings;
    this.servesTask = servesTask;

  }

  /**
   * Draws the verdict for one workflow module.
   *
   * @param workflowModuleId The workflow module ID
   * @param registrations Every method of the module, once per BPMN process it is registered for
   * @param models Every model of the module, the deployed ones and the held ones which are not
   *          faded out
   */
  void report(
      final String workflowModuleId,
      final Collection<Registration> registrations,
      final Collection<Model> models) {

    final var byMethod = new LinkedHashMap<String, List<Registration>>();
    registrations
        .stream()
        .filter(registration -> !registration
            .handler()
            .getMultiInstanceElementNames()
            .isEmpty())
        .forEach(registration -> byMethod
            .computeIfAbsent(registration.handler().describe(), method -> new ArrayList<>())
            .add(registration));
    byMethod.forEach((
        method,
        registrationsOfMethod) -> report(workflowModuleId, method, registrationsOfMethod, models));

  }

  private void report(
      final String workflowModuleId,
      final String method,
      final List<Registration> registrations,
      final Collection<Model> models) {

    final var reached = new LinkedHashSet<String>();
    // per model the method serves a task in: the elements which that task does run in
    final var whereItRuns = new LinkedHashMap<String, Set<String>>();
    for (final var registration : registrations) {
      for (final var model : models) {
        if (!model
            .bpmnProcessId()
            .equals(registration.bpmnProcessId()) || !servesVersion(registration, model)) {
          continue;
        }
        if (model.tasks() == null) {
          return;
        }
        for (final var task : model.tasks()) {
          if (!servesTask.test(registration.handler(), task)) {
            continue;
          }
          if (task.multiInstanceElements() == null) {
            return;
          }
          if (registration.mayBeCalled()) {
            return; // the caller may supply every element the method names
          }
          reached.addAll(task.multiInstanceElements());
          whereItRuns
              .computeIfAbsent(describe(model), place -> new LinkedHashSet<>())
              .addAll(task.multiInstanceElements());
        }
      }
    }
    if (whereItRuns.isEmpty()) {
      return; // the method serves no task at all, and other checks say so
    }

    final var neverReached = registrations
        .stream()
        .map(Registration::handler)
        .map(WorkflowTaskHandler::getMultiInstanceElementNames)
        .flatMap(List::stream)
        .distinct()
        .filter(element -> !reached.contains(element))
        .toList();
    if (neverReached.isEmpty()) {
      return;
    }
    findings
        .warn(
            StartupTopic.CODE,
            "method '%s' of workflow module '%s'".formatted(method, workflowModuleId),
            """
                The method reads the item of multi-instance element %s, but none of its tasks runs in \
                that element. So the delivery of such a task fails before the method runs, and the BPMS \
                treats the task as failed. If a resolver bean names the element, the bean is called \
                without it. The tasks of the method run here:
                %s
                Name an element the task runs in, or remove the parameter."""
                .formatted(
                    quoted(neverReached),
                    whereItRuns
                        .entrySet()
                        .stream()
                        .map(MultiInstanceElementsNeverReached::describe)
                        .collect(Collectors.joining("\n"))));

  }

  /**
   * A BPMS which counts no versions gives the deployed model none. That model is served by
   * whatever method the wiring check accepted for it.
   */
  private static boolean servesVersion(
      final Registration registration,
      final Model model) {

    return (model.version() == null) || registration
        .handler()
        .matchesVersion(model.version(), registration.resolver());

  }

  private static String describe(
      final Model model) {

    return "process '%s'%s%s"
        .formatted(
            model.bpmnProcessId(),
            model.version() == null
                ? ""
                : ", version '%s'".formatted(model.version()),
            model.adapterId() == null
                ? ""
                : ", adapter '%s'".formatted(model.adapterId()));

  }

  private static String describe(
      final Map.Entry<String, Set<String>> place) {

    return "  - %s: %s"
        .formatted(
            place.getKey(),
            place.getValue().isEmpty()
                ? "in no multi-instance element"
                : "in %s".formatted(quoted(place.getValue())));

  }

  private static String quoted(
      final Collection<String> elements) {

    return elements
        .stream()
        .map("'%s'"::formatted)
        .collect(Collectors.joining(", "));

  }

}
