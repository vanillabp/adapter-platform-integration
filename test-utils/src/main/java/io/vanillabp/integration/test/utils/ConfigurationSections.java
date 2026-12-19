package io.vanillabp.integration.test.utils;

import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The rule a build can check about the configuration classes below <code>vanillabp</code>:
 * every type of VanillaBP there is a section, never a single value.
 * <p>
 * On Spring Boot a user may write a section as <code>{}</code> and set its keys in another
 * property source. The platform keeps those keys by binding every type whose package starts
 * with <code>io.vanillabp.</code> as a section. It skips the value at the section's own
 * name and reads the keys below it. A type of VanillaBP which is a single value has no keys
 * below it, so it would lose what the user wrote. So a single value is a JDK type or an enum,
 * and enums are left out of the rule. The platform and every adapter follow this today. A
 * sentence in the guide for adapter authors states it. This check is what makes a build fail
 * when somebody breaks it.
 * <p>
 * The check walks the classes the way the binder walks them. A property is a public setter
 * with one parameter, or a component of a record. It looks into the values of a map, the
 * elements of a collection and the components of an array. It goes down into each type of
 * VanillaBP it reaches, and it reports such a type when it is a single value:
 * <ul>
 * <li>it has no property at all, so nothing can be bound below it, or</li>
 * <li>it can be built from one string, by a public constructor or by a public static
 * <code>valueOf</code>, <code>of</code>, <code>from</code> or <code>parse</code>. This is
 * how the binder turns a single value into an object.</li>
 * </ul>
 * A type of the JDK or of a library is neither checked nor walked into. A converter which an
 * application registers itself cannot be seen by reading a class. That case is not covered.
 */
public final class ConfigurationSections {

  private static final String TYPES_OF_VANILLABP = "io.vanillabp.";

  private static final Set<String> FACTORY_METHODS = Set.of("valueOf", "of", "from", "parse");

  /**
   * What the check found: a type of VanillaBP which the configuration binds as a single
   * value.
   *
   * @param path Where the walk met the type, for example
   *          <code>MyAdapterProperties.adapters[*].timeout</code>
   * @param type The type
   * @param reason Why it counts as a single value
   */
  public record SingleValue(String path, Class<?> type, String reason) {
  }

  private ConfigurationSections() {
  }

  /**
   * The types of VanillaBP below the given configuration classes which are bound as a
   * single value.
   *
   * @param propertiesClasses The classes bound below <code>vanillabp</code>, for example the
   *          overlay class of an adapter
   * @return What was found, in the order the walk met it
   */
  public static List<SingleValue> singleValuesOfVanillaBp(
      final Class<?>... propertiesClasses) {

    return walk(propertiesClasses).singleValues;

  }

  /**
   * The sections the walk went into. A test asserts on a few of them, so a walk which stops
   * early shows up. Otherwise it would find nothing and look like a configuration which
   * follows the rule.
   *
   * @param propertiesClasses The classes bound below <code>vanillabp</code>
   * @return Every type of VanillaBP the walk treated as a section, the given ones included
   */
  public static Set<Class<?>> sectionsOf(
      final Class<?>... propertiesClasses) {

    return walk(propertiesClasses).sections;

  }

  /**
   * The message of a failing check: which types, and what to do about them.
   *
   * @param offenders What {@link #singleValuesOfVanillaBp(Class...)} returned
   * @return A message naming every offending type
   */
  public static String describeSingleValues(
      final Collection<SingleValue> offenders) {

    return """
        %d type(s) of VanillaBP are bound as a single value below 'vanillabp':
        %s
        The platform binds every type from 'io.vanillabp.' as a section, so a single value of \
        such a type loses what the user wrote. Use a JDK type or an enum for a single value. \
        A section has setters or is a record, and it cannot be built from one string."""
        .formatted(
            offenders.size(),
            offenders
                .stream()
                .map(offender -> "  %s: %s %s".formatted(
                    offender.path(), offender.type().getName(), offender.reason()))
                .collect(Collectors.joining("\n")));

  }

  private static Walk walk(
      final Class<?>... propertiesClasses) {

    final var walk = new Walk();
    for (final var propertiesClass : propertiesClasses) {
      walk.section(propertiesClass.getSimpleName(), propertiesClass);
    }
    return walk;

  }

  /** The state of one walk, so a type reached twice is looked at once. */
  private static final class Walk {

    private final Set<Class<?>> sections = new LinkedHashSet<>();

    private final Set<Class<?>> judged = new LinkedHashSet<>();

    private final List<SingleValue> singleValues = new ArrayList<>();

    private void section(
        final String path,
        final Class<?> type) {

      if (!sections.add(type)) {
        return;
      }
      propertiesOf(type).forEach((
          name,
          propertyType) -> value(path
              + "."
              + name, propertyType));

    }

    private void value(
        final String path,
        final Type type) {

      switch (type) {
        case final Class<?> plain when plain.isArray() -> value(path
            + "[*]", plain.getComponentType());
        case final Class<?> plain -> judge(path, plain);
        case final ParameterizedType parameterized -> {
          final var raw = (Class<?>) parameterized.getRawType();
          final var arguments = parameterized.getActualTypeArguments();
          if (Map.class.isAssignableFrom(raw)) {
            // the key of a map is an id the user writes, so only the value can be a section
            value(path
                + "[*]", arguments[arguments.length - 1]);
          } else if (raw.getName().startsWith(TYPES_OF_VANILLABP)) {
            judge(path, raw);
          } else {
            Arrays.stream(arguments).forEach(argument -> value(path
                + "[*]", argument));
          }
        }
        case final GenericArrayType array -> value(path
            + "[*]", array.getGenericComponentType());
        case final WildcardType wildcard -> Arrays
            .stream(wildcard.getUpperBounds())
            .forEach(bound -> value(path, bound));
        case final TypeVariable<?> variable -> Arrays
            .stream(variable.getBounds())
            .forEach(bound -> value(path, bound));
        default -> {
          // no other kind of type stands in a property
        }
      }

    }

    private void judge(
        final String path,
        final Class<?> type) {

      if (!type.getName().startsWith(TYPES_OF_VANILLABP) || type.isEnum()) {
        return;
      }
      if (!judged.add(type)) {
        // looked at already, where the walk met it first
        return;
      }
      final var reason = whyASingleValue(type);
      if (reason != null) {
        singleValues.add(new SingleValue(path, type, reason));
        return;
      }
      section(path, type);

    }

  }

  /**
   * @param type A type of VanillaBP which is not an enum
   * @return Why the binder takes it as a single value, or <code>null</code> where it is a
   *         section
   */
  private static String whyASingleValue(
      final Class<?> type) {

    for (final var constructor : type.getConstructors()) {
      if ((constructor.getParameterCount() == 1) && isAString(constructor.getParameterTypes()[0])) {
        return "has a public constructor which takes one string";
      }
    }
    for (final var method : type.getMethods()) {
      if (Modifier.isStatic(method.getModifiers()) && FACTORY_METHODS
          .contains(method.getName()) && (method.getParameterCount() == 1) && isAString(
              method.getParameterTypes()[0]) && type.isAssignableFrom(method.getReturnType())) {
        return "has a public static %s which takes one string".formatted(method.getName());
      }
    }
    if (propertiesOf(type).isEmpty()) {
      return "has no setter and is no record, so no key can be bound below it";
    }
    return null;

  }

  private static boolean isAString(
      final Class<?> type) {

    return (type == String.class) || (type == CharSequence.class);

  }

  /**
   * @param type A section
   * @return The properties the binder can write, by name, each with its declared type
   */
  private static Map<String, Type> propertiesOf(
      final Class<?> type) {

    final var properties = new LinkedHashMap<String, Type>();
    if (type.isRecord()) {
      for (final var component : type.getRecordComponents()) {
        properties.put(component.getName(), component.getGenericType());
      }
      return properties;
    }
    Arrays
        .stream(type.getMethods())
        .filter(method -> !Modifier.isStatic(method.getModifiers()))
        .filter(method -> method.getName().startsWith("set") && (method.getName().length() > 3))
        .filter(method -> method.getParameterCount() == 1)
        .sorted((
            one,
            other) -> one.getName().compareTo(other.getName()))
        .forEach(setter -> properties.putIfAbsent(
            Character.toLowerCase(setter.getName().charAt(3)) + setter.getName().substring(4),
            setter.getGenericParameterTypes()[0]));
    return properties;

  }

}
