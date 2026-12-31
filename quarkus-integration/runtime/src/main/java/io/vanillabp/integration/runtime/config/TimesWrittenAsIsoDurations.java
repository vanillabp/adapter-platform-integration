package io.vanillabp.integration.runtime.config;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.UnaryOperator;

import org.eclipse.microprofile.config.ConfigProvider;

import io.smallrye.config.SmallRyeConfig;
import io.vanillabp.integration.adapter.migration.config.IsoDuration;
import io.vanillabp.integration.adapter.migration.config.TimeKeys;

/**
 * Checks the keys below <code>vanillabp</code> which hold a time, before anybody reads them as
 * durations.
 * <p>
 * SmallRye would read <code>1500</code> as seconds, while Spring Boot reads it as
 * milliseconds, and each of them has a short form of its own, such as <code>5s</code>. So
 * {@link QuarkusMigrationAdapterProperties} binds these keys as text, SmallRye converts
 * nothing, and this class lets {@link IsoDuration} check every one of them. All wrong values end
 * the start in one message (see decision 156 in the repository's DECISIONS.md).
 * <p>
 * It walks the mapping, not the names of the configuration. So a value which an environment
 * variable sets is checked as well, and the key in the message is the one SmallRye bound.
 */
public final class TimesWrittenAsIsoDurations {

  private static final String PREFIX = QuarkusMigrationAdapterProperties.PREFIX;

  private final List<String> problems = new ArrayList<>();

  private final UnaryOperator<String> writtenValueOf;

  private TimesWrittenAsIsoDurations(
      final UnaryOperator<String> writtenValueOf) {

    this.writtenValueOf = writtenValueOf;

  }

  /**
   * Ends the start if a key below <code>vanillabp</code> which holds a time is not written as an
   * ISO-8601 duration.
   *
   * @param properties What SmallRye bound below <code>vanillabp</code>
   * @throws IllegalStateException Naming every such key and what to write instead
   */
  static void check(
      final QuarkusMigrationAdapterProperties properties) {

    check(properties, ConfigProvider
        .getConfig()
        .unwrap(SmallRyeConfig.class));

  }

  /**
   * Ends the start if a key below <code>vanillabp</code> which holds a time is empty or not
   * written as an ISO-8601 duration.
   * <p>
   * SmallRye drops an empty value: the mapping holds an empty Optional, as if the key were not
   * written, and the default would win without a word. Spring Boot hands the empty text over,
   * and the start ends. So for a key which the mapping holds no text for, this check asks the
   * configuration for the value as it was written. An empty value in a properties file, in a
   * YAML file (<code>key: ""</code>) and in an environment variable is seen that way. A YAML
   * key without any value (<code>key:</code>) is no value to SmallRye at all, so it counts as
   * not written.
   *
   * @param properties What SmallRye bound below <code>vanillabp</code>
   * @param config The configuration which bound them
   * @throws IllegalStateException Naming every such key and what to write instead
   */
  public static void check(
      final QuarkusMigrationAdapterProperties properties,
      final SmallRyeConfig config) {

    if (properties == null) {
      return;
    }
    final var check = new TimesWrittenAsIsoDurations(key -> config
        .getConfigValue(key)
        .getRawValue());
    check.root(properties);
    if (!check.problems.isEmpty()) {
      throw IsoDuration.refusal(check.problems);
    }

  }

  private void root(
      final QuarkusMigrationAdapterProperties properties) {

    messageTimeToLive(PREFIX, properties.messageTimeToLive());
    eachOf(PREFIX
        + ".adapters", properties.adapters(),
        (
            key,
            adapter) -> messageTimeToLive(key, adapter.messageTimeToLive()));
    final var outbox = properties.outbox();
    if (outbox != null) {
      final var section = PREFIX
          + ".outbox";
      time(section, "poll-interval", outbox.pollInterval().orElse(null));
      time(section, "attempt-frequency", outbox.attemptFrequency().orElse(null));
      time(section, "max-attempt-frequency", outbox.maxAttemptFrequency().orElse(null));
      time(section, "wait-for-visibility-at-most", outbox
          .waitForVisibilityAtMost()
          .orElse(null));
      time(section, "retention", outbox.retention().orElse(null));
    }
    final var cache = properties.workflowAdapterCache();
    if (cache != null) {
      final var section = PREFIX
          + ".workflow-adapter-cache";
      time(section, "time-to-live", cache.timeToLive().orElse(null));
      time(section, "ended-time-to-live", cache.endedTimeToLive().orElse(null));
    }
    final var metrics = properties.metrics();
    if (metrics != null) {
      time(PREFIX
          + ".metrics", "gauge-cache", metrics.gaugeCache().orElse(null));
    }
    final var idempotency = properties.idempotency();
    if (idempotency != null) {
      time(PREFIX
          + ".idempotency", "retention", idempotency.retention().orElse(null));
      time(PREFIX
          + ".idempotency", "task-retention", idempotency.taskRetention().orElse(null));
    }
    delivery(PREFIX, properties.delivery());
    eachOf(PREFIX
        + ".workflow-modules", properties.workflowModules(), this::workflowModule);

  }

  private void workflowModule(
      final String key,
      final QuarkusMigrationAdapterProperties.WorkflowModuleProperties module) {

    messageTimeToLive(key, module.messageTimeToLive());
    adapters(key, module.adapters());
    delivery(key, module.delivery());
    eachOf(key
        + ".workflows", module.workflows(), this::workflow);

  }

  private void workflow(
      final String key,
      final QuarkusMigrationAdapterProperties.WorkflowProperties workflow) {

    messageTimeToLive(key, workflow.messageTimeToLive());
    adapters(key, workflow.adapters());
    delivery(key, workflow.delivery());
    eachOf(key
        + ".tasks", workflow.tasks(),
        (
            taskKey,
            task) -> {
          messageTimeToLive(taskKey, task.messageTimeToLive());
          adapters(taskKey, task.adapters());
          delivery(taskKey, task.delivery());
        });
    eachOf(key
        + ".messages", workflow.messages(),
        (
            messageKey,
            message) -> {
          messageTimeToLive(messageKey, message.messageTimeToLive());
          eachOf(messageKey
              + ".adapters", message.adapters(),
              (
                  adapterKey,
                  adapter) -> messageTimeToLive(adapterKey, adapter.messageTimeToLive()));
        });

  }

  private void adapters(
      final String key,
      final Map<String, QuarkusMigrationAdapterProperties.AdapterProperties> adapters) {

    eachOf(key
        + ".adapters", adapters,
        (
            adapterKey,
            adapter) -> messageTimeToLive(adapterKey, adapter.messageTimeToLive()));

  }

  private void delivery(
      final String key,
      final QuarkusMigrationAdapterProperties.DeliveryProperties delivery) {

    if (delivery == null) {
      return;
    }
    final var section = key
        + ".delivery";
    time(section, "max-task-age", delivery
        .maxTaskAge()
        .orElse(null));
    time(section, "retention", delivery
        .retention()
        .orElse(null));
    time(section, "workflow-start-retention", delivery
        .workflowStartRetention()
        .orElse(null));

  }

  private void messageTimeToLive(
      final String key,
      final Optional<String> text) {

    time(key, "message-time-to-live", text.orElse(null));

  }

  private void time(
      final String section,
      final String lastStep,
      final String text) {

    final var key = "%s.%s".formatted(section, lastStep);
    final var written = text != null
        ? text
        : writtenValueOf.apply(key);
    if (written == null) {
      return;
    }
    TimeKeys
        .whatIsWrongWith(key, lastStep, written)
        .ifPresent(problems::add);

  }

  /**
   * Walks the entries of a map of sections. A key of the map which contains a dot is written in
   * quotes, the way SmallRye expects it in a configuration file.
   */
  private static <S> void eachOf(
      final String key,
      final Map<String, S> sections,
      final BiConsumer<String, S> onEach) {

    if (sections == null) {
      return;
    }
    sections.forEach((
        name,
        section) -> {
      if (section != null) {
        onEach.accept("%s.%s".formatted(key, name.contains(".")
            ? "\"%s\"".formatted(name)
            : name), section);
      }
    });

  }

}
