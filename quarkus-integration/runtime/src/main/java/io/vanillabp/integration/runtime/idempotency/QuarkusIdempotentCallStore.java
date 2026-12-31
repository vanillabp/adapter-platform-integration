package io.vanillabp.integration.runtime.idempotency;

import io.vanillabp.integration.adapter.migration.delivery.TaskDeliveryRetentionCleanup;
import io.vanillabp.integration.adapter.migration.idempotency.IdempotentCallStore;
import io.vanillabp.integration.runtime.config.QuarkusMigrationAdapterProperties;
import io.vanillabp.integration.runtime.processservice.PlatformDefaultStore;

/**
 * One store for the keys of the application's calls, as the extension registers it. The class for
 * MongoDB is only there where the MongoDB client is, so {@link IdempotentCallsProducer} asks this
 * interface and names no class.
 */
public interface QuarkusIdempotentCallStore extends PlatformDefaultStore {

  /**
   * Builds the store of the core.
   *
   * @param properties The configuration
   * @return The store
   */
  IdempotentCallStore create(
      QuarkusMigrationAdapterProperties.IdempotencyProperties properties);

  /**
   * The cleanup of the delivery log next to this store. Its timer deletes the keys too.
   *
   * @return The cleanup, <code>null</code> where that log did not start
   */
  TaskDeliveryRetentionCleanup cleanup();

}
