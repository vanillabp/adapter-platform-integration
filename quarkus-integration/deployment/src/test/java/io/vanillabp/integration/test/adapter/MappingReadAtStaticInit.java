package io.vanillabp.integration.test.adapter;

import java.util.Map;
import java.util.Optional;

import io.quarkus.runtime.annotations.StaticInitSafe;
import io.smallrye.config.ConfigMapping;

/**
 * A mapping of <code>vanillabp</code> in the shape of an adapter's overlay, which a bean
 * injects. Injected, Quarkus puts it into the static-init configuration as well, and there it is
 * the only mapping of <code>vanillabp</code>. Adapters have done exactly that.
 */
@StaticInitSafe
@ConfigMapping(prefix = "vanillabp")
public interface MappingReadAtStaticInit {

  /**
   * The adapter sections, keyed by adapter id.
   *
   * @return The sections which set a key of this mapping
   */
  Map<String, AdapterKeys> adapters();

  /**
   * The one key of an adapter section which this mapping reads.
   */
  interface AdapterKeys {

    /**
     * Where the adapter would connect to.
     *
     * @return The value, or empty where the section does not set it
     */
    Optional<String> connection();

  }

}
