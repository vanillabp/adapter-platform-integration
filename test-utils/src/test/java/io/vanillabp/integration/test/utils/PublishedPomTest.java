package io.vanillabp.integration.test.utils;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/**
 * Each assertion runs against a small flattened POM which this test writes into a
 * temporary directory, one per case.
 * <p>
 * The POMs are written by the test, not checked in, for the same reason as in
 * {@link PublishedPomsTest}: a check which walks a repository would read an example of the
 * mistake as the mistake.
 */
@ExtendWith(SuppressOutputExtension.class)
public class PublishedPomTest {

  private static final String REPOSITORY = "https://github.com/someone/some-adapter";

  /** A POM which keeps every promise the class asks about. */
  private static final String A_POM_WHICH_KEEPS_ITS_PROMISES = """
      <project>
        <groupId>io.example</groupId>
        <artifactId>some-adapter</artifactId>
        <version>1.2.0</version>
        <url>https://github.com/someone/some-adapter</url>
        <licenses>
          <license>
            <url>https://www.apache.org/licenses/LICENSE-2.0.txt</url>
          </license>
        </licenses>
        <scm>
          <connection>scm:git:https://github.com/someone/some-adapter.git</connection>
          <developerConnection>scm:git:https://github.com/someone/some-adapter.git</developerConnection>
          <url>https://github.com/someone/some-adapter/tree/main</url>
        </scm>
        <dependencies>
          <dependency>
            <groupId>io.example</groupId>
            <artifactId>some-client</artifactId>
            <version>8.9.1</version>
          </dependency>
        </dependencies>
      </project>
      """;

  /** A BOM whose parent lies in another repository, so it writes its addresses itself. */
  private static final String A_BOM_PUBLISHED_AS_IT_IS_WRITTEN = """
      <project>
        <parent>
          <groupId>io.example</groupId>
          <artifactId>release-parent</artifactId>
          <version>2.0.0</version>
        </parent>
        <groupId>io.example</groupId>
        <artifactId>some-bom</artifactId>
        <version>1.2.0</version>
        <url>https://github.com/someone/some-adapter</url>
        <scm>
          <connection>scm:git:https://github.com/someone/some-adapter.git</connection>
          <developerConnection>scm:git:https://github.com/someone/some-adapter.git</developerConnection>
          <url>https://github.com/someone/some-adapter/tree/main</url>
        </scm>
      </project>
      """;

  @Test
  @DisplayName("A POM which keeps every promise passes all assertions")
  public void aPomWhichKeepsEveryPromisePasses(
      @TempDir final Path module) throws IOException {

    writeFlattenedPom(module, A_POM_WHICH_KEEPS_ITS_PROMISES);

    assertDoesNotThrow(() -> PublishedPom
        .ofTheModuleAt(module)
        .asksFor("io.example", "some-client", "8.9.1")
        .handsAnApplicationNothingToInherit()
        .pointsAt(REPOSITORY)
        .saysNothingAboutWhereWeDeploy());

  }

  @Test
  @DisplayName("The module under test is the working directory of the test")
  public void theModuleUnderTestIsTheWorkingDirectory(
      @TempDir final Path module) throws IOException {

    writeFlattenedPom(module, A_POM_WHICH_KEEPS_ITS_PROMISES);

    final var before = System.getProperty("user.dir");
    System.setProperty("user.dir", module.toString());
    try {
      assertDoesNotThrow(() -> PublishedPom
          .ofTheModuleUnderTest()
          .asksFor("io.example", "some-client", "8.9.1"));
    } finally {
      // every later test in this fork reads the property too
      System.setProperty("user.dir", before);
    }

  }

  @Test
  @DisplayName("A module without a flattened POM is reported, not passed")
  public void aMissingFlattenedPomIsReported(
      @TempDir final Path module) {

    final var failure = assertThrows(AssertionError.class,
        () -> PublishedPom.ofTheModuleAt(module));

    assertTrue(
        failure
            .getMessage()
            .contains("missing") && failure
                .getMessage()
                .contains("process-resources"),
        () -> "The failure does not say that the file is missing and which phase writes it: "
            + failure.getMessage());

  }

  @Test
  @DisplayName("A flattened POM which is no XML is reported with its path")
  public void aPomWhichIsNoXmlIsReported(
      @TempDir final Path module) throws IOException {

    writeFlattenedPom(module, "this is not a POM");

    final var failure = assertThrows(AssertionError.class,
        () -> PublishedPom.ofTheModuleAt(module));

    assertTrue(
        failure
            .getMessage()
            .contains("cannot be read") && failure
                .getMessage()
                .contains(PublishedPoms.THE_FLATTENED_POM),
        () -> "The failure does not name the file it could not read: "
            + failure.getMessage());

  }

  @Test
  @DisplayName("Another version of a dependency is reported with both versions")
  public void anotherVersionIsReported(
      @TempDir final Path module) throws IOException {

    writeFlattenedPom(module, A_POM_WHICH_KEEPS_ITS_PROMISES);

    final var failure = assertThrows(AssertionError.class,
        () -> PublishedPom
            .ofTheModuleAt(module)
            .asksFor("io.example", "some-client", "8.8.0"));

    assertTrue(
        failure
            .getMessage()
            .contains("asks for io.example:some-client 8.9.1, but this build was compiled "
                + "against 8.8.0"),
        () -> "The failure does not name both versions: "
            + failure.getMessage());

  }

  @Test
  @DisplayName("A dependency without a version is reported as asking for none")
  public void aDependencyWithoutAVersionIsReported(
      @TempDir final Path module) throws IOException {

    writeFlattenedPom(module, """
        <project>
          <artifactId>some-adapter</artifactId>
          <dependencies>
            <dependency>
              <groupId>io.example</groupId>
              <artifactId>some-client</artifactId>
            </dependency>
          </dependencies>
        </project>
        """);

    final var failure = assertThrows(AssertionError.class,
        () -> PublishedPom
            .ofTheModuleAt(module)
            .asksFor("io.example", "some-client", "8.9.1"));

    assertTrue(
        failure
            .getMessage()
            .contains("no version at all"),
        () -> "The failure does not say that the POM names no version: "
            + failure.getMessage());

  }

  @Test
  @DisplayName("A dependency the POM does not declare is reported with the file read")
  public void anUndeclaredDependencyIsReported(
      @TempDir final Path module) throws IOException {

    writeFlattenedPom(module, A_POM_WHICH_KEEPS_ITS_PROMISES);

    final var failure = assertThrows(AssertionError.class,
        () -> PublishedPom
            .ofTheModuleAt(module)
            .asksFor("io.example", "another-client", "1.0.0"));

    assertTrue(
        failure
            .getMessage()
            .contains("declares no dependency on io.example:another-client") && failure
                .getMessage()
                .contains(PublishedPoms.THE_FLATTENED_POM),
        () -> "The failure does not name the missing dependency and the file read: "
            + failure.getMessage());

  }

  @Test
  @DisplayName("A failure names the run the caller named")
  public void aFailureNamesTheRun(
      @TempDir final Path module) throws IOException {

    writeFlattenedPom(module, A_POM_WHICH_KEEPS_ITS_PROMISES);

    final var failure = assertThrows(AssertionError.class,
        () -> PublishedPom
            .ofTheModuleAt(module)
            .inTheRun("release line 8.8")
            .asksFor("io.example", "some-client", "8.8.0"));

    assertTrue(
        failure
            .getMessage()
            .contains("io.example:some-adapter:1.2.0 (release line 8.8)"),
        () -> "a red build has several runs to choose from and this message names none of "
            + "them: "
            + failure.getMessage());

  }

  @Test
  @DisplayName("A parent is reported")
  public void aParentIsReported(
      @TempDir final Path module) throws IOException {

    writeFlattenedPom(module, """
        <project>
          <parent>
            <artifactId>some-adapter-parent</artifactId>
          </parent>
          <artifactId>some-adapter</artifactId>
        </project>
        """);

    assertInheritanceIsReportedAs(module, "carries a parent.");

  }

  @Test
  @DisplayName("A dependencyManagement is reported")
  public void aDependencyManagementIsReported(
      @TempDir final Path module) throws IOException {

    writeFlattenedPom(module, """
        <project>
          <artifactId>some-adapter</artifactId>
          <dependencyManagement/>
        </project>
        """);

    assertInheritanceIsReportedAs(module, "carries a dependencyManagement.");

  }

  @Test
  @DisplayName("A parent and a dependencyManagement are reported together")
  public void aParentAndADependencyManagementAreReported(
      @TempDir final Path module) throws IOException {

    writeFlattenedPom(module, """
        <project>
          <parent>
            <artifactId>some-adapter-parent</artifactId>
          </parent>
          <artifactId>some-adapter</artifactId>
          <dependencyManagement/>
        </project>
        """);

    assertInheritanceIsReportedAs(module, "carries a parent and a dependencyManagement.");

  }

  @Test
  @DisplayName("Every wrong address is reported in one failure")
  public void everyWrongAddressIsReported(
      @TempDir final Path module) throws IOException {

    writeFlattenedPom(module, """
        <project>
          <artifactId>some-adapter</artifactId>
          <url>https://github.com/someone/some-adapter/some-adapter</url>
          <scm>
            <connection>scm:git:https://github.com/someone/some-adapter.git/some-adapter</connection>
            <url>https://github.com/someone/some-adapter/tree/main</url>
          </scm>
        </project>
        """);

    final var failure = assertThrows(AssertionError.class,
        () -> PublishedPom
            .ofTheModuleAt(module)
            .pointsAt(REPOSITORY));

    final var message = failure.getMessage();
    assertTrue(
        message.contains("<url> is 'https://github.com/someone/some-adapter/some-adapter'") && message
            .contains("<scm/connection> is "
                + "'scm:git:https://github.com/someone/some-adapter.git/some-adapter'") && message
                    .contains("<scm/developerConnection> is absent") && !message.contains("<scm/url>"),
        () -> "The failure does not list exactly the three wrong addresses: "
            + message);

  }

  @Test
  @DisplayName("A POM without any address is reported for all four")
  public void aPomWithoutAnyAddressIsReported(
      @TempDir final Path module) throws IOException {

    writeFlattenedPom(module, """
        <project>
          <artifactId>some-adapter</artifactId>
        </project>
        """);

    final var failure = assertThrows(AssertionError.class,
        () -> PublishedPom
            .ofTheModuleAt(module)
            .pointsAt(REPOSITORY));

    final var message = failure.getMessage();
    assertTrue(
        message.contains("<url> is absent") && message.contains("<scm/connection> is absent") && message
            .contains("<scm/developerConnection> is absent") && message.contains("<scm/url> is absent"),
        () -> "The failure does not list all four missing addresses: "
            + message);

  }

  @Test
  @DisplayName("A module which publishes its source POM passes with its own addresses, next to a parent")
  public void aSourcePomWithItsOwnAddressesPasses(
      @TempDir final Path module) throws IOException {

    writeSourcePom(module, A_BOM_PUBLISHED_AS_IT_IS_WRITTEN);

    assertDoesNotThrow(() -> PublishedPom
        .ofTheSourcePomAt(module)
        .pointsAt(REPOSITORY));

  }

  @Test
  @DisplayName("A source POM which dropped its url is reported, because it would inherit one")
  public void aSourcePomWithoutAUrlIsReported(
      @TempDir final Path module) throws IOException {

    writeSourcePom(module, A_BOM_PUBLISHED_AS_IT_IS_WRITTEN
        .replace("<url>https://github.com/someone/some-adapter</url>", ""));

    final var message = assertThrows(AssertionError.class,
        () -> PublishedPom
            .ofTheSourcePomAt(module)
            .pointsAt(REPOSITORY))
        .getMessage();

    assertTrue(
        message.contains("<url> is absent") && !message.contains("<scm/"),
        () -> "The failure does not name the missing url alone: "
            + message);

  }

  @Test
  @DisplayName("A source POM which dropped its scm is reported for all three addresses in it")
  public void aSourcePomWithoutAnScmIsReported(
      @TempDir final Path module) throws IOException {

    writeSourcePom(module, A_BOM_PUBLISHED_AS_IT_IS_WRITTEN
        .replaceAll("(?s)<scm>.*</scm>", ""));

    final var message = assertThrows(AssertionError.class,
        () -> PublishedPom
            .ofTheSourcePomAt(module)
            .pointsAt(REPOSITORY))
        .getMessage();

    assertTrue(
        !message.contains("<url> is") && message.contains("<scm/connection> is absent") && message
            .contains("<scm/developerConnection> is absent") && message.contains("<scm/url> is absent"),
        () -> "The failure does not name the three missing scm addresses alone: "
            + message);

  }

  @Test
  @DisplayName("A missing source POM is reported without a word about the flatten plugin")
  public void aMissingSourcePomIsReported(
      @TempDir final Path module) {

    final var message = assertThrows(AssertionError.class,
        () -> PublishedPom.ofTheSourcePomAt(module)).getMessage();

    assertTrue(
        message.contains("There is no POM at") && !message.contains("flatten"),
        () -> "The failure sends the reader to the wrong place: "
            + message);

  }

  @Test
  @DisplayName("A distributionManagement is reported with the way to remove it")
  public void aDistributionManagementIsReported(
      @TempDir final Path module) throws IOException {

    writeFlattenedPom(module, """
        <project>
          <artifactId>some-adapter</artifactId>
          <distributionManagement/>
        </project>
        """);

    final var failure = assertThrows(AssertionError.class,
        () -> PublishedPom
            .ofTheModuleAt(module)
            .saysNothingAboutWhereWeDeploy());

    assertTrue(
        failure
            .getMessage()
            .contains("<distributionManagement>remove</distributionManagement>"),
        () -> "The failure does not say how to remove it from the published POM: "
            + failure.getMessage());

  }

  private static void writeSourcePom(
      final Path module,
      final String content) throws IOException {

    Files.writeString(module.resolve(PublishedPoms.THE_SOURCE_POM), content);

  }

  /** Asserts that the inheritance check fails and says what the POM carries. */
  private static void assertInheritanceIsReportedAs(
      final Path module,
      final String expected) {

    final var failure = assertThrows(AssertionError.class,
        () -> PublishedPom
            .ofTheModuleAt(module)
            .handsAnApplicationNothingToInherit());

    assertTrue(
        failure
            .getMessage()
            .contains(expected),
        () -> "The failure does not say '"
            + expected
            + "': "
            + failure.getMessage());

  }

  /** Writes the flattened POM of one module. */
  private static void writeFlattenedPom(
      final Path module,
      final String content) throws IOException {

    Files.writeString(module.resolve(PublishedPoms.THE_FLATTENED_POM), content);

  }

}
