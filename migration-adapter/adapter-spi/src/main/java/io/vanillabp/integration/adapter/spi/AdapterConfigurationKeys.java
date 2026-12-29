package io.vanillabp.integration.adapter.spi;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.stream.Stream;

/**
 * Says which configuration keys the adapter of one type reads below its adapter ids. An
 * adapter publishes it as a bean.
 * <p>
 * An application may run adapters of several types, each below an id of its own. All of them
 * bind the same tree, so the binding of one adapter also accepts its keys below the ids of the
 * other types. Such a key does nothing there. Only the platform sees the types of all ids. So
 * the adapters name their keys, and the platform ends the start for a key which an adapter of
 * another type reads and the adapter of this id does not.
 * <p>
 * <b>What to name.</b> Every key your adapter reads below an adapter id, at every level where
 * it reads it. Leave out the keys of the platform, such as <code>type</code> or
 * <code>resources-location</code>. The platform knows those. Name a key which another adapter
 * reads too, such as <code>tenant-id</code>. If you forget it and the other adapter names it,
 * the start ends on a key which is right.
 * <p>
 * <b>How a key is written.</b> As the full dotted name, <code>vanillabp</code> first:
 * <ul>
 * <li><code>*</code> stands for one step of any name: an adapter id, a workflow module id or
 * another key of a map.</li>
 * <li><code>**</code> as the last step stands for anything below. Use it for a map of plain
 * texts, whose keys may hold dots.</li>
 * <li>A list is named without the index of its elements. An index such as <code>[0]</code> or
 * <code>[*]</code> is allowed and is ignored.</li>
 * <li>Case, dashes and underscores do not matter, because the bindings of Spring Boot and of
 * Quarkus ignore them as well.</li>
 * </ul>
 * The methods {@link #atTheAdapter}, {@link #atAWorkflowModule}, {@link #atAWorkflow},
 * {@link #atATask} and {@link #atEveryLevel} write the part in front of the key for you.
 * <p>
 * <b>Several beans for one type</b> are added up. So an add-on of an adapter, or an adapter
 * which was derived from another one, can name its additional keys in a bean of its own.
 * <p>
 * <b>An adapter without this bean</b> behaves as before. The platform does not know what it
 * reads, so it leaves every key below the ids of its type alone.
 */
public interface AdapterConfigurationKeys {

  /**
   * The adapter type which reads the keys.
   *
   * @return The type as an application writes it in
   *         <code>vanillabp.adapters.&lt;id&gt;.type</code>
   */
  String getAdapterType();

  /**
   * The keys the adapter reads below its adapter ids, written as described at this type.
   *
   * @return The patterns, never <code>null</code>
   */
  Collection<String> getKeyPatterns();

  /**
   * The keys of one adapter type as an object which holds them.
   *
   * @param adapterType The adapter type which reads the keys
   * @param keyPatterns The keys, written as described at {@link AdapterConfigurationKeys}
   * @return The bean to publish
   */
  static AdapterConfigurationKeys of(
      final String adapterType,
      final Collection<String> keyPatterns) {

    final var patterns = List.copyOf(keyPatterns);
    return new AdapterConfigurationKeys() {

      @Override
      public String getAdapterType() {

        return adapterType;

      }

      @Override
      public Collection<String> getKeyPatterns() {

        return patterns;

      }

    };

  }

  /**
   * Keys which are read in the section of the adapter itself,
   * <code>vanillabp.adapters.&lt;id&gt;</code>.
   *
   * @param keys The keys below the adapter id, for example <code>job-executor.lock-time</code>
   * @return The patterns
   */
  static List<String> atTheAdapter(
      final String... keys) {

    return below("vanillabp.adapters.*.", keys);

  }

  /**
   * Keys which are read in the adapter section of a workflow module.
   *
   * @param keys The keys below the adapter id
   * @return The patterns
   */
  static List<String> atAWorkflowModule(
      final String... keys) {

    return below("vanillabp.workflow-modules.*.adapters.*.", keys);

  }

  /**
   * Keys which are read in the adapter section of a workflow.
   *
   * @param keys The keys below the adapter id
   * @return The patterns
   */
  static List<String> atAWorkflow(
      final String... keys) {

    return below("vanillabp.workflow-modules.*.workflows.*.adapters.*.", keys);

  }

  /**
   * Keys which are read in the adapter section of a task.
   *
   * @param keys The keys below the adapter id
   * @return The patterns
   */
  static List<String> atATask(
      final String... keys) {

    return below("vanillabp.workflow-modules.*.workflows.*.tasks.*.adapters.*.", keys);

  }

  /**
   * Keys which are read at all four levels: the adapter, the workflow module, the workflow and
   * the task.
   *
   * @param keys The keys below the adapter id
   * @return The patterns
   */
  static List<String> atEveryLevel(
      final String... keys) {

    return Stream
        .of(atTheAdapter(keys), atAWorkflowModule(keys), atAWorkflow(keys), atATask(keys))
        .flatMap(List::stream)
        .toList();

  }

  private static List<String> below(
      final String section,
      final String... keys) {

    return Arrays
        .stream(keys)
        .map(section::concat)
        .toList();

  }

}
