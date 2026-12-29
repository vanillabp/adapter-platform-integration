package io.vanillabp.integration.test.adapter;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import io.quarkus.arc.Unremovable;
import io.quarkus.runtime.annotations.StaticInitSafe;
import io.smallrye.config.ConfigMapping;
import io.vanillabp.integration.adapter.spi.AdapterConfigurationKeys;
import io.vanillabp.integration.adapter.spi.MigratableProcessService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.enterprise.inject.Vetoed;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * What three adapter types bind and name: the adapter <code>dummy</code>, an engine, and a type
 * derived from that engine which reads the same key.
 */
@ApplicationScoped
public class KeysOfThreeAdapterTypes {

  /** The injection registers the mapping. An extension does that with a build step. */
  @Inject
  Overlay overlay;

  /** One mapping instead of three. SmallRye only cares that some mapping knows a key. */
  @StaticInitSafe
  @ConfigMapping(prefix = "vanillabp")
  public interface Overlay {

    Map<String, AdapterKeys> adapters();

  }

  public interface AdapterKeys {

    Optional<String> connection();

    Optional<JobExecutor> jobExecutor();

  }

  public interface JobExecutor {

    Optional<Integer> lockTime();

  }

  @Produces
  @Singleton
  AdapterConfigurationKeys keysOfTheDummy() {

    return AdapterConfigurationKeys.of("dummy", AdapterConfigurationKeys.atTheAdapter("connection"));

  }

  @Produces
  @Singleton
  AdapterConfigurationKeys keysOfTheEngine() {

    return AdapterConfigurationKeys.of("engine", AdapterConfigurationKeys.atTheAdapter("job-executor.lock-time"));

  }

  @Produces
  @Singleton
  AdapterConfigurationKeys keysOfTheDerivedEngine() {

    return AdapterConfigurationKeys.of("derived", AdapterConfigurationKeys.atTheAdapter("job-executor.lock-time"));

  }

  /** The process services of both engine types. The election needs one per adapter id. */
  @Produces
  @Singleton
  @Unremovable
  List<MigratableProcessService<Object>> processServicesOfTheEngines() {

    return List.of(new EngineProcessService("e1"), new EngineProcessService("d1"));

  }

  @Vetoed
  public static class EngineProcessService extends TestMigratableProcessService {

    private final String adapterId;

    EngineProcessService(
        final String adapterId) {

      this.adapterId = adapterId;

    }

    @Override
    public String getAdapterId() {

      return adapterId;

    }

  }

}
