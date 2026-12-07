package io.vanillabp.integration.config;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.boot.context.properties.ConfigurationPropertiesBindHandlerAdvisor;
import org.springframework.boot.context.properties.bind.AbstractBindHandler;
import org.springframework.boot.context.properties.bind.BindContext;
import org.springframework.boot.context.properties.bind.BindHandler;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;

import io.vanillabp.integration.adapter.migration.config.IsoDuration;
import io.vanillabp.integration.adapter.migration.config.MigrationAdapterProperties;
import io.vanillabp.integration.adapter.migration.config.TimeKeys;

/**
 * Reads the keys of the core model which hold a time as text, and lets
 * {@link IsoDuration} check them before Spring Boot converts them.
 * <p>
 * Spring Boot would read <code>1500</code> as milliseconds and <code>5s</code> as five
 * seconds, while Quarkus reads <code>1500</code> as seconds. So such a value never reaches
 * Spring Boot's conversion: the bind handler skips the key, writes down what is wrong, and
 * the core model keeps its default. {@link #check()} ends the start with all of them at once,
 * before the core checks the rest of the configuration (see decision 156 in the repository's
 * DECISIONS.md). A value written as an ISO-8601 duration is bound as before.
 * <p>
 * Only the binding of the core model ({@link MigrationAdapterProperties} and its
 * subclasses) is touched. The overlay classes of adapters and extensions bind their own keys
 * which hold a time, and every other binding of the application stays as it is. So
 * <code>server.servlet.session.timeout: 30m</code> still works.
 * <p>
 * The advisor runs first, so its handler is the innermost one. The handler of
 * {@link UnreadKeysCheck} wraps it and counts a skipped key as read: it was read, and
 * refused.
 */
public final class TimesWrittenAsIsoDurations implements ConfigurationPropertiesBindHandlerAdvisor, Ordered {

  /** What is wrong, by the key as it was written. A key bound twice is reported once. */
  private final Map<String, String> problems = new ConcurrentHashMap<>();

  private final Environment environment;

  /**
   * Built once per application context by the platform's auto-configuration.
   *
   * @param environment Where the values of the keys are found, placeholders included
   */
  public TimesWrittenAsIsoDurations(
      final Environment environment) {

    this.environment = environment;

  }

  @Override
  public BindHandler apply(
      final BindHandler bindHandler) {

    return new SkipsTimesWhichAreNoIsoDurations(bindHandler, environment, problems);

  }

  @Override
  public int getOrder() {

    return Ordered.HIGHEST_PRECEDENCE;

  }

  /**
   * A bind handler for a {@code Binder} which binds the core model directly from the
   * environment, before the configuration-properties beans exist. It skips a time which is no
   * ISO-8601 duration as well, so Spring Boot's conversion neither accepts nor refuses it
   * there. It does not report anything: the binding of the configuration-properties bean
   * reports the same values a moment later.
   *
   * @param parent The handler to pass everything else on to
   * @param environment Where the values of the keys are found
   * @return The bind handler
   */
  public static BindHandler skipping(
      final BindHandler parent,
      final Environment environment) {

    return new SkipsTimesWhichAreNoIsoDurations(parent, environment, new ConcurrentHashMap<>());

  }

  /**
   * Ends the start if a key of the core model which holds a time was not written as an
   * ISO-8601 duration. The bean method which builds the {@link MigrationAdapterProperties}
   * bean calls it before the core checks the configuration.
   *
   * @throws IllegalStateException Naming every such key and what to write instead
   */
  public void check() {

    if (problems.isEmpty()) {
      return;
    }
    throw IsoDuration.refusal(List.copyOf(problems.values()));

  }

  /**
   * The handler of one binding. Spring Boot asks the advisor for a new one per
   * configuration-properties class, so it learns at its first key whether it binds the core
   * model.
   */
  private static final class SkipsTimesWhichAreNoIsoDurations extends AbstractBindHandler {

    private final Environment environment;

    private final Map<String, String> problems;

    private Boolean bindsTheCoreModel;

    private SkipsTimesWhichAreNoIsoDurations(
        final BindHandler parent,
        final Environment environment,
        final Map<String, String> problems) {

      super(parent);
      this.environment = environment;
      this.problems = problems;

    }

    @Override
    public <T> Bindable<T> onStart(
        final ConfigurationPropertyName name,
        final Bindable<T> target,
        final BindContext context) {

      if (bindsTheCoreModel == null) {
        final var type = target
            .getType()
            .resolve();
        bindsTheCoreModel = (type != null) && MigrationAdapterProperties.class.isAssignableFrom(type);
      }
      if (!bindsTheCoreModel || (name.getNumberOfElements() == 0) || !Duration.class.equals(target
          .getType()
          .resolve())) {
        return super.onStart(name, target, context);
      }
      final var text = textOf(name, context);
      if (text == null) {
        return super.onStart(name, target, context);
      }
      final var key = UnreadKeysCheck.printed(name);
      final var lastStep = name.getLastElement(ConfigurationPropertyName.Form.DASHED);
      final var problem = TimeKeys.whatIsWrongWith(key, lastStep, text);
      if (problem.isEmpty()) {
        return super.onStart(name, target, context);
      }
      problems.put(key, problem.get());
      // not bound: Spring Boot's conversion must neither accept nor refuse the value
      return null;

    }

    /**
     * The value as it was written, with its placeholders resolved, in the same order of
     * property sources which Spring Boot reads.
     *
     * @return The text, or <code>null</code> if no property source has the key
     */
    private String textOf(
        final ConfigurationPropertyName name,
        final BindContext context) {

      for (final var source : context.getSources()) {
        final var property = source.getConfigurationProperty(name);
        if (property == null) {
          continue;
        }
        final var value = new PropertySourcesPlaceholdersResolver(environment).resolvePlaceholders(property
            .getValue());
        return value == null
            ? null
            : value.toString();
      }
      return null;

    }

  }

}
