package io.vanillabp.integration.test.utils;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The check runs against a small repository and a small local Maven repository, which this
 * test writes into a temporary directory. The platform "Spring" manages a logging API at
 * 2.0.20, the platform "Quarkus" at 2.0.18.
 */
@ExtendWith(SuppressOutputExtension.class)
public class SharedVersionsTest {

  private static final String SHARED = "core/pom.xml";

  @TempDir
  private Path directory;

  private Path repository;

  private Path localMavenRepository;

  @BeforeEach
  public void writeBothPlatforms() throws IOException {

    repository = directory.resolve("repository");
    localMavenRepository = directory.resolve("m2");

    write(repository.resolve("pom.xml"), """
        <project>
          <artifactId>root</artifactId>
          <version>1.0.0</version>
          <properties>
            <quarkus.version>4.0.0</quarkus.version>
          </properties>
        </project>
        """);
    write(repository.resolve("spring/pom.xml"), project("spring", """
        <properties>
          <spring.version>4.2.1</spring.version>
        </properties>
        """ + managed(
        imported("org.spring", "spring-bom", "${spring.version}"))));
    // the version stands in the root POM, as it does in some repositories
    write(repository.resolve("quarkus/pom.xml"), project("quarkus", managed(
        imported("org.quarkus", "quarkus-bom", "${quarkus.version}") + dependency("org.parent", "raised-by-the-parent",
            "3.0.0"))));

    writeBom("org.spring", "spring-bom", "4.2.1", managed(
        dependency("org.log", "log-api", "2.0.20") + dependency("org.spring", "only-spring",
            "1.6.8") + dependency("org.mail", "mail", "8.0.0") + imported("org.net", "net-bom", "4.2.22.Final")));
    writeBom("org.quarkus", "quarkus-bom", "4.0.0", managed(
        dependency("org.log", "log-api", "2.0.18") + dependency("org.mail", "mail", "8.0.0.CR2") + dependency("org.net",
            "net-core", "4.2.20.Final") + dependency("org.net", "net-http",
                "4.2.20.Final") + dependency("org.parent", "raised-by-the-parent", "2.0.0")));
    writeNetBom("4.2.22.Final");
    writeNetBom("4.2.20.Final");

  }

  @Test
  @DisplayName("Pins at the older version, and at the only version, pass")
  public void pinsAtTheOlderVersionPass() throws IOException {

    writeShared(managed(
        dependency("org.log", "log-api", "2.0.18") + dependency("org.spring", "only-spring", "1.6.8") + dependency(
            "org.net", "net-core", "4.2.20.Final") + dependency("org.parent", "raised-by-the-parent", "3.0.0")));

    assertDoesNotThrow(this::check);

  }

  @Test
  @DisplayName("A pin above the older BOM is reported with the version it has to be")
  public void aPinAboveABomIsReported() throws IOException {

    writeShared(managed(dependency("org.log", "log-api", "2.0.20")));

    assertReported(
        "core/pom.xml: org.log:log-api is 2.0.20, but it has to be 2.0.18 "
            + "(Spring Boot manages 2.0.20, Quarkus manages 2.0.18)");

  }

  @Test
  @DisplayName("A pin below both BOMs is reported, also when its version is a property")
  public void aPinBelowBothBomsIsReported() throws IOException {

    writeShared("""
        <properties>
          <log.version>2.0.17</log.version>
        </properties>
        """ + managed(dependency("org.log", "log-api", "${log.version}")));

    assertReported("org.log:log-api is 2.0.17, but it has to be 2.0.18");

  }

  @Test
  @DisplayName("A pin which only one platform manages has to be that version")
  public void aPinOfOnlyOnePlatformIsReported() throws IOException {

    writeShared(managed(dependency("org.spring", "only-spring", "1.6.7")));

    assertReported(
        "org.spring:only-spring is 1.6.7, but it has to be 1.6.8 "
            + "(Spring Boot manages 1.6.8, Quarkus manages none)");

  }

  @Test
  @DisplayName("A library which neither platform manages is sent to the root POM")
  public void aLibraryNeitherPlatformManagesIsReported() throws IOException {

    writeShared(managed(dependency("org.other", "other", "1.0")));

    assertReported("org.other:other is pinned, but neither platform manages it. Move it to the root POM.");

  }

  @Test
  @DisplayName("A POM which pins nothing is reported, because the test would check nothing")
  public void aPomWhichPinsNothingIsReported() throws IOException {

    writeShared("""
        <dependencies>
          <dependency>
            <groupId>org.log</groupId>
            <artifactId>log-api</artifactId>
          </dependency>
        </dependencies>
        """);

    assertReported("core/pom.xml pins no version.");

  }

  @Test
  @DisplayName("A pre-release of one platform is older than the release of the other")
  public void aPreReleaseIsOlderThanItsRelease() throws IOException {

    writeShared(managed(dependency("org.mail", "mail", "8.0.0")));
    assertReported("org.mail:mail is 8.0.0, but it has to be 8.0.0.CR2");

    writeShared(managed(dependency("org.mail", "mail", "8.0.0.CR2")));
    assertDoesNotThrow(this::check);

  }

  @Test
  @DisplayName("A version written at a dependency itself is compared, one of our own artifacts is not")
  public void aVersionAtADependencyIsCompared() throws IOException {

    writeShared(
        "<dependencies>"
            + dependency("org.log", "log-api", "2.0.20")
            + dependency("org.own", "own", "${project.version}")
            + "</dependencies>");

    final var message = assertReported("org.log:log-api is 2.0.20, but it has to be 2.0.18");
    assertFalse(message.contains("org.own"), message);

  }

  @Test
  @DisplayName("An imported BOM is compared library by library")
  public void anImportedBomIsCompared() throws IOException {

    writeShared(managed(imported("org.net", "net-bom", "4.2.22.Final")));
    final var message = assertReported(
        "core/pom.xml, import of org.net:net-bom: org.net:net-core is 4.2.22.Final, "
            + "but it has to be 4.2.20.Final");
    assertTrue(message.contains("org.net:net-http"), message);

    writeShared(managed(imported("org.net", "net-bom", "4.2.20.Final")));
    assertDoesNotThrow(this::check);

  }

  @Test
  @DisplayName("An entry of the POM itself wins over the BOM it imports")
  public void anEntryWinsOverAnImport() throws IOException {

    writeShared(managed(
        imported("org.net", "net-bom", "4.2.22.Final") + dependency("org.net", "net-core",
            "4.2.20.Final") + dependency("org.net", "net-http", "4.2.20.Final")));

    assertDoesNotThrow(this::check);

  }

  @Test
  @DisplayName("An exception with a reason at the pin is accepted, at an import as well")
  public void anExceptionWithAReasonIsAccepted() throws IOException {

    writeShared(managed(
        withComment("shared-version-exception: the older version has a known vulnerability",
            imported("org.net", "net-bom", "4.2.22.Final")) + withComment(
                "both platforms manage it.\n shared-version-exception: we need its new API",
                dependency("org.log", "log-api", "2.0.20"))));

    assertDoesNotThrow(this::check);

  }

  @Test
  @DisplayName("An exception without a reason is reported")
  public void anExceptionWithoutAReasonIsReported() throws IOException {

    writeShared(managed(
        withComment("shared-version-exception:", dependency("org.log", "log-api", "2.0.20"))));

    assertReported("the exception at org.log:log-api gives no reason");

  }

  @Test
  @DisplayName("An exception which is no longer needed is reported")
  public void anExceptionNoLongerNeededIsReported() throws IOException {

    writeShared(managed(
        withComment("shared-version-exception: we need its new API",
            dependency("org.log", "log-api", "2.0.18"))));

    assertReported("org.log:log-api fits both platforms, so its exception is no longer needed");

  }

  @Test
  @DisplayName("A BOM which is not in the local repository is reported with a way to get it")
  public void aMissingBomIsReported() throws IOException {

    writeShared(managed(imported("org.net", "net-bom", "9.9")));

    assertReported("The POM of org.net:net-bom:9.9 is not in the local Maven repository");

  }

  @Test
  @DisplayName("A platform POM which manages nothing is reported")
  public void aPlatformPomWhichManagesNothingIsReported() {

    final var failure = assertThrows(AssertionError.class,
        () -> SharedVersions
            .ofTheRepositoryAt(repository, localMavenRepository, "pom.xml", "quarkus/pom.xml"));

    assertTrue(failure.getMessage().startsWith("'pom.xml' manages no version"), failure.getMessage());

  }

  @ParameterizedTest(name = "{0} against {1}")
  @DisplayName("Versions are ordered by their numbers, and a pre-release comes before its release")
  @CsvSource({
      "2.0.18, 2.0.20, -1", "10.9.1, 10.10, -1", "8.0.0.CR2, 8.0.0, -1", "4.0.0-M8, 4.0.0-RC1, -1", "4.0.0-M8, 3.2.0, 1", "4.2.22.Final, 4.2.22, 0", "1.0.CR1, 1.0.1, -1", "2.0-SNAPSHOT, 2.0, -1", "33.5.0-jre, 33.4.0-jre, 1", "2.0, 2.0.0, 0", "1.0-alpha-2, 1.0-beta-1, -1"
  })
  public void versionsAreOrdered(
      final String first,
      final String second,
      final int expected) {

    assertEquals(expected, Integer.signum(SharedVersions.compareVersions(first, second)));
    assertEquals(-expected, Integer.signum(SharedVersions.compareVersions(second, first)));

  }

  private void check() {

    SharedVersions
        .ofTheRepositoryAt(repository, localMavenRepository, "spring/pom.xml", "quarkus/pom.xml")
        .areTheOlderOnesOfBothPlatforms(SHARED);

  }

  private String assertReported(
      final String expected) {

    final var message = assertThrows(AssertionError.class, this::check).getMessage();
    assertTrue(message.contains(expected), () -> "Expected '%s' in: %s".formatted(expected, message));
    return message;

  }

  private void writeShared(
      final String content) throws IOException {

    write(repository.resolve(SHARED), project("core", content));

  }

  /** A BOM which takes its version from its parent, as published BOMs do. */
  private void writeNetBom(
      final String version) throws IOException {

    writeBom("org.net", "net-parent", version, "<properties><net.version>%s</net.version></properties>"
        .formatted(version));
    writeBom("org.net", "net-bom", version, """
        <parent>
          <groupId>org.net</groupId>
          <artifactId>net-parent</artifactId>
          <version>%s</version>
        </parent>
        """.formatted(version) + managed(
        dependency("${project.groupId}", "net-core", "${project.version}") + dependency("org.net", "net-http",
            "${net.version}")));

  }

  private void writeBom(
      final String groupId,
      final String artifactId,
      final String version,
      final String content) throws IOException {

    write(
        localMavenRepository
            .resolve(groupId.replace('.', '/'))
            .resolve(artifactId)
            .resolve(version)
            .resolve("%s-%s.pom".formatted(artifactId, version)),
        """
            <project>
              <groupId>%s</groupId>
              <artifactId>%s</artifactId>
              <version>%s</version>
              %s
            </project>
            """.formatted(groupId, artifactId, version, content));

  }

  private static String project(
      final String artifactId,
      final String content) {

    return """
        <project>
          <parent>
            <groupId>org.own</groupId>
            <artifactId>root</artifactId>
            <version>1.0.0</version>
          </parent>
          <artifactId>%s</artifactId>
          %s
        </project>
        """.formatted(artifactId, content);

  }

  private static String managed(
      final String dependencies) {

    return "<dependencyManagement><dependencies>%s</dependencies></dependencyManagement>"
        .formatted(dependencies);

  }

  private static String dependency(
      final String groupId,
      final String artifactId,
      final String version) {

    return "<dependency><groupId>%s</groupId><artifactId>%s</artifactId><version>%s</version></dependency>"
        .formatted(groupId, artifactId, version);

  }

  private static String imported(
      final String groupId,
      final String artifactId,
      final String version) {

    return dependency(groupId, artifactId, version)
        .replace("</dependency>", "<type>pom</type><scope>import</scope></dependency>");

  }

  private static String withComment(
      final String comment,
      final String dependency) {

    return dependency.replace("<dependency>", "<dependency><!-- %s -->".formatted(comment));

  }

  private static void write(
      final Path file,
      final String content) throws IOException {

    Files.createDirectories(file.getParent());
    Files.writeString(file, content);

  }

}
