package io.vanillabp.integration.runtime.config;

import io.quarkus.runtime.configuration.ConfigBuilder;
import io.smallrye.config.SmallRyeConfigBuilder;

/**
 * Leaves the check for unknown keys below <code>vanillabp</code> to the runtime configuration.
 * The build registers this builder for the static-init configuration only.
 * <p>
 * Quarkus builds the configuration twice. The static-init configuration knows only the
 * mappings which a bean injects or which the application declares. The runtime configuration
 * knows every mapping of every extension. SmallRye ends the start for a key which none of the
 * known mappings maps. So when one part injects its mapping of <code>vanillabp</code>, an
 * adapter for example, the static-init configuration knows that one mapping alone. Every key of
 * the platform and of the other adapters then looks unknown there, and the start ends on keys
 * which are correct.
 * <p>
 * The runtime configuration has all mappings, so its answer is the right one. It still ends the
 * start for a key which no part reads. This builder only takes the static-init configuration
 * out of that decision. See decision 155 in the repository's DECISIONS.md.
 */
public class UnknownKeysAreCheckedAtRuntimeInit implements ConfigBuilder {

  /**
   * Quarkus creates it while it builds the static-init configuration. That happens before the
   * CDI container exists.
   */
  public UnknownKeysAreCheckedAtRuntimeInit() {
  }

  /**
   * Tells SmallRye not to report keys below <code>vanillabp</code> which the static-init
   * mappings do not map. The values of those mappings are read as before.
   *
   * @param builder The builder of the static-init configuration
   * @return The same builder
   */
  @Override
  public SmallRyeConfigBuilder configBuilder(
      final SmallRyeConfigBuilder builder) {

    return builder.withMappingIgnore("%s.**".formatted(QuarkusMigrationAdapterProperties.PREFIX));

  }

}
