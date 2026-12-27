package io.vanillabp.integration.test.utils;

import static io.vanillabp.integration.test.utils.PublishedPoms.chainOfParents;
import static io.vanillabp.integration.test.utils.PublishedPoms.childOf;
import static io.vanillabp.integration.test.utils.PublishedPoms.dependenciesOf;
import static io.vanillabp.integration.test.utils.PublishedPoms.projectOf;
import static io.vanillabp.integration.test.utils.PublishedPoms.textOfChild;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.w3c.dom.Comment;
import org.w3c.dom.Element;

/**
 * The versions which a repository pins for modules of both platforms, compared with the
 * versions which Spring Boot and Quarkus manage.
 * <p>
 * A module which runs on Spring Boot and on Quarkus inherits the BOM of neither. A BOM
 * (bill of materials) is the list of library versions a platform publishes. So such a
 * module pins its versions itself, and each pin is the older of the two versions which the
 * platforms manage. The code then uses only API which both versions have. Where only one
 * platform manages a library, the pin is that version.
 * <p>
 * Renovate leaves these pins alone, because it would raise them past the older BOM. So
 * nothing else notices when a framework update moves a version in one of the BOMs and the
 * pin no longer fits. This check does.
 * <p>
 * Who calls this: every VanillaBP repository with modules for both platforms, from one
 * test class of its own. The caller names two kinds of files, relative to the root of the
 * repository:
 * <ul>
 * <li>The parent POM of the Spring Boot modules and the parent POM of the Quarkus modules.
 * Each imports the BOM of its platform. What else it manages counts as well, because the
 * modules below it get that version too. A property may stand in a POM above it.</li>
 * <li>The POMs which hold the shared pins.</li>
 * </ul>
 * <p>
 * Read are the entries of a {@code dependencyManagement}, the BOMs it imports, and the
 * versions written at a dependency itself. Profiles are not read.
 * <p>
 * Some pins are newer than the older BOM on purpose, for example for a security fix. Such
 * a pin says so in a comment inside its own {@code dependency} element, with the reason:
 *
 * <pre>{@code
 * <dependency>
 *   <!-- shared-version-exception: the older version has a known vulnerability. Remove this
 *        when Quarkus manages 4.2.22 or newer. -->
 *   <groupId>io.netty</groupId>
 * }</pre>
 *
 * The exception stands at the pin and not in the test, so that the reason and the version
 * are read and changed together. An exception which is no longer needed is reported.
 * <p>
 * The BOMs are read from the local Maven repository. The other way is to let each platform
 * parent write its effective POM during the build. That needs an extra plugin run in every
 * repository, and the test fails when that parent was not built in the same run. The local
 * repository always has the BOMs: Maven reads the POMs of all modules, imports included,
 * before it builds the first one.
 */
public final class SharedVersions {

  /** Opens the comment which explains why a pin is not the older of the two versions. */
  public static final String EXCEPTION_MARKER = "shared-version-exception:";

  private static final Pattern A_PROPERTY = Pattern.compile("\\$\\{([^}]+)}");

  private static final Pattern PART_OF_A_VERSION = Pattern.compile("\\d+|[a-zA-Z]+");

  /** More lines than this about one imported BOM say nothing new. */
  private static final int LIBRARIES_NAMED_PER_IMPORT = 3;

  private final Path repositoryRoot;

  private final List<Path> localMavenRepositories;

  private final Map<String, String> springBoot;

  private final Map<String, String> quarkus;

  private SharedVersions(
      final Path repositoryRoot,
      final List<Path> localMavenRepositories,
      final String springBootParent,
      final String quarkusParent) {

    this.repositoryRoot = repositoryRoot;
    this.localMavenRepositories = localMavenRepositories;
    this.springBoot = versionsManagedBy(springBootParent);
    this.quarkus = versionsManagedBy(quarkusParent);

  }

  /**
   * The shared versions of the repository the running test belongs to. The root of the
   * repository and the local Maven repository are found without any configuration.
   *
   * @param springBootParent The parent POM of the Spring Boot modules, relative to the root
   *          of the repository, for example {@code spring-boot-parent/pom.xml}
   * @param quarkusParent The parent POM of the Quarkus modules, for example
   *          {@code quarkus/pom.xml}
   * @return The versions of both platforms, ready to be compared with the shared pins
   * @throws AssertionError If one of the two POMs is missing or manages nothing, or if a BOM
   *           is not in the local Maven repository
   */
  public static SharedVersions ofTheRepositoryUnderTest(
      final String springBootParent,
      final String quarkusParent) {

    return new SharedVersions(
        PublishedPoms
            .repositoryRootOfTheRunningTest(), localMavenRepositoriesOfThisBuild(), springBootParent, quarkusParent);

  }

  /** The same for a repository and a local Maven repository which a test wrote itself. */
  static SharedVersions ofTheRepositoryAt(
      final Path repositoryRoot,
      final Path localMavenRepository,
      final String springBootParent,
      final String quarkusParent) {

    return new SharedVersions(
        repositoryRoot.toAbsolutePath().normalize(), List.of(localMavenRepository), springBootParent, quarkusParent);

  }

  /**
   * Asserts that each version pinned in the given POMs is the older of the two versions
   * which the platforms manage, or the only one where one platform does not manage the
   * library.
   * <p>
   * An entry of a {@code dependencyManagement} which neither platform manages is reported
   * too. No BOM can tell its version, so it belongs into the root POM. A version written at
   * a dependency itself, and a BOM imported by a shared POM, are compared only where a
   * platform manages the library. A shared POM names VanillaBP's own artifacts that way.
   *
   * @param pomsWithSharedPins The POMs which hold the shared pins, relative to the root of
   *          the repository
   * @throws AssertionError If a pin does not fit, if an exception is not needed or has no
   *           reason, or if one of the POMs pins nothing
   */
  public void areTheOlderOnesOfBothPlatforms(
      final String... pomsWithSharedPins) {

    if (pomsWithSharedPins.length == 0) {
      throw new AssertionError("Name at least one POM which holds shared pins.");
    }

    final var findings = new ArrayList<String>();
    for (final var pom : pomsWithSharedPins) {
      final var pins = pinsOf(pom);
      if (pins.isEmpty()) {
        findings
            .add("  %s pins no version. Take it out of the list which this test names."
                .formatted(pom));
      }
      for (final var pin : pins) {
        collectFindings(pom, pin, findings);
      }
    }

    if (findings.isEmpty()) {
      return;
    }

    throw new AssertionError(
        ("A version which modules of both platforms share does not fit the platforms:\n"
            + "%s\n"
            + "Such a module runs on Spring Boot and on Quarkus, so it takes the older of the two "
            + "versions. A newer one would give its code API which the other platform does not "
            + "have. If a pin has to be another version on purpose, write the reason as a comment "
            + "into its <dependency> element, and start the comment with '%s'.")
            .formatted(String.join("\n", findings), EXCEPTION_MARKER));

  }

  /** One pin, and the versions of libraries it decides. An imported BOM decides several. */
  private record Pin(
                     String coordinate,
                     boolean aPlatformHasToManageIt,
                     Map<String, String> versions,
                     String exception) {
  }

  private void collectFindings(
      final String pom,
      final Pin pin,
      final List<String> findings) {

    final var mismatches = new ArrayList<String>();
    pin
        .versions()
        .forEach((
            library,
            pinned) -> {
          final var ofSpringBoot = springBoot.get(library);
          final var ofQuarkus = quarkus.get(library);
          final var expected = Stream
              .of(ofSpringBoot, ofQuarkus)
              .filter(Objects::nonNull)
              .min(SharedVersions::compareVersions);
          if (expected.isEmpty()) {
            if (pin.aPlatformHasToManageIt()) {
              mismatches
                  .add("%s is pinned, but neither platform manages it. Move it to the root POM."
                      .formatted(library));
            }
          } else if (compareVersions(pinned, expected.get()) != 0) {
            mismatches
                .add("%s is %s, but it has to be %s (Spring Boot manages %s, Quarkus manages %s)"
                    .formatted(library, pinned, expected.get(), orNone(ofSpringBoot), orNone(ofQuarkus)));
          }
        });

    if (pin.exception() == null) {
      mismatches
          .stream()
          .limit(LIBRARIES_NAMED_PER_IMPORT)
          .forEach(mismatch -> findings.add("  %s: %s".formatted(where(pom, pin), mismatch)));
      if (mismatches.size() > LIBRARIES_NAMED_PER_IMPORT) {
        findings
            .add("  %s: and %d more libraries of this BOM"
                .formatted(where(pom, pin), mismatches.size() - LIBRARIES_NAMED_PER_IMPORT));
      }
    } else if (mismatches.isEmpty()) {
      findings
          .add("  %s: %s fits both platforms, so its exception is no longer needed. Remove the comment '%s'."
              .formatted(pom, pin.coordinate(), EXCEPTION_MARKER));
    } else if (pin.exception().isEmpty()) {
      findings
          .add("  %s: the exception at %s gives no reason. Write it after '%s'."
              .formatted(pom, pin.coordinate(), EXCEPTION_MARKER));
    }

  }

  /** The file, and for a library which an import brings also the import. */
  private static String where(
      final String pom,
      final Pin pin) {

    return pin
        .versions()
        .containsKey(pin.coordinate())
            ? pom
            : "%s, import of %s".formatted(pom, pin.coordinate());

  }

  private static String orNone(
      final String version) {

    return version == null
        ? "none"
        : version;

  }

  /** The pins which one POM writes itself, in the order of the file. */
  private List<Pin> pinsOf(
      final String pom) {

    final var file = fileInTheRepository(pom);
    final var project = projectOf(file);
    final var properties = propertiesOf(chainOfParents(repositoryRoot, file));

    final var pins = new ArrayList<Pin>();
    final var imports = new ArrayList<Element>();
    final var pinnedHere = new HashMap<String, String>();
    for (final var managed : dependenciesOf(childOf(project, "dependencyManagement"))) {
      if (isAnImport(managed)) {
        imports.add(managed);
        continue;
      }
      final var library = coordinateOf(managed, properties);
      final var version = versionOf(managed, properties);
      if (version != null) {
        pinnedHere.put(library, version);
        pins.add(new Pin(library, true, Map.of(library, version), exceptionAt(managed)));
      }
    }
    for (final var bom : imports) {
      final var library = coordinateOf(bom, properties);
      // an entry of the POM itself wins over every import, so the import does not decide it
      final var versions = versionsOfTheBom(library, versionOf(bom, properties));
      versions
          .keySet()
          .removeAll(pinnedHere.keySet());
      pins.add(new Pin(library, false, versions, exceptionAt(bom)));
    }
    for (final var declared : dependenciesOf(project)) {
      final var version = versionOf(declared, properties);
      if (version != null) {
        final var library = coordinateOf(declared, properties);
        pins.add(new Pin(library, false, Map.of(library, version), exceptionAt(declared)));
      }
    }
    return pins;

  }

  /** The reason given at a pin, an empty text without a reason, {@code null} without a marker. */
  private static String exceptionAt(
      final Element dependency) {

    final var nodes = dependency.getChildNodes();
    for (var index = 0; index < nodes.getLength(); index++) {
      if (nodes.item(index) instanceof final Comment comment) {
        final var text = comment.getData();
        final var marker = text.indexOf(EXCEPTION_MARKER);
        if (marker >= 0) {
          return text
              .substring(marker + EXCEPTION_MARKER.length())
              .trim();
        }
      }
    }
    return null;

  }

  /** What the parent POM of a platform manages itself, with the BOMs it imports. */
  private Map<String, String> versionsManagedBy(
      final String platformParent) {

    final var pom = fileInTheRepository(platformParent);
    final var managed = managedVersionsOf(List.of(pom), propertiesOf(chainOfParents(repositoryRoot, pom)));
    if (managed.isEmpty()) {
      throw new AssertionError(
          ("'%s' manages no version, so there is nothing to compare the shared pins with. Name the "
              + "parent POM which imports the BOM of the platform.").formatted(platformParent));
    }
    return managed;

  }

  private Path fileInTheRepository(
      final String pom) {

    final var file = repositoryRoot
        .resolve(pom)
        .normalize();
    if (!Files.isRegularFile(file)) {
      throw new AssertionError("'%s' is not a file below '%s'.".formatted(pom, repositoryRoot));
    }
    return file;

  }

  private Map<String, String> versionsOfTheBom(
      final String coordinate,
      final String version) {

    final var chain = new ArrayList<Path>();
    var pom = inTheLocalMavenRepository(coordinate, version);
    while (pom != null) {
      chain.add(pom);
      final var parent = childOf(projectOf(pom), "parent");
      pom = parent == null
          ? null
          : inTheLocalMavenRepository(PublishedPoms.coordinateOf(parent), textOfChild(parent, "version"));
    }
    return managedVersionsOf(chain, propertiesOf(chain));

  }

  /**
   * What the given POMs manage, nearest first. Maven takes an entry of the POMs themselves
   * before an imported one, and the first import before a later one. This follows the same
   * order.
   */
  private Map<String, String> managedVersionsOf(
      final List<Path> chain,
      final Map<String, String> properties) {

    final var versions = new LinkedHashMap<String, String>();
    final var imports = new ArrayList<Element>();
    for (final var pom : chain) {
      for (final var managed : dependenciesOf(childOf(projectOf(pom), "dependencyManagement"))) {
        if (isAnImport(managed)) {
          imports.add(managed);
        } else {
          final var version = versionOf(managed, properties);
          if (version != null) {
            versions.putIfAbsent(coordinateOf(managed, properties), version);
          }
        }
      }
    }
    for (final var bom : imports) {
      versionsOfTheBom(coordinateOf(bom, properties), versionOf(bom, properties))
          .forEach(versions::putIfAbsent);
    }
    return versions;

  }

  private Path inTheLocalMavenRepository(
      final String coordinate,
      final String version) {

    final var groupAndArtifact = coordinate.split(":");
    final var file = Path
        .of(
            groupAndArtifact[0].replace('.', '/'),
            groupAndArtifact[1],
            version,
            "%s-%s.pom".formatted(groupAndArtifact[1], version));
    return localMavenRepositories
        .stream()
        .map(repository -> repository.resolve(file))
        .filter(Files::isRegularFile)
        .findFirst()
        .orElseThrow(() -> new AssertionError(
            ("The POM of %s:%s is not in the local Maven repository %s. Maven puts it there when "
                + "it reads the modules of this repository, so run the build once, for example "
                + "with 'mvn validate' in the root of the repository.")
                .formatted(coordinate, version, localMavenRepositories)));

  }

  /**
   * Where Maven keeps what it downloads. Surefire names the repository of the build in
   * {@code localRepository}, and hands on what the command line sets. A build may put more
   * repositories behind the first one with {@code maven.repo.local.tail}. A run from an IDE
   * names none of them and reads the default place.
   */
  private static List<Path> localMavenRepositoriesOfThisBuild() {

    final var repositories = Stream
        .of("localRepository", "maven.repo.local", "maven.repo.local.tail")
        .map(System::getProperty)
        .filter(Objects::nonNull)
        .flatMap(value -> Stream.of(value.split(",")))
        .map(String::trim)
        .filter(value -> !value.isEmpty())
        .distinct()
        .map(Path::of)
        .toList();
    return repositories.isEmpty()
        ? List.of(Path.of(System.getProperty("user.home"), ".m2", "repository"))
        : repositories;

  }

  /** The properties of the given POMs, nearest first, with the coordinates of the first one. */
  private static Map<String, String> propertiesOf(
      final List<Path> chain) {

    final var properties = new HashMap<String, String>();
    for (final var pom : chain) {
      final var project = projectOf(pom);
      final var parent = childOf(project, "parent");
      for (final var name : List.of("groupId", "version")) {
        final var own = textOfChild(project, name);
        final var value = own == null
            ? textOfChild(parent == null
                ? project
                : parent, name)
            : own;
        if (value != null) {
          properties.putIfAbsent("project."
              + name, value);
        }
      }
      final var section = childOf(project, "properties");
      if (section == null) {
        continue;
      }
      final var nodes = section.getChildNodes();
      for (var index = 0; index < nodes.getLength(); index++) {
        if (nodes.item(index) instanceof final Element property) {
          properties
              .putIfAbsent(property.getTagName(), property
                  .getTextContent()
                  .trim());
        }
      }
    }
    return properties;

  }

  private static boolean isAnImport(
      final Element managed) {

    return "import".equals(textOfChild(managed, "scope"));

  }

  private static String coordinateOf(
      final Element dependency,
      final Map<String, String> properties) {

    return withValues(PublishedPoms.coordinateOf(dependency), properties);

  }

  private static String versionOf(
      final Element dependency,
      final Map<String, String> properties) {

    return withValues(textOfChild(dependency, "version"), properties);

  }

  /** The text with the values of its properties. A value may name a property itself. */
  private static String withValues(
      final String text,
      final Map<String, String> properties) {

    var resolved = text;
    var matcher = resolved == null
        ? null
        : A_PROPERTY.matcher(resolved);
    // the limit ends two properties which name each other
    for (var round = 0; (matcher != null) && matcher.find() && (round < 20); round++) {
      final var value = properties.get(matcher.group(1));
      if (value == null) {
        throw new AssertionError(
            "No POM which was read defines the property '%s', which '%s' uses."
                .formatted(matcher.group(1), text));
      }
      resolved = matcher.replaceFirst(Matcher.quoteReplacement(value));
      matcher = A_PROPERTY.matcher(resolved);
    }
    return resolved;

  }

  /**
   * Compares two versions part by part, numbers as numbers, so 2.0.18 is older than 2.0.20.
   * A pre-release such as {@code 8.0.0.CR2} is older than its release {@code 8.0.0}.
   */
  static int compareVersions(
      final String first,
      final String second) {

    final var partsOfFirst = partsOf(first);
    final var partsOfSecond = partsOf(second);
    for (var index = 0; index < Math.max(partsOfFirst.size(), partsOfSecond.size()); index++) {
      final var order = Long
          .compare(
              weightOf(index < partsOfFirst.size()
                  ? partsOfFirst.get(index)
                  : "0"),
              weightOf(index < partsOfSecond.size()
                  ? partsOfSecond.get(index)
                  : "0"));
      if (order != 0) {
        return order;
      }
    }
    return 0;

  }

  private static List<String> partsOf(
      final String version) {

    return PART_OF_A_VERSION
        .matcher(version)
        .results()
        .map(part -> part
            .group()
            .toLowerCase())
        .toList();

  }

  /**
   * A number weighs what it says, and a missing part weighs zero. The words before a release
   * weigh less than nothing. Every other word, such as {@code Final} or {@code jre}, says
   * nothing about the age.
   */
  private static long weightOf(
      final String part) {

    if (Character.isDigit(part.charAt(0))) {
      return Long.parseLong(part);
    }
    return switch (part) {
      case "alpha", "a" -> -5;
      case "beta", "b" -> -4;
      case "milestone", "m" -> -3;
      case "cr", "rc" -> -2;
      case "snapshot" -> -1;
      default -> 0;
    };

  }

}
