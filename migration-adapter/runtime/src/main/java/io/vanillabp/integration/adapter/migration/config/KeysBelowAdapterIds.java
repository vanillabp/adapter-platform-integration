package io.vanillabp.integration.adapter.migration.config;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import io.vanillabp.integration.adapter.spi.AdapterConfigurationKeys;

/**
 * Ends the start for a key below an adapter id which only adapters of another type read.
 * <p>
 * {@link UnreadKeys} and the check of Quarkus find the keys which NO part reads. They cannot
 * find a key of one adapter below the id of another one, because the bindings of all adapters
 * together decide what is read. The key counts as read, and still it does nothing. This check
 * closes the gap. It takes the type of each id from the configuration, and what each type reads
 * from the {@link AdapterConfigurationKeys} of the adapters.
 * <p>
 * A key is refused where both is true:
 * <ul>
 * <li>an adapter type names it, and</li>
 * <li>the type of the id named its keys, and this one is not among them. Or no adapter with
 * this id is configured at all.</li>
 * </ul>
 * A key which no adapter type names is not the business of this check. It belongs to the
 * platform, to an extension or to nobody, and the last case is found by the other two checks.
 * An adapter which names no keys at all was built before the platform asked for them. Nobody
 * knows what it reads, so every key below its ids is left alone.
 * <p>
 * See decision
 * {@code DECISIONS.pending/the-platform-checks-the-keys-below-each-adapter-id.md} for why the
 * platform checks this and not each adapter.
 */
public final class KeysBelowAdapterIds {

  /**
   * The keys of the platform in an adapter section, at whatever level. They mean the same for
   * every adapter type. {@link AdapterProperties} and {@link AdapterConfigProperties} hold them.
   */
  static final Set<String> KEYS_OF_THE_PLATFORM = Set
      .of(
          "type",
          "deployment-failure",
          "allow-full-sync-with-bpms",
          "resources-location",
          "name-clash-avoidance",
          "prefix-task-definitions-per-process",
          "deduplicate-deliveries",
          "implemented-externally",
          "outfaded-versions",
          "outfaded-versions-in-use",
          "message-time-to-live",
          "extensions");

  private static final Set<String> COMPARABLE_KEYS_OF_THE_PLATFORM = KEYS_OF_THE_PLATFORM
      .stream()
      .map(ReadableKeys::comparable)
      .collect(Collectors.toUnmodifiableSet());

  /** The maps of the core tree which may stand above an adapter section. */
  private static final Set<String> LEVELS = Set.of("workflowmodules", "workflows", "tasks", "messages");

  private KeysBelowAdapterIds() {

  }

  /**
   * A key as the configuration writes it.
   *
   * @param key The key as the platform prints it
   * @param steps The steps of the key, <code>vanillabp</code> first, without quotes and
   *          without the index of a list element
   * @param origin Says where the key was written, for example the file and the line. It answers
   *          <code>null</code> if the platform does not know. It is asked only for a key which
   *          is refused
   */
  public record WrittenKey(
                           String key,
                           List<String> steps,
                           Supplier<String> origin) {

    /**
     * Reads the steps of a dotted name. A step in double quotes may hold dots.
     *
     * @param name The name of a property
     * @param origin Says where the key was written
     * @return The key
     */
    public static WrittenKey of(
        final String name,
        final Supplier<String> origin) {

      return new WrittenKey(name, stepsOf(name), origin);

    }

  }

  /**
   * Builds the message which ends the start, if a key stands below an adapter id whose type
   * does not read it.
   *
   * @param adapterTypes The type of each configured adapter id
   * @param keysOfTheAdapters What the adapters say about the keys they read
   * @param writtenKeys Every key of the configuration. The ones outside of an adapter section
   *          are skipped
   * @return The exception to throw, or empty if every key is fine
   */
  public static Optional<IllegalStateException> refusal(
      final Map<String, String> adapterTypes,
      final Collection<AdapterConfigurationKeys> keysOfTheAdapters,
      final Collection<WrittenKey> writtenKeys) {

    final var readByType = new TreeMap<String, ReadableKeys>();
    keysOfTheAdapters
        .forEach(keys -> keys
            .getKeyPatterns()
            .forEach(pattern -> add(
                readByType.computeIfAbsent(keys.getAdapterType(), type -> new ReadableKeys()),
                pattern)));

    final var findings = new TreeMap<String, String>();
    for (final var written : writtenKeys) {
      final var idAt = indexOfTheAdapterId(written.steps());
      if (idAt < 0) {
        continue;
      }
      final var belowTheId = written
          .steps()
          .subList(idAt + 1, written.steps().size());
      if (COMPARABLE_KEYS_OF_THE_PLATFORM.contains(ReadableKeys.comparable(belowTheId.getFirst()))) {
        continue;
      }
      final var typesWhichRead = readByType
          .entrySet()
          .stream()
          .filter(keysOfType -> UnreadKeys.readsTheRest(keysOfType.getValue().root(), written.steps(), 1))
          .map(Map.Entry::getKey)
          .collect(Collectors.toCollection(TreeSet::new));
      if (typesWhichRead.isEmpty()) {
        continue;
      }
      final var adapterId = written
          .steps()
          .get(idAt);
      final var type = typeOf(adapterTypes, adapterId);
      if ((type != null) && (typesWhichRead.contains(type) || !readByType.containsKey(type))) {
        continue;
      }
      findings.putIfAbsent(
          written.key(),
          finding(written, adapterId, type, String.join(".", belowTheId), typesWhichRead, adapterTypes));
    }
    if (findings.isEmpty()) {
      return Optional.empty();
    }

    return Optional.of(new IllegalStateException(
        """
            %s below an adapter id which does not read %s. Such a key changes nothing. The \
            application would run without the setting you meant, so the start ends here.

              %s"""
            .formatted(
                findings.size() == 1
                    ? "This key stands"
                    : "These %d keys stand".formatted(findings.size()),
                findings.size() == 1
                    ? "it"
                    : "them",
                String.join("\n\n  ", findings.values()))));

  }

  private static String finding(
      final WrittenKey written,
      final String adapterId,
      final String type,
      final String belowTheId,
      final Set<String> typesWhichRead,
      final Map<String, String> adapterTypes) {

    final var origin = written
        .origin()
        .get();
    final var idsWhichRead = adapterTypes
        .entrySet()
        .stream()
        .filter(adapter -> typesWhichRead.contains(adapter.getValue()))
        .map(Map.Entry::getKey)
        .sorted()
        .toList();
    return """
        %s%s
            %s
            At this level, only an adapter of type %s reads it.
            %s"""
        .formatted(
            written.key(),
            origin == null
                ? ""
                : " (%s)".formatted(origin),
            type == null
                ? "No adapter with the id '%s' is configured, so nothing reads '%s' there."
                    .formatted(adapterId, belowTheId)
                : "Adapter '%s' has the type '%s', and that type does not read '%s' there."
                    .formatted(adapterId, type, belowTheId),
            quoted(typesWhichRead, " or "),
            idsWhichRead.isEmpty()
                ? "No adapter of such a type is configured. Remove the key."
                : "Write it below %s, or remove it."
                    .formatted(quoted(idsWhichRead, " or ")));

  }

  private static String quoted(
      final Collection<String> names,
      final String separator) {

    return names
        .stream()
        .map("'%s'"::formatted)
        .collect(Collectors.joining(separator));

  }

  /**
   * The type of an adapter id. An environment variable spells an id without its dashes and in
   * another case, so the spelling is ignored where the exact id is not configured.
   *
   * @return The type, or <code>null</code> if no such adapter is configured
   */
  private static String typeOf(
      final Map<String, String> adapterTypes,
      final String adapterId) {

    final var type = adapterTypes.get(adapterId);
    if (type != null) {
      return type;
    }
    return adapterTypes
        .entrySet()
        .stream()
        .filter(adapter -> ReadableKeys
            .comparable(adapter.getKey())
            .equals(ReadableKeys.comparable(adapterId)))
        .map(Map.Entry::getValue)
        .findFirst()
        .orElse(null);

  }

  /**
   * The step which is the adapter id. It walks down the levels of the tree, because a workflow
   * module or a task may have the id <code>adapters</code>.
   *
   * @return The index, or -1 if the key does not stand below an adapter id
   */
  private static int indexOfTheAdapterId(
      final List<String> steps) {

    if (!MigrationAdapterProperties.PREFIX.equals(steps.getFirst())) {
      return -1;
    }
    for (var index = 1; index + 2 < steps.size(); index += 2) {
      final var map = ReadableKeys.comparable(steps.get(index));
      if ("adapters".equals(map)) {
        return index + 1;
      }
      if (!LEVELS.contains(map)) {
        return -1;
      }
    }
    return -1;

  }

  private static void add(
      final ReadableKeys keys,
      final String pattern) {

    final var steps = stepsOf(pattern);
    var position = keys.root();
    for (final var step : steps.subList(1, steps.size())) {
      if ("**".equals(step)) {
        position.readWithAnythingBelow();
        return;
      }
      position = "*".equals(step)
          ? position.anyKey()
          : position.named(step);
    }
    position.readAsValue();

  }

  private static List<String> stepsOf(
      final String name) {

    final var steps = new ArrayList<String>();
    final var step = new StringBuilder();
    var quoted = false;
    for (final var character : name.toCharArray()) {
      if (character == '"') {
        quoted = !quoted;
      } else if ((character == '.') && !quoted) {
        steps.add(withoutListIndex(step));
        step.setLength(0);
      } else {
        step.append(character);
      }
    }
    steps.add(withoutListIndex(step));
    return List.copyOf(steps);

  }

  private static String withoutListIndex(
      final StringBuilder step) {

    return step
        .toString()
        .replaceFirst("\\[(\\d+|\\*)]$", "");

  }

}
