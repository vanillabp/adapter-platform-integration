package io.vanillabp.integration.runtime.config;

import java.util.ArrayList;

import org.eclipse.microprofile.config.ConfigProvider;

import io.quarkus.runtime.StartupEvent;
import io.smallrye.config.ConfigValue;
import io.smallrye.config.SmallRyeConfig;
import io.vanillabp.integration.adapter.migration.config.KeysBelowAdapterIds;
import io.vanillabp.integration.adapter.migration.config.MigrationAdapterProperties;
import io.vanillabp.integration.adapter.spi.AdapterConfigurationKeys;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.interceptor.Interceptor;

/**
 * Ends the start for a key below an adapter id whose type does not read it, see
 * {@link KeysBelowAdapterIds}.
 * <p>
 * SmallRye ends the start for a key which no mapping knows. It accepts a key as soon as ONE
 * mapping knows it. The mapping of an adapter covers every adapter id, because the ids are not
 * known when the application is built. So this check comes on top. The mappings stay as they
 * are.
 */
@ApplicationScoped
public class KeysBelowAdapterIdsCheck {

  /**
   * Priority of the {@link StartupEvent} observer. It runs before the delivery logs, the checks
   * of the process services and the deployment. A misplaced key may be the cause of what those
   * would report.
   */
  static final int STARTUP_PRIORITY = Interceptor.Priority.APPLICATION + 300;

  /**
   * The CDI container creates it, because the platform's build step told it about this class.
   */
  public KeysBelowAdapterIdsCheck() {
  }

  /**
   * Runs the check once, when the application starts.
   *
   * @param event The startup event observed
   * @param properties The configuration of the platform, which knows the type of each id
   * @param keysOfTheAdapters What the adapters say about the keys they read
   * @throws IllegalStateException If a key stands below an id whose type does not read it
   */
  void onStart(
      @Observes
      @Priority(STARTUP_PRIORITY) final StartupEvent event,
      final MigrationAdapterProperties properties,
      @Any final Instance<AdapterConfigurationKeys> keysOfTheAdapters) {

    final var config = ConfigProvider
        .getConfig()
        .unwrap(SmallRyeConfig.class);
    final var writtenKeys = new ArrayList<KeysBelowAdapterIds.WrittenKey>();
    for (final var name : config.getPropertyNames()) {
      if (name.startsWith("%s.".formatted(MigrationAdapterProperties.PREFIX))) {
        writtenKeys.add(KeysBelowAdapterIds.WrittenKey.of(name, () -> originOf(config.getConfigValue(name))));
      }
    }
    KeysBelowAdapterIds
        .refusal(
            properties.adapterTypes(),
            keysOfTheAdapters
                .stream()
                .toList(),
            writtenKeys)
        .ifPresent(refusal -> {
          throw refusal;
        });

  }

  /** The configuration source of a key, with the line where the source knows it. */
  private static String originOf(
      final ConfigValue value) {

    return value.getConfigSourceName() == null
        ? null
        : value.getLocation();

  }

}
