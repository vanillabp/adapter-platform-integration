package io.vanillabp.integration.idempotency;

import java.util.function.Supplier;

import org.springframework.beans.factory.SmartInitializingSingleton;

import io.vanillabp.integration.adapter.migration.config.IdempotencyProperties;
import io.vanillabp.integration.adapter.migration.delivery.TaskDeliveryRetentionCleanup;
import io.vanillabp.integration.adapter.migration.idempotency.IdempotentCallStore;
import io.vanillabp.integration.adapter.migration.idempotency.StoredIdempotentCalls;

/**
 * The {@link io.vanillabp.integration.spi.IdempotentCalls} of a Spring Boot application.
 * <p>
 * The bean is lazy, so it exists only where the application injects it. Spring calls
 * {@link #afterSingletonsInstantiated()} for each singleton which exists by then, and that is where
 * the store gets ready. The DDL must not run while beans are still being built. A bean which is
 * looked up later gets ready at its first call.
 */
public class SpringIdempotentCalls extends StoredIdempotentCalls implements SmartInitializingSingleton {

  /**
   * Built by {@link IdempotentCallsAutoConfiguration}.
   *
   * @param store Where the reservations are kept
   * @param properties The section <code>vanillabp.idempotency</code>
   * @param createSchema Whether VanillaBP creates what the store needs
   * @param cleanupOfTheDeliveryLog The cleanup whose timer deletes the reservations
   */
  public SpringIdempotentCalls(
      final IdempotentCallStore store,
      final IdempotencyProperties properties,
      final boolean createSchema,
      final Supplier<TaskDeliveryRetentionCleanup> cleanupOfTheDeliveryLog) {

    super(store, properties, createSchema, cleanupOfTheDeliveryLog);

  }

  @Override
  public void afterSingletonsInstantiated() {

    start();

  }

}
