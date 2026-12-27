package io.vanillabp.integration.test.utils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Element;

/**
 * What the POMs of a repository hand an application, read back from the files the build
 * publishes.
 * <p>
 * Two things are checked on those files, and the build which writes them sees neither.
 * {@link #handAnApplicationNoToolOfTheBuild(Set)} checks which jars reach an
 * application. {@link #handAnApplicationNoPropertyInsteadOfAValue()} checks whether a
 * version in the file is a real version.
 * <p>
 * A third check, {@link #onlyOnePlatformBomPerModule()}, reads the source POMs, whatever
 * file the repository publishes. It asks which platform BOM each module gets through its
 * chain of parents. That is a question about how the build is put together, and the
 * source POMs are where the parents and the imports are written.
 * <p>
 * A build uses tools which only translate the source: Lombok, MapStruct's processor, the
 * annotation processors of Spring Boot and Quarkus. javac reads each one, and once the
 * class file exists the tool has nothing left to do. An application asked for a workflow
 * engine, not for these tools. Every jar it did not ask for is one more thing to scan and
 * to ship. The scope for such a tool is {@code provided}. It puts the jar on our own
 * compile path and hands it to nobody.
 * <p>
 * Who calls this: every VanillaBP repository which publishes artifacts, from a test class
 * of its own, with a name of its own. All of them can make this mistake, and they make it
 * the same way. So the check lives here, not in a test class which each repository
 * copies. A copy drifts. This check is only worth something if it still runs in two
 * years.
 * <p>
 * This class or {@link PublishedPom}: use this class for a rule which every module of a
 * repository has to keep. One test per repository calls it, and it walks all modules at
 * once. Use {@link PublishedPom} for a promise which belongs to one module, such as the
 * exact version of one dependency, no parent, or the addresses of the repository. That
 * module's own test calls it, and it reads only that module's flattened POM. A repository
 * may call both.
 * <p>
 * The caller brings two things. The first is the name of the file its modules publish.
 * It differs per repository and is explained below. The second is the list of its own
 * tools, each as {@code groupId:artifactId}. That list is not built in, because only the
 * repository knows what a tool of its build is. For example,
 * {@code org.mapstruct:mapstruct} runs with the application, because
 * {@code Mappers.getMapper(...)} is called there. Only
 * {@code org.mapstruct:mapstruct-processor} is the tool. A built-in list would be wrong
 * with the first dependency somebody else brings.
 * <p>
 * The caller also says which file counts. A repository which publishes its sources as
 * they are names {@link #THE_SOURCE_POM}. A repository which publishes through the
 * flatten plugin names {@link #THE_FLATTENED_POM}. Then the check reads what an
 * application really resolves. That is worth more than it sounds. In the flattened file,
 * a scope which stands only in a {@code dependencyManagement} is already copied into the
 * declaration, test dependencies are gone, and the profiles are applied. So the
 * flattened file shows both forms of the mistake at once. The source file shows neither.
 * Where a module writes no flattened file, its source POM is read, because that is what
 * such a module publishes. The flatten plugin leaves a module of packaging {@code pom}
 * alone, unless the repository sets {@code updatePomFile}. A module which does not run the
 * plugin at all, such as a BOM with a parent of its own, writes no flattened file either.
 * <p>
 * A failure reports two things separately. A declaration which reaches an application is
 * a defect in that module. An {@code optional} entry in a {@code dependencyManagement} is
 * a promise which is never kept. Maven copies a managed version, scope and exclusions
 * into a declaration, but not that flag. The two need different repairs. A reader who
 * gets only one sentence repairs the wrong place. That is how Lombok stayed at compile
 * scope in the platform for so long. The flag sat in the root POM, and the modules
 * declared Lombok without it. Every application whose own BOM names Lombok resolved it
 * and shipped it. The Spring Boot BOM and the Quarkus BOM both name it.
 * <p>
 * The dependencies are read along {@code project/dependencies/dependency}, because a POM
 * uses the name {@code dependency} in more than one place. A plugin has dependencies of
 * its own. They run inside Maven and reach no application. Asking the document for every
 * element of that name would count them as if the module had declared them. Nobody could
 * act on such a finding.
 */
public final class PublishedPoms {

  /** The file a repository publishes when it publishes its sources as they are. */
  public static final String THE_SOURCE_POM = "pom.xml";

  /** The file the flatten plugin writes into a module's directory. */
  public static final String THE_FLATTENED_POM = ".flattened-pom.xml";

  /**
   * The scopes which keep a dependency away from an application. A declaration without a
   * scope has none of them. It means {@code compile}.
   */
  private static final Set<String> SCOPES_WHICH_REACH_NO_APPLICATION = Set
      .of("provided", "test");

  /**
   * The names a POM may use without defining them. They are the coordinates of the file
   * itself. Maven fills them from the file, so they arrive wherever the file does.
   */
  private static final Set<String> THE_COORDINATES_OF_THE_FILE_ITSELF = Set
      .of("project.version", "project.groupId", "project.artifactId");

  /** A property as a POM writes it, with the name of the property as the one group. */
  private static final Pattern A_PROPERTY = Pattern.compile("\\$\\{([^}]+)}");

  private final Path repositoryRoot;

  private final List<Path> publishedFiles;

  private final List<Path> sourcePoms;

  private PublishedPoms(
      final Path repositoryRoot,
      final List<Path> publishedFiles,
      final List<Path> sourcePoms) {

    this.repositoryRoot = repositoryRoot;
    this.publishedFiles = publishedFiles;
    this.sourcePoms = sourcePoms;

  }

  /**
   * The published POMs of the repository the running test belongs to.
   * <p>
   * The repository root is searched for, not passed in. So the test also runs from an IDE
   * and from a git worktree. The root is the highest directory above the test's module
   * which still holds a {@code pom.xml}.
   *
   * @param fileEachModulePublishes {@link #THE_SOURCE_POM} or {@link #THE_FLATTENED_POM},
   *          whichever this repository publishes
   * @return The published POMs, ready to be asked what they hand an application
   * @throws AssertionError If the test does not run in a module of a repository, or if
   *           the named file is nowhere. A test which passes because it read nothing is
   *           worse than no test.
   */
  public static PublishedPoms ofTheRepositoryUnderTest(
      final String fileEachModulePublishes) {

    return ofTheRepositoryAt(repositoryRootOfTheRunningTest(), fileEachModulePublishes);

  }

  /**
   * The published POMs below a directory which the caller names. The tests of this class
   * work this way. So does a repository whose root cannot be found by walking up from the
   * module which runs the test.
   *
   * @param repositoryRoot The directory the modules lie in
   * @param fileEachModulePublishes {@link #THE_SOURCE_POM} or {@link #THE_FLATTENED_POM},
   *          whichever this repository publishes
   * @return The published POMs, ready to be asked what they hand an application
   * @throws AssertionError If the named file is nowhere below the root
   */
  public static PublishedPoms ofTheRepositoryAt(
      final Path repositoryRoot,
      final String fileEachModulePublishes) {

    final var root = repositoryRoot
        .toAbsolutePath()
        .normalize();
    final var published = new ArrayList<Path>();
    var modulesWhichWroteTheFile = 0;
    final var modules = modulesOf(root);
    for (final var module : modules) {
      final var file = module.resolveSibling(fileEachModulePublishes);
      if (Files.isRegularFile(file)) {
        published.add(file);
        modulesWhichWroteTheFile++;
      } else {
        // Such a module publishes its source POM: either it does not run the flatten
        // plugin, or it is of packaging 'pom' and the plugin skips it by default.
        published.add(module);
      }
    }
    if (!THE_SOURCE_POM.equals(fileEachModulePublishes) && (modulesWhichWroteTheFile == 0)) {
      throw new AssertionError(
          ("No module below '%s' holds a '%s', so this check would read the source POMs and say "
              + "nothing about what is published. The flatten plugin writes that file in the phase "
              + "'process-resources', which a run from an IDE and a build narrowed down to later "
              + "phases both skip.")
              .formatted(root, fileEachModulePublishes));
    }
    return new PublishedPoms(root, published, modules);

  }

  /**
   * Asserts two things. No published POM of the repository hands an application a tool
   * which only translates the source. And no {@code dependencyManagement} marks a tool
   * {@code optional}, a flag which Maven ignores there.
   * <p>
   * A declaration passes when its scope keeps it away from an application
   * ({@code provided} or {@code test}), or when the declaration itself says
   * {@code optional}. The flag counts here, not in the {@code dependencyManagement}. That
   * is the whole difference between the two messages this may throw.
   * <p>
   * The list holds for the whole repository, but a finding is per module. So a tool which
   * is not in the list is invisible here, in every module at once. A tool which is in the
   * list is checked the same way in every module. A module which is itself a library of
   * test tools needs an exception to that second rule. It uses the tool in
   * {@code src/main/java} and hands it on at compile scope on purpose.
   * {@code business-cockpit} did that on 2026-09-22. This check only said nothing because
   * {@code test-utils} was not in the tool list of that build.
   * <p>
   * Today, a repository cannot keep a tool correct everywhere and pass it on in exactly
   * one module. It would have to drop the tool from the list and lose the check for it
   * everywhere else. The way out is an exception which names module and tool together.
   * The module would be named by its {@code groupId:artifactId}, not by the path of its
   * POM. The coordinates stand in the file this check already reads, and they survive a
   * move in the directory tree. In a flattened file the {@code groupId} is sometimes only
   * inherited from the parent. Whoever reads the coordinates has to handle that case.
   *
   * @param toolsOfTheBuild The tools of this repository, each as
   *          {@code groupId:artifactId}, for example
   *          {@code org.projectlombok:lombok}
   * @throws AssertionError If any published POM declares one of them so that an
   *           application gets it, or if a {@code dependencyManagement} marks one of them
   *           optional
   */
  public void handAnApplicationNoToolOfTheBuild(
      final Set<String> toolsOfTheBuild) {

    final var reachingAnApplication = new ArrayList<String>();
    final var promisedInVain = new ArrayList<String>();

    for (final var pom : publishedFiles) {
      final var project = projectOf(pom);
      for (final var declaration : dependenciesOf(project)) {
        final var tool = coordinateOf(declaration);
        if (!toolsOfTheBuild.contains(tool)) {
          continue;
        }
        final var scope = textOfChild(declaration, "scope");
        // The scope may be missing. Asking an immutable set whether it contains null
        // throws instead of answering.
        if ((scope != null) && SCOPES_WHICH_REACH_NO_APPLICATION.contains(scope)) {
          continue;
        }
        if ("true".equals(textOfChild(declaration, "optional"))) {
          continue;
        }
        reachingAnApplication
            .add(
                "  %s declares %s with scope %s"
                    .formatted(repositoryRoot.relativize(pom), tool, scope == null
                        ? "compile, because it names none"
                        : scope));
      }
      for (final var managed : dependenciesOf(childOf(project, "dependencyManagement"))) {
        final var tool = coordinateOf(managed);
        if (toolsOfTheBuild.contains(tool) && "true"
            .equals(textOfChild(managed, "optional"))) {
          promisedInVain
              .add("  %s manages %s as optional".formatted(repositoryRoot.relativize(pom), tool));
        }
      }
    }

    if (reachingAnApplication.isEmpty() && promisedInVain.isEmpty()) {
      return;
    }

    final var message = new StringBuilder();
    if (!reachingAnApplication.isEmpty()) {
      message
          .append(
              ("A tool which only translates the source is declared so that applications get it:\n"
                  + "%s\n"
                  + "Such a tool belongs in scope 'provided'. Write the scope at the declaration "
                  + "itself, because an application resolves the declaration and nothing else.")
                  .formatted(String.join("\n", reachingAnApplication)));
    }
    if (!promisedInVain.isEmpty()) {
      if (!message.isEmpty()) {
        message.append("\n\n");
      }
      message
          .append(
              ("A dependencyManagement marks a tool optional, which is a promise Maven never "
                  + "keeps:\n"
                  + "%s\n"
                  + "Maven copies a managed version, scope and exclusions into a declaration, but "
                  + "not the optional flag. So the flag in this entry changes nothing. Write the "
                  + "scope 'provided' at the declaration itself, which is the place an application "
                  + "reads.")
                  .formatted(String.join("\n", promisedInVain)));
    }
    throw new AssertionError(message.toString());

  }

  /**
   * Asserts that no published POM of the repository names a property in the version, the
   * scope or an exclusion of a dependency without carrying the value of that property.
   * <p>
   * Say a module writes {@code ${liquibase.version}}, and the value stands in a POM three
   * levels above it. Our own build has that POM in the reactor. So the value arrives and
   * the build stays green. A consumer never has our reactor. It reads the published file
   * and the parent the file names. For a snapshot, that parent is the NEWEST build of the
   * snapshot, not the build this module was published with. Once the value is gone from
   * that parent, the consumer sees the name of the property as the version.
   * <p>
   * That happened on 2026-09-27. The Quarkus runtime declared
   * {@code org.mapstruct:mapstruct} at {@code ${mapstruct.version}}. A later commit took
   * the property out of the aggregator POM. Then every Quarkus blueprint on both engines
   * ended with {@code Could not find artifact org.mapstruct:mapstruct:jar:}
   * {@code ${mapstruct.version}}. Twenty-six jobs failed, and no build of the platform
   * itself noticed. Only a consumer can see this kind of mistake. So the check reads the
   * file the consumer reads.
   * <p>
   * A {@code dependencyManagement} is read too, although Maven ignores the managed
   * entries of a dependency's POM. An entry of scope {@code import} is the exception. A
   * consumer resolves it while it builds the model of our artifact. An import it cannot
   * resolve ends with {@code Failed to read artifact descriptor}. Measured on 2026-10-01
   * with a parent whose property was removed: the consumer's build stops, and it stops on
   * our artifact, not on the import.
   * <p>
   * {@code ${project.version}}, {@code ${project.groupId}} and
   * {@code ${project.artifactId}} are allowed. They are the coordinates of the file
   * itself, not properties somebody wrote somewhere. So the model a consumer builds from
   * that one file already holds them.
   *
   * @throws AssertionError If a published POM leaves a consumer with a property name
   *           where a value belongs
   */
  public void handAnApplicationNoPropertyInsteadOfAValue() {

    final var owedAValue = new ArrayList<String>();

    for (final var pom : publishedFiles) {
      final var project = projectOf(pom);
      final var valuesTheFileBrings = propertyNamesOf(project);
      for (final var declaration : dependenciesOf(project)) {
        collectPropertiesWithoutAValue(pom, "declares", declaration, valuesTheFileBrings,
            owedAValue);
      }
      for (final var managed : dependenciesOf(childOf(project, "dependencyManagement"))) {
        collectPropertiesWithoutAValue(pom, "manages", managed, valuesTheFileBrings, owedAValue);
      }
    }

    if (owedAValue.isEmpty()) {
      return;
    }

    throw new AssertionError(
        ("A published POM names a property whose value it does not carry:\n"
            + "%s\n"
            + "Our build resolves these, because the POM holding the value is in the reactor. A "
            + "consumer resolves the published file against the newest build of its snapshot "
            + "parent, so the value is gone as soon as that parent stops defining it, and the "
            + "consumer is handed the name of the property as the version. Bring the value into "
            + "this file: define the property here, or write the value at the declaration. Where "
            + "a parent already manages the dependency, leaving the version out of the "
            + "declaration works as well.")
            .formatted(String.join("\n", owedAValue)));

  }

  /**
   * Asserts that each module gets at most one platform BOM, and that the root POM gets
   * none.
   * <p>
   * A platform BOM (bill of materials) is the list of library versions which Spring Boot
   * or Quarkus publishes: {@code org.springframework.boot:spring-boot-dependencies} and
   * {@code io.quarkus:quarkus-bom}. A parent {@code spring-boot-starter-parent} brings the
   * Spring Boot one. Each BOM says which versions fit its own platform. Where a module gets
   * both, the first import wins for every library the two have in common. The module
   * then builds and tests with versions which the other platform chose. That happened
   * with H2 in an adapter. The Spring Boot BOM came first, so the Quarkus half tested with
   * H2 2.4, while Quarkus needed 2.5.
   * <p>
   * The root POM is the parent of every module, those of both platforms. So a BOM imported
   * there reaches the modules of the other platform as well, and the root gets none. The
   * same holds for an explicit version in the root's {@code dependencyManagement}: it beats
   * both BOMs in every module. That kind of mistake needs a list of libraries and is not
   * checked here.
   * <p>
   * The chain of parents is followed inside the repository only. A parent is found the way
   * Maven finds it: at its {@code relativePath}, {@code ../pom.xml} where the POM names
   * none, and only where the file found there carries the {@code artifactId} the child
   * names. An empty {@code relativePath} and a parent which is not in the repository end
   * the chain. Imports in a profile are not read, because no profile of a VanillaBP build
   * imports a BOM.
   *
   * @throws AssertionError If the root POM imports a platform BOM, or if the chain of
   *           parents of any module brings both
   */
  public void onlyOnePlatformBomPerModule() {

    final var findings = new ArrayList<String>();

    final var rootPom = repositoryRoot.resolve(THE_SOURCE_POM);
    if (Files.isRegularFile(rootPom)) {
      for (final var bom : platformBomsOf(projectOf(rootPom))) {
        findings
            .add(("  %s, the root POM, %s. Every module inherits the root, so the modules of the "
                + "other platform get this BOM too. Import it in a parent which only the %s "
                + "modules inherit.")
                .formatted(THE_SOURCE_POM, bom.howTheModuleGetsIt(), bom.platform()));
      }
    }

    for (final var module : sourcePoms) {
      final var bomsOfTheChain = new ArrayList<String>();
      final var platforms = new HashSet<String>();
      for (final var pom : chainOfParents(repositoryRoot, module)) {
        for (final var bom : platformBomsOf(projectOf(pom))) {
          platforms.add(bom.platform());
          bomsOfTheChain
              .add("%s %s".formatted(repositoryRoot.relativize(pom), bom.howTheModuleGetsIt()));
        }
      }
      if (platforms.size() > 1) {
        findings
            .add("  %s gets both: %s".formatted(repositoryRoot.relativize(module),
                String.join(", ", bomsOfTheChain)));
      }
    }

    if (findings.isEmpty()) {
      return;
    }

    throw new AssertionError(
        ("A module gets the BOM of a platform it does not belong to:\n"
            + "%s\n"
            + "A Spring Boot module takes the Spring Boot BOM, and a Quarkus module the Quarkus "
            + "BOM. Where a module gets both, the first import wins for every library the two "
            + "have in common, and the module builds with versions the other platform chose. Move "
            + "each import into a parent which only the modules of that platform inherit.")
            .formatted(String.join("\n", findings)));

  }

  /** A platform BOM a POM brings, and how it brings it. */
  private record PlatformBom(
                             String platform,
                             String howTheModuleGetsIt) {
  }

  /**
   * The platform BOMs one POM brings itself: an import in its {@code dependencyManagement},
   * or a parent which is such a BOM. What its own parents bring is not part of the answer.
   */
  private static List<PlatformBom> platformBomsOf(
      final Element project) {

    final var boms = new ArrayList<PlatformBom>();
    for (final var managed : dependenciesOf(childOf(project, "dependencyManagement"))) {
      if (!"import".equals(textOfChild(managed, "scope"))) {
        continue;
      }
      final var platform = platformOf(coordinateOf(managed));
      if (platform != null) {
        boms.add(new PlatformBom(platform, "imports %s".formatted(coordinateOf(managed))));
      }
    }
    final var parent = childOf(project, "parent");
    if (parent != null) {
      final var platform = platformOf(coordinateOf(parent));
      if (platform != null) {
        boms.add(new PlatformBom(platform, "has the parent %s".formatted(coordinateOf(parent))));
      }
    }
    return boms;

  }

  /** The platform whose BOM the coordinate names, or {@code null} for anything else. */
  private static String platformOf(
      final String coordinate) {

    return switch (coordinate) {
      case "org.springframework.boot:spring-boot-dependencies",
          "org.springframework.boot:spring-boot-starter-parent" ->
        "Spring Boot";
      case "io.quarkus:quarkus-bom", "io.quarkus.platform:quarkus-bom" -> "Quarkus";
      default -> null;
    };

  }

  /**
   * The given POM followed by each of its parents which lies in the repository, nearest
   * first.
   */
  static List<Path> chainOfParents(
      final Path repositoryRoot,
      final Path module) {

    final var chain = new ArrayList<Path>();
    var pom = module;
    while ((pom != null) && !chain.contains(pom)) {
      chain.add(pom);
      pom = parentInTheRepository(repositoryRoot, pom);
    }
    return chain;

  }

  /**
   * The POM of the parent which the given POM names, where Maven would find it in the
   * repository, or {@code null}.
   */
  private static Path parentInTheRepository(
      final Path repositoryRoot,
      final Path pom) {

    final var parent = childOf(projectOf(pom), "parent");
    if (parent == null) {
      return null;
    }
    final var relativePath = childOf(parent, "relativePath");
    final var path = relativePath == null
        ? "../"
            + THE_SOURCE_POM
        : relativePath
            .getTextContent()
            .trim();
    if (path.isEmpty()) {
      return null;
    }
    var candidate = pom
        .resolveSibling(path)
        .normalize();
    if (Files.isDirectory(candidate)) {
      candidate = candidate.resolve(THE_SOURCE_POM);
    }
    if (!candidate.startsWith(repositoryRoot) || !Files.isRegularFile(candidate)) {
      return null;
    }
    final var artifactId = textOfChild(parent, "artifactId");
    if ((artifactId == null) || !artifactId
        .equals(textOfChild(projectOf(candidate), "artifactId"))) {
      return null;
    }
    return candidate;

  }

  /**
   * Adds one line per property without a value in the given dependency. It looks at the
   * version, the scope and the two coordinates of every exclusion. Through these places a
   * value reaches a consumer.
   */
  private void collectPropertiesWithoutAValue(
      final Path pom,
      final String declaresOrManages,
      final Element dependency,
      final Set<String> valuesTheFileBrings,
      final List<String> owedAValue) {

    final var coordinate = coordinateOf(dependency);
    final BiConsumer<String, String> report = (
        place,
        property) -> owedAValue
            .add("  %s %s %s, %s ${%s}".formatted(repositoryRoot.relativize(pom), declaresOrManages,
                coordinate, place, property));

    propertiesWithoutAValue(textOfChild(dependency, "version"), valuesTheFileBrings)
        .forEach(property -> report.accept("version", property));
    propertiesWithoutAValue(textOfChild(dependency, "scope"), valuesTheFileBrings)
        .forEach(property -> report.accept("scope", property));
    for (final var exclusion : childrenOf(childOf(dependency, "exclusions"), "exclusion")) {
      propertiesWithoutAValue(textOfChild(exclusion, "groupId"), valuesTheFileBrings)
          .forEach(property -> report.accept("exclusion groupId", property));
      propertiesWithoutAValue(textOfChild(exclusion, "artifactId"), valuesTheFileBrings)
          .forEach(property -> report.accept("exclusion artifactId", property));
    }

  }

  /**
   * The properties the given text asks for and the file cannot answer. A text may hold
   * more than one, like {@code ${group.id}:${artifact.id}} in an exclusion.
   */
  private static List<String> propertiesWithoutAValue(
      final String text,
      final Set<String> valuesTheFileBrings) {

    if (text == null) {
      return List.of();
    }
    final var withoutAValue = new ArrayList<String>();
    final var properties = A_PROPERTY.matcher(text);
    while (properties.find()) {
      final var property = properties.group(1);
      if (!THE_COORDINATES_OF_THE_FILE_ITSELF.contains(property) && !valuesTheFileBrings
          .contains(property)) {
        withoutAValue.add(property);
      }
    }
    return withoutAValue;

  }

  /** The names below {@code project/properties}, which is what a POM defines itself. */
  private static Set<String> propertyNamesOf(
      final Element project) {

    final var names = new HashSet<String>();
    final var properties = childOf(project, "properties");
    if (properties == null) {
      return names;
    }
    final var nodes = properties.getChildNodes();
    for (var index = 0; index < nodes.getLength(); index++) {
      if (nodes.item(index) instanceof final Element property) {
        names.add(property.getTagName());
      }
    }
    return names;

  }

  /**
   * The highest directory above the module running the test which still holds a
   * {@code pom.xml}.
   */
  static Path repositoryRootOfTheRunningTest() {

    var root = Path
        .of(System.getProperty("user.dir"))
        .toAbsolutePath()
        .normalize();
    if (!Files.isRegularFile(root.resolve(THE_SOURCE_POM))) {
      throw new AssertionError(
          ("The working directory '%s' holds no pom.xml, so this check cannot tell which POMs "
              + "belong to the repository. Surefire runs a test in its module's directory.")
              .formatted(root));
    }
    for (var above = root.getParent(); (above != null) && Files
        .isRegularFile(above.resolve(THE_SOURCE_POM)); above = above.getParent()) {
      root = above;
    }
    return root;

  }

  /** The source POM of every module below the root, with the build output left out. */
  private static List<Path> modulesOf(
      final Path root) {

    try (var files = Files.walk(root)) {
      return files
          .filter(path -> path.endsWith(THE_SOURCE_POM))
          .filter(path -> !runsThroughBuildOutput(root, path))
          .sorted()
          .toList();
    } catch (final IOException e) {
      throw new AssertionError("Cannot read the modules below '%s'".formatted(root), e);
    }

  }

  /** Whether a path runs through a build output directory. */
  private static boolean runsThroughBuildOutput(
      final Path root,
      final Path pom) {

    final var relative = root.relativize(pom);
    for (var index = 0; index < relative.getNameCount(); index++) {
      if ("target".equals(relative.getName(index).toString())) {
        return true;
      }
    }
    return false;

  }

  /** The {@code project} element of a POM. */
  static Element projectOf(
      final Path pom) {

    try {
      final var factory = DocumentBuilderFactory.newInstance();
      factory.setNamespaceAware(false);
      return factory
          .newDocumentBuilder()
          .parse(pom.toFile())
          .getDocumentElement();
    } catch (final Exception e) {
      throw new AssertionError("Cannot read the POM '%s'".formatted(pom), e);
    }

  }

  /**
   * The {@code dependency} elements below the {@code dependencies} of the given element,
   * and nothing else. Passing the {@code project} gives what the module declares. A
   * plugin's own dependencies stay out, because they are below the plugin.
   */
  static List<Element> dependenciesOf(
      final Element holder) {

    return childrenOf(childOf(holder, "dependencies"), "dependency");

  }

  /** A dependency named the way a failure message can act on. */
  static String coordinateOf(
      final Element dependency) {

    return "%s:%s".formatted(
        textOfChild(dependency, "groupId"),
        textOfChild(dependency, "artifactId"));

  }

  /**
   * The direct child elements of the given name, or nothing where the parent is absent.
   * Direct, because a POM repeats names.
   */
  static List<Element> childrenOf(
      final Element parent,
      final String tagName) {

    final var children = new ArrayList<Element>();
    if (parent == null) {
      return children;
    }
    final var nodes = parent.getChildNodes();
    for (var index = 0; index < nodes.getLength(); index++) {
      if ((nodes.item(index) instanceof final Element element) && tagName
          .equals(element.getTagName())) {
        children.add(element);
      }
    }
    return children;

  }

  /** The first direct child element of that name, or {@code null} where there is none. */
  static Element childOf(
      final Element parent,
      final String tagName) {

    final var children = childrenOf(parent, tagName);
    return children.isEmpty()
        ? null
        : children.get(0);

  }

  /** The text of a direct child element, or {@code null} where there is none. */
  static String textOfChild(
      final Element parent,
      final String tagName) {

    final var child = childOf(parent, tagName);
    return child == null
        ? null
        : child
            .getTextContent()
            .trim();

  }

}
