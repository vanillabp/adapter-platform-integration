package io.vanillabp.migration.test.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.vanillabp.integration.adapter.migration.config.AdapterConfigProperties;
import io.vanillabp.integration.adapter.migration.config.AdapterProperties;
import io.vanillabp.integration.adapter.migration.config.KeysBelowAdapterIds;
import io.vanillabp.integration.adapter.migration.config.KeysBelowAdapterIds.WrittenKey;
import io.vanillabp.integration.adapter.spi.AdapterConfigurationKeys;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * The rule about keys below an adapter id, with three adapter types: an engine, a second type
 * which was derived from it and reads the same keys, and a cluster which shares one key with
 * both. The tests of the platforms hold the way from a configuration to the message.
 */
@ExtendWith(SuppressOutputExtension.class)
public class KeysBelowAdapterIdsTest {

  private static final Map<String, String> TYPES = Map
      .of(
          "e1", "engine",
          "d1", "derived",
          "my-cluster", "cluster",
          "old", "built-before");

  private static final List<String> KEYS_OF_THE_ENGINE = Stream
      .of(
          AdapterConfigurationKeys.atTheAdapter("job-executor.lock-time", "plugins.*.properties.**", "allow-list[*]"),
          AdapterConfigurationKeys.atTheAdapter("tenant-id"),
          AdapterConfigurationKeys.atAWorkflowModule("tenant-id"),
          AdapterConfigurationKeys.atATask("only-at-a-task"))
      .flatMap(List::stream)
      .toList();

  private static final List<AdapterConfigurationKeys> READ = List
      .of(
          AdapterConfigurationKeys.of("engine", KEYS_OF_THE_ENGINE),
          AdapterConfigurationKeys.of("derived", KEYS_OF_THE_ENGINE),
          // keys of an add-on, in an object of its own
          AdapterConfigurationKeys.of("derived", AdapterConfigurationKeys.atTheAdapter("skip-locked")),
          AdapterConfigurationKeys.of("cluster", AdapterConfigurationKeys.atEveryLevel("tenant-id", "job-timeout")));

  private static String messageAbout(
      final String... keys) {

    return KeysBelowAdapterIds
        .refusal(
            TYPES,
            READ,
            Arrays
                .stream(keys)
                .map(key -> WrittenKey.of(key, () -> null))
                .toList())
        .map(Throwable::getMessage)
        .orElse("");

  }

  @Test
  @DisplayName("A key which two other types read ends the start below the id of a third one")
  public void aKeyTwoOtherTypesRead() {

    assertEquals(
        """
            This key stands below an adapter id which does not read it. Such a key changes nothing. The \
            application would run without the setting you meant, so the start ends here.

              vanillabp.adapters.my-cluster.job-executor.lock-time
                Adapter 'my-cluster' has the type 'cluster', and that type does not read 'job-executor.lock-time' there.
                At this level, only an adapter of type 'derived' or 'engine' reads it.
                Write it below 'd1' or 'e1', or remove it.""",
        messageAbout("vanillabp.adapters.my-cluster.job-executor.lock-time").strip());

  }

  @ParameterizedTest
  @ValueSource(strings = {
      "vanillabp.adapters.e1.job-executor.lock-time", "vanillabp.adapters.e1.jobExecutor.lockTime", "vanillabp.adapters.e1.plugins.\"my.Plugin\".properties.a.b.c", "vanillabp.adapters.e1.allow-list[0]", "vanillabp.adapters.d1.skip-locked", "vanillabp.adapters.my-cluster.tenant-id", "vanillabp.workflow-modules.adapters.adapters.e1.tenant-id", "vanillabp.workflow-modules.m.workflows.w.tasks.t.adapters.e1.only-at-a-task", "vanillabp.workflow-modules.m.workflows.w.tasks.t.adapters.my-cluster.job-timeout"
  })
  @DisplayName("A key which the type of the id reads is fine, however it is spelled")
  public void aKeyTheTypeReads(
      final String key) {

    assertEquals("", messageAbout(key));

  }

  @ParameterizedTest
  @ValueSource(strings = {
      "vanillabp.adapters.e1.type", "vanillabp.adapters.my-cluster.extensions.reporting.anything", "vanillabp.adapters.my-cluster.cockpit.key-of-an-extension", "vanillabp.workflow-modules.m.resources-location", "vanillabp.outbox.adapters.my-cluster.skip-locked", "vanillabp.adapters.my-cluster", "spring.adapters.my-cluster.skip-locked"
  })
  @DisplayName("A key which no adapter type names is left to the other checks")
  public void aKeyNoAdapterNames(
      final String key) {

    assertEquals("", messageAbout(key));

  }

  @Test
  @DisplayName("Below the id of an adapter which names no keys, every key is left alone")
  public void anAdapterWhichNamesNoKeys() {

    assertEquals("", messageAbout("vanillabp.adapters.old.job-executor.lock-time"));

  }

  @Test
  @DisplayName("A key at a level where its own type does not read it is refused, if another type reads it there")
  public void theLevelCounts() {

    final var message = messageAbout("vanillabp.workflow-modules.m.workflows.w.adapters.e1.tenant-id");

    assertTrue(message.contains("Adapter 'e1' has the type 'engine', and that type does not read 'tenant-id' there."),
        message);
    assertTrue(message.contains("only an adapter of type 'cluster' reads it."), message);

  }

  @Test
  @DisplayName("Below an id nobody configured, the message says that there is no such adapter")
  public void anIdNobodyConfigured() {

    final var message = messageAbout("vanillabp.adapters.typo.tenant-id");

    assertTrue(message.contains("No adapter with the id 'typo' is configured, so nothing reads 'tenant-id' there."),
        message);
    assertTrue(message.contains("Write it below 'd1' or 'e1' or 'my-cluster', or remove it."), message);

  }

  @Test
  @DisplayName("Where no adapter of the reading type is configured, the message says to remove the key")
  public void noAdapterOfTheReadingType() {

    final var message = KeysBelowAdapterIds
        .refusal(
            Map.of("my-cluster", "cluster"),
            READ,
            List.of(WrittenKey.of("vanillabp.adapters.my-cluster.skip-locked", () -> "application.yaml:7")))
        .orElseThrow()
        .getMessage();

    assertTrue(message.contains("vanillabp.adapters.my-cluster.skip-locked (application.yaml:7)"), message);
    assertTrue(message.contains("No adapter of such a type is configured. Remove the key."), message);

  }

  @Test
  @DisplayName("An environment variable spells the id without dashes, and still finds its type")
  public void theIdAsAnEnvironmentVariableSpellsIt() {

    assertEquals("", messageAbout("vanillabp.adapters.mycluster.job-timeout"));
    assertTrue(messageAbout("vanillabp.adapters.mycluster.skiplocked").contains("has the type 'cluster'"));

  }

  @Test
  @DisplayName("All keys are named in one message")
  public void allKeysInOneMessage() {

    final var message = messageAbout(
        "vanillabp.adapters.my-cluster.skip-locked",
        "vanillabp.adapters.e1.skip-locked");

    assertTrue(message.startsWith("These 2 keys stand below an adapter id which does not read them."), message);
    assertTrue(message.contains("vanillabp.adapters.my-cluster.skip-locked"), message);
    assertTrue(message.contains("vanillabp.adapters.e1.skip-locked"), message);

  }

  @Test
  @DisplayName("Every key the platform binds in an adapter section is left alone, also if an adapter names it")
  public void theKeysOfThePlatform() {

    final var keys = Stream
        .of(AdapterProperties.class, AdapterConfigProperties.class)
        .flatMap(type -> Arrays.stream(type.getDeclaredFields()))
        .filter(field -> !Modifier.isStatic(field.getModifiers()) && !field.isSynthetic())
        .map(field -> field
            .getName()
            .replaceAll("([A-Z])", "-$1")
            .toLowerCase())
        .toList();
    assertTrue(keys.contains("resources-location"), keys.toString());

    keys
        .forEach(key -> assertEquals(
            "",
            KeysBelowAdapterIds
                .refusal(
                    TYPES,
                    List
                        .of(
                            AdapterConfigurationKeys.of("engine", AdapterConfigurationKeys.atTheAdapter(key)),
                            AdapterConfigurationKeys.of("cluster", List.of())),
                    List.of(WrittenKey.of("vanillabp.adapters.my-cluster.%s".formatted(key), () -> null)))
                .map(Throwable::getMessage)
                .orElse("")));

  }

}
