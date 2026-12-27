package io.vanillabp.integration.test.utils;

import java.nio.file.Files;
import java.nio.file.Path;

import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Element;

/**
 * What the POM of one module promises the application which resolves it. It is read back
 * out of the file the build wrote.
 * <p>
 * <strong>This class or {@link PublishedPoms}</strong>
 * <p>
 * Use this class for a promise which belongs to one module: the exact version of one
 * dependency, no parent, the addresses of the repository, nothing about where the
 * artifact is deployed. The module's own test calls it, and the module's directory is
 * where it looks. Use {@link PublishedPoms} for a rule which every module of a repository
 * has to keep, such as no build tool at compile scope. One test per repository calls it,
 * and it walks all modules at once. A repository may call both.
 * <p>
 * This class reads the file the flatten plugin writes, {@link PublishedPoms#THE_FLATTENED_POM}.
 * A module without that plugin publishes its {@code pom.xml} as it is written, a BOM for
 * example. {@link #ofTheSourcePomAt(Path)} reads that file. Such a POM may have a parent on
 * purpose and may use the build's properties, so only {@link #pointsAt(String)} and
 * {@link #saysNothingAboutWhereWeDeploy()} make sense for it.
 * <p>
 * <strong>Why the published POM is checked</strong>
 * <p>
 * The POM puts the dependencies of an artifact on an application's classpath. So the POM
 * is where a published artifact keeps or breaks its promise. In September 2026 the
 * Camunda 8 adapter broke it. That adapter is published once per release line, and every
 * line asked for the client of the newest line. The published POM was a copy of the source
 * POM, and the client version was in a property which only one profile of that build sets.
 * The <code>oss</code> mode of the flatten plugin fixed that, and an assertion like this
 * one keeps it fixed.
 * <p>
 * The promise is the same in every repository which publishes flattened POMs, and so is
 * the way to check it. This is why this class sits in this module, and not in a test class
 * which each repository copies. A copy drifts, and this check is only worth something if
 * it still runs in two years. What differs is the artifact under check and the versions
 * expected of it. The parameters cover that. Each repository keeps its own test methods
 * with its own names and calls these assertions from them.
 * <p>
 * A build whose version does not say which variant it built should say which run a failure
 * came from, see {@link #inTheRun(String)}.
 * <p>
 * The POM is read from disk, not derived. Deriving it would repeat the reasoning which
 * led to the mistake.
 * <p>
 * The class needs nothing but the JDK: it reads a file and throws an
 * {@link AssertionError}. So a module which uses it gets no new jar on its test classpath.
 */
public final class PublishedPom {

  private final Path file;

  private final Element project;

  private String run;

  private PublishedPom(
      final Path file,
      final Element project) {

    this.file = file;
    this.project = project;

  }

  /**
   * Names the run these assertions belong to. Every failure message repeats it.
   * <p>
   * A message names the coordinate of the artifact. Where a build builds several variants
   * and its version names the variant, that coordinate already says which one was meant.
   * Where a build was given a version without it, it says nothing. A reader of a red build
   * then has to guess which of several variants produced it. This class cannot fill the
   * gap itself. Only the caller knows which variant it tests.
   *
   * @param run Whatever identifies this run to somebody reading its failure, for example
   *          the release line and the version of a dependency the build selected
   * @return This, so a test can go on asking
   */
  public PublishedPom inTheRun(
      final String run) {

    this.run = run;
    return this;

  }

  /**
   * Reads the POM published for the module whose test is running.
   * <p>
   * The flatten plugin writes that POM into the module's own directory. Surefire runs a
   * test in that directory, so this reads the file there.
   *
   * @return The published POM, ready to be asked what it promises
   * @throws AssertionError If the build has not written it. A test which passes because the
   *           file it reads is absent is worse than no test at all.
   */
  public static PublishedPom ofTheModuleUnderTest() {

    return ofTheModuleAt(Path.of(System.getProperty("user.dir")));

  }

  /**
   * Reads the POM published for the module in the given directory. The tests of this class
   * work this way. So does a test which does not run in the directory of the module it
   * checks.
   *
   * @param moduleDirectory The directory of the module, where the flatten plugin writes
   *          its file
   * @return The published POM, ready to be asked what it promises
   * @throws AssertionError If the build has not written it, or if it cannot be read
   */
  public static PublishedPom ofTheModuleAt(
      final Path moduleDirectory) {

    final var file = moduleDirectory
        .resolve(PublishedPoms.THE_FLATTENED_POM)
        .toAbsolutePath()
        .normalize();
    if (!Files.isRegularFile(file)) {
      throw new AssertionError(
          ("The published POM is missing at '%s'. The flatten plugin writes it in the phase "
              + "'process-resources', so this test cannot run from an IDE or a command which "
              + "skipped that phase, and it says nothing about the POM which would be published.")
              .formatted(file));
    }
    return read(file);

  }

  /**
   * Reads the POM of a module which publishes its {@code pom.xml} as it is written, because
   * it does not run the flatten plugin.
   * <p>
   * What the module inherits from its parent is not in that file, and this does not add it.
   * An address the module does not write itself counts as absent. That is right for a module
   * whose parent lies in another repository: Maven would give it the address of that
   * repository, with the name of the module appended.
   *
   * @param moduleDirectory The directory of the module, where its {@code pom.xml} lies
   * @return The published POM, ready to be asked what it promises
   * @throws AssertionError If there is no {@code pom.xml}, or if it cannot be read
   */
  public static PublishedPom ofTheSourcePomAt(
      final Path moduleDirectory) {

    final var file = moduleDirectory
        .resolve(PublishedPoms.THE_SOURCE_POM)
        .toAbsolutePath()
        .normalize();
    if (!Files.isRegularFile(file)) {
      throw new AssertionError(
          ("There is no POM at '%s'. Name the directory of the module which publishes its pom.xml "
              + "as it is written. If the module was moved, change the directory in this test.")
              .formatted(file));
    }
    return read(file);

  }

  private static PublishedPom read(
      final Path file) {

    try {
      final var factory = DocumentBuilderFactory.newInstance();
      factory.setNamespaceAware(false);
      return new PublishedPom(
          file, factory
              .newDocumentBuilder()
              .parse(file.toFile())
              .getDocumentElement());
    } catch (final Exception e) {
      throw new AssertionError("The published POM at '%s' cannot be read.".formatted(file), e);
    }

  }

  /**
   * Asserts that the published POM asks for exactly the given version of one dependency.
   * That is usually the version the build was compiled and tested against.
   *
   * @param groupId The group of the dependency, for example <code>io.camunda</code>
   * @param artifactId The dependency, for example <code>camunda-client-java</code>
   * @param expected The version the build was compiled against
   * @return This, so a test can ask for more than one promise
   * @throws AssertionError If the POM names another version, or none, or does not declare the
   *           dependency at all
   */
  public PublishedPom asksFor(
      final String groupId,
      final String artifactId,
      final String expected) {

    final var declared = versionOf(groupId, artifactId);
    if (expected.equals(declared)) {
      return this;
    }
    throw new AssertionError(
        ("The POM published for %s asks for %s:%s %s, but this build was compiled against %s. An "
            + "application takes that dependency from this POM, so it would run code built for "
            + "one version against another one. A version written as a property reaches the "
            + "published POM resolved only when the flatten plugin resolves it: check that the "
            + "<flattenMode> of the flatten plugin in the build is still 'oss'.")
            .formatted(
                coordinate(),
                groupId,
                artifactId,
                declared == null
                    ? "no version at all"
                    : declared,
                expected));

  }

  /**
   * Asserts that the published POM hands an application nothing of the build to inherit:
   * no parent and no <code>dependencyManagement</code>.
   * <p>
   * An application reads both when it resolves its dependencies. Both would hand it versions
   * the repository picked for its own build. Where a repository builds several variants,
   * that is the build of one of them, usually the newest. What one variant needs does not
   * concern the users of another.
   *
   * @return This, so a test can ask for more than one promise
   * @throws AssertionError If either is back
   */
  public PublishedPom handsAnApplicationNothingToInherit() {

    final var parent = project.getElementsByTagName("parent").getLength() > 0;
    final var dependencyManagement = project
        .getElementsByTagName("dependencyManagement")
        .getLength() > 0;
    if (!parent && !dependencyManagement) {
      return this;
    }
    throw new AssertionError(
        ("The POM published for %s carries %s. An application reads it while resolving its "
            + "dependencies and would take versions from it which the repository picked for its "
            + "own build. The flatten plugin drops both in its 'oss' mode: check the "
            + "<flattenMode> of the flatten plugin in the build.")
            .formatted(coordinate(), parent && dependencyManagement
                ? "a parent and a dependencyManagement"
                : parent
                    ? "a parent"
                    : "a dependencyManagement"));

  }

  /**
   * Asserts that the published POM names the repository it was built from, with nothing
   * appended to the addresses.
   * <p>
   * Maven hands a child the parent's <code>url</code> and all three <code>scm</code>
   * elements, with the child's own name appended. So an artifact ends up with an address
   * like <code>https://github.com/someone/some-adapter/some-adapter</code>, and there is no
   * page there. The four <code>inherit.append.path</code> attributes in the parent POM
   * switch that off. Every artifact then names the repository root. That is one address for
   * all of them, and it still works when a module is renamed or moved.
   *
   * @param repository The repository the artifacts are built from, without a trailing slash,
   *          for example
   *          <code>https://github.com/vanillabp/camunda8-adapter</code>.
   *          The scm entries are derived from it the way the VanillaBP repositories write
   *          them:
   *          <code>scm:git:&lt;repository&gt;.git</code> and
   *          <code>&lt;repository&gt;/tree/main</code>.
   * @return This, so a test can ask for more than one promise
   * @throws AssertionError If any of the four addresses is another one
   */
  public PublishedPom pointsAt(
      final String repository) {

    final var wrong = new StringBuilder();
    appendWhereWrong(wrong, "url", textOfChild(project, "url"), repository);
    final var scm = child(project, "scm");
    appendWhereWrong(
        wrong,
        "scm/connection",
        textOfChild(scm, "connection"),
        "scm:git:"
            + repository
            + ".git");
    appendWhereWrong(
        wrong,
        "scm/developerConnection",
        textOfChild(scm, "developerConnection"),
        "scm:git:"
            + repository
            + ".git");
    appendWhereWrong(wrong, "scm/url", textOfChild(scm, "url"), repository
        + "/tree/main");
    if (wrong.isEmpty()) {
      return this;
    }
    throw new AssertionError(
        ("The POM published for %s names addresses nobody wrote:%s%nMaven appends the "
            + "artifact's name to the url and to all three scm elements of a child unless the four "
            + "'inherit.append.path' attributes in the parent POM say otherwise, and an address "
            + "with an artifact name in it opens nothing. Every artifact names the repository "
            + "root.")
            .formatted(coordinate(), wrong));

  }

  /**
   * Asserts that the published POM says nothing about where the maintainers deploy.
   * <p>
   * A <code>distributionManagement</code> names the registry the maintainers publish to. A
   * user of the artifact can do nothing with it. On an artifact which later sits on Maven
   * Central, it points a reader somewhere else entirely. The source POM keeps it, because
   * the deploy reads it there. The flatten plugin takes it out of what is published.
   *
   * @return This, so a test can ask for more than one promise
   * @throws AssertionError If it is in the published POM
   */
  public PublishedPom saysNothingAboutWhereWeDeploy() {

    if (project.getElementsByTagName("distributionManagement").getLength() == 0) {
      return this;
    }
    throw new AssertionError(
        ("The POM published for %s carries a distributionManagement, which names where the "
            + "maintainers deploy and helps nobody who resolves this artifact. Remove it from the "
            + "published POM rather than from the source, where the deploy needs it: "
            + "<pomElements><distributionManagement>remove</distributionManagement></pomElements> "
            + "in the flatten plugin's configuration.")
            .formatted(coordinate()));

  }

  /**
   * The artifact this POM is published for, named in a way a failure message can use. If
   * the caller named a run, the run is appended. See {@link #inTheRun(String)}.
   */
  private String coordinate() {

    final var coordinate = "%s:%s:%s".formatted(
        textOfChild(project, "groupId"),
        textOfChild(project, "artifactId"),
        textOfChild(project, "version"));
    return run == null
        ? coordinate
        : "%s (%s)".formatted(coordinate, run);

  }

  /**
   * The version the published POM declares for one dependency, or {@code null} where it
   * declares the dependency without one.
   */
  private String versionOf(
      final String groupId,
      final String artifactId) {

    final var dependencies = project.getElementsByTagName("dependency");
    for (var i = 0; i < dependencies.getLength(); i++) {
      final var dependency = (Element) dependencies.item(i);
      if (groupId.equals(textOfChild(dependency, "groupId")) && artifactId
          .equals(textOfChild(dependency, "artifactId"))) {
        return textOfChild(dependency, "version");
      }
    }
    throw new AssertionError(
        ("The POM published for %s declares no dependency on %s:%s. Either the module stopped "
            + "using it, and then this check is about something else than it was, or the test "
            + "reads the wrong file: '%s'.")
            .formatted(coordinate(), groupId, artifactId, file));

  }

  /**
   * Notes one address which is not the expected one. So a run reports all of them at once,
   * not only the first.
   */
  private static void appendWhereWrong(
      final StringBuilder wrong,
      final String element,
      final String actual,
      final String expected) {

    if (expected.equals(actual)) {
      return;
    }
    wrong
        .append("%n  <%s> is %s, expected '%s'".formatted(element, actual == null
            ? "absent"
            : "'"
                + actual
                + "'",
            expected));

  }

  /**
   * A direct child element of the given one, or {@code null} where it has none of that name.
   * Only direct children, because a POM repeats names: 'url' is under the project, under
   * every license and inside 'scm'.
   */
  private static Element child(
      final Element parent,
      final String tagName) {

    if (parent == null) {
      return null;
    }
    final var children = parent.getChildNodes();
    for (var i = 0; i < children.getLength(); i++) {
      if ((children.item(i) instanceof final Element element) && tagName
          .equals(element.getTagName())) {
        return element;
      }
    }
    return null;

  }

  /** The text of a direct child element, or {@code null} where there is none. */
  private static String textOfChild(
      final Element parent,
      final String tagName) {

    final var element = child(parent, tagName);
    return element == null
        ? null
        : element
            .getTextContent()
            .trim();

  }

}
