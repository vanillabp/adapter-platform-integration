package io.vanillabp.integration.test.utils;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.function.Supplier;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/**
 * The assertion runs against small repositories which this test writes into a temporary
 * directory, one per case.
 * <p>
 * The POMs are written by the test, not checked in. Every check which walks this
 * repository reads each file named {@code pom.xml} in the source tree. An example of the
 * mistake stored there would be reported as the mistake.
 */
@ExtendWith(SuppressOutputExtension.class)
public class PublishedPomsTest {

  private static final Set<String> THE_TOOLS = Set
      .of("org.projectlombok:lombok", "org.mapstruct:mapstruct-processor");

  @Test
  @DisplayName("A repository which keeps its tools to itself passes")
  public void aRepositoryWhichKeepsItsToolsToItselfPasses(
      @TempDir final Path root) throws IOException {

    writePom(root, PublishedPoms.THE_SOURCE_POM, """
        <project>
          <artifactId>root</artifactId>
          <dependencyManagement>
            <dependencies>
              <dependency>
                <groupId>org.projectlombok</groupId>
                <artifactId>lombok</artifactId>
                <version>1.18.42</version>
                <scope>provided</scope>
              </dependency>
            </dependencies>
          </dependencyManagement>
          <dependencies>
            <dependency>
              <groupId>org.projectlombok</groupId>
              <artifactId>lombok</artifactId>
              <scope>provided</scope>
            </dependency>
            <dependency>
              <groupId>org.mapstruct</groupId>
              <artifactId>mapstruct-processor</artifactId>
              <scope>test</scope>
            </dependency>
            <dependency>
              <groupId>org.mapstruct</groupId>
              <artifactId>mapstruct</artifactId>
            </dependency>
          </dependencies>
        </project>
        """);

    assertDoesNotThrow(
        () -> PublishedPoms
            .ofTheRepositoryAt(root, PublishedPoms.THE_SOURCE_POM)
            .handAnApplicationNoToolOfTheBuild(THE_TOOLS));

  }

  @Test
  @DisplayName("A tool declared at compile scope is reported with the file which declares it")
  public void aToolDeclaredAtCompileScopeIsReported(
      @TempDir final Path root) throws IOException {

    writePom(root, PublishedPoms.THE_SOURCE_POM, """
        <project>
          <artifactId>root</artifactId>
        </project>
        """);
    writePom(root.resolve("runtime"), PublishedPoms.THE_SOURCE_POM, """
        <project>
          <artifactId>runtime</artifactId>
          <dependencies>
            <dependency>
              <groupId>org.projectlombok</groupId>
              <artifactId>lombok</artifactId>
              <scope>compile</scope>
            </dependency>
          </dependencies>
        </project>
        """);

    final var failure = assertThrows(AssertionError.class,
        () -> PublishedPoms
            .ofTheRepositoryAt(root, PublishedPoms.THE_SOURCE_POM)
            .handAnApplicationNoToolOfTheBuild(THE_TOOLS));

    assertTrue(
        failure
            .getMessage()
            .contains("runtime/pom.xml declares org.projectlombok:lombok with scope compile"),
        () -> "The failure does not say which file declares the tool: "
            + failure.getMessage());

  }

  @Test
  @DisplayName("A declaration without a scope is reported rather than ending in a NullPointerException")
  public void aDeclarationWithoutAScopeIsReported(
      @TempDir final Path root) throws IOException {

    writePom(root, PublishedPoms.THE_SOURCE_POM, """
        <project>
          <artifactId>root</artifactId>
          <dependencies>
            <dependency>
              <groupId>org.projectlombok</groupId>
              <artifactId>lombok</artifactId>
            </dependency>
          </dependencies>
        </project>
        """);

    final var failure = assertThrows(AssertionError.class,
        () -> PublishedPoms
            .ofTheRepositoryAt(root, PublishedPoms.THE_SOURCE_POM)
            .handAnApplicationNoToolOfTheBuild(THE_TOOLS));

    assertTrue(
        failure
            .getMessage()
            .contains("with scope compile, because it names none"),
        () -> "The failure does not say that a missing scope means compile: "
            + failure.getMessage());

  }

  @Test
  @DisplayName("A tool a dependencyManagement marks optional is reported as a promise which is not kept")
  public void aToolManagedAsOptionalIsReported(
      @TempDir final Path root) throws IOException {

    writePom(root, PublishedPoms.THE_SOURCE_POM, """
        <project>
          <artifactId>root</artifactId>
          <dependencyManagement>
            <dependencies>
              <dependency>
                <groupId>org.projectlombok</groupId>
                <artifactId>lombok</artifactId>
                <version>1.18.42</version>
                <optional>true</optional>
              </dependency>
            </dependencies>
          </dependencyManagement>
          <dependencies>
            <dependency>
              <groupId>org.projectlombok</groupId>
              <artifactId>lombok</artifactId>
              <scope>provided</scope>
            </dependency>
          </dependencies>
        </project>
        """);

    final var failure = assertThrows(AssertionError.class,
        () -> PublishedPoms
            .ofTheRepositoryAt(root, PublishedPoms.THE_SOURCE_POM)
            .handAnApplicationNoToolOfTheBuild(THE_TOOLS));

    assertTrue(
        failure
            .getMessage()
            .contains("pom.xml manages org.projectlombok:lombok as optional"),
        () -> "The failure does not name the management entry: "
            + failure.getMessage());
    assertFalse(
        failure
            .getMessage()
            .contains("is declared so that applications get it"),
        () -> "The failure reports a declaration although every declaration is fine: "
            + failure.getMessage());

  }

  @Test
  @DisplayName("Both mistakes at once are reported as two separate messages")
  public void bothMistakesAtOnceAreReportedSeparately(
      @TempDir final Path root) throws IOException {

    writePom(root, PublishedPoms.THE_SOURCE_POM, """
        <project>
          <artifactId>root</artifactId>
          <dependencyManagement>
            <dependencies>
              <dependency>
                <groupId>org.projectlombok</groupId>
                <artifactId>lombok</artifactId>
                <version>1.18.42</version>
                <optional>true</optional>
              </dependency>
            </dependencies>
          </dependencyManagement>
          <dependencies>
            <dependency>
              <groupId>org.projectlombok</groupId>
              <artifactId>lombok</artifactId>
            </dependency>
          </dependencies>
        </project>
        """);

    final var failure = assertThrows(AssertionError.class,
        () -> PublishedPoms
            .ofTheRepositoryAt(root, PublishedPoms.THE_SOURCE_POM)
            .handAnApplicationNoToolOfTheBuild(THE_TOOLS));

    assertTrue(
        failure
            .getMessage()
            .contains("is declared so that applications get it"),
        () -> "The failure does not report the declaration: "
            + failure.getMessage());
    assertTrue(
        failure
            .getMessage()
            .contains("which is a promise Maven never keeps"),
        () -> "The failure does not report the management entry: "
            + failure.getMessage());

  }

  @Test
  @DisplayName("A tool only a plugin uses is no finding")
  public void aToolOnlyAPluginUsesIsNoFinding(
      @TempDir final Path root) throws IOException {

    writePom(root, PublishedPoms.THE_SOURCE_POM, """
        <project>
          <artifactId>root</artifactId>
          <build>
            <plugins>
              <plugin>
                <artifactId>maven-compiler-plugin</artifactId>
                <dependencies>
                  <dependency>
                    <groupId>org.projectlombok</groupId>
                    <artifactId>lombok</artifactId>
                    <version>1.18.42</version>
                  </dependency>
                </dependencies>
              </plugin>
            </plugins>
          </build>
        </project>
        """);

    assertDoesNotThrow(
        () -> PublishedPoms
            .ofTheRepositoryAt(root, PublishedPoms.THE_SOURCE_POM)
            .handAnApplicationNoToolOfTheBuild(THE_TOOLS));

  }

  @Test
  @DisplayName("A declaration which says optional itself is no finding, because Maven keeps that flag")
  public void aDeclarationWhichSaysOptionalItselfIsNoFinding(
      @TempDir final Path root) throws IOException {

    writePom(root, PublishedPoms.THE_SOURCE_POM, """
        <project>
          <artifactId>root</artifactId>
          <dependencies>
            <dependency>
              <groupId>org.projectlombok</groupId>
              <artifactId>lombok</artifactId>
              <optional>true</optional>
            </dependency>
          </dependencies>
        </project>
        """);

    assertDoesNotThrow(
        () -> PublishedPoms
            .ofTheRepositoryAt(root, PublishedPoms.THE_SOURCE_POM)
            .handAnApplicationNoToolOfTheBuild(THE_TOOLS));

  }

  @Test
  @DisplayName("The caller's choice of file decides what is read")
  public void theCallersChoiceOfFileDecidesWhatIsRead(
      @TempDir final Path root) throws IOException {

    writePom(root, PublishedPoms.THE_SOURCE_POM, """
        <project>
          <artifactId>root</artifactId>
          <dependencies>
            <dependency>
              <groupId>org.projectlombok</groupId>
              <artifactId>lombok</artifactId>
            </dependency>
          </dependencies>
        </project>
        """);
    writePom(root, PublishedPoms.THE_FLATTENED_POM, """
        <project>
          <artifactId>root</artifactId>
          <dependencies>
            <dependency>
              <groupId>org.projectlombok</groupId>
              <artifactId>lombok</artifactId>
              <version>1.18.42</version>
              <scope>provided</scope>
            </dependency>
          </dependencies>
        </project>
        """);

    assertDoesNotThrow(
        () -> PublishedPoms
            .ofTheRepositoryAt(root, PublishedPoms.THE_FLATTENED_POM)
            .handAnApplicationNoToolOfTheBuild(THE_TOOLS),
        "The flattened file resolves the scope, so reading it must accept this module");
    assertThrows(AssertionError.class,
        () -> PublishedPoms
            .ofTheRepositoryAt(root, PublishedPoms.THE_SOURCE_POM)
            .handAnApplicationNoToolOfTheBuild(THE_TOOLS),
        "The source file names no scope, so reading it must report this module");

  }

  @Test
  @DisplayName("A module without a flattened file is read from its source POM")
  public void aModuleWithoutAFlattenedFileIsReadFromItsSource(
      @TempDir final Path root) throws IOException {

    writePom(root, PublishedPoms.THE_SOURCE_POM, """
        <project>
          <artifactId>root</artifactId>
          <packaging>pom</packaging>
          <dependencies>
            <dependency>
              <groupId>org.projectlombok</groupId>
              <artifactId>lombok</artifactId>
            </dependency>
          </dependencies>
        </project>
        """);
    writePom(root.resolve("runtime"), PublishedPoms.THE_SOURCE_POM, """
        <project>
          <artifactId>runtime</artifactId>
        </project>
        """);
    writePom(root.resolve("runtime"), PublishedPoms.THE_FLATTENED_POM, """
        <project>
          <artifactId>runtime</artifactId>
        </project>
        """);

    final var failure = assertThrows(AssertionError.class,
        () -> PublishedPoms
            .ofTheRepositoryAt(root, PublishedPoms.THE_FLATTENED_POM)
            .handAnApplicationNoToolOfTheBuild(THE_TOOLS));

    assertTrue(
        failure
            .getMessage()
            .contains("pom.xml declares org.projectlombok:lombok"),
        () -> "The module which flattens nothing was not read at all: "
            + failure.getMessage());

  }

  @Test
  @DisplayName("A flattened file the build never wrote ends the test instead of passing it")
  public void aFlattenedFileTheBuildNeverWroteEndsTheTest(
      @TempDir final Path root) throws IOException {

    writePom(root, PublishedPoms.THE_SOURCE_POM, """
        <project>
          <artifactId>root</artifactId>
        </project>
        """);

    final var failure = assertThrows(AssertionError.class,
        () -> PublishedPoms
            .ofTheRepositoryAt(root, PublishedPoms.THE_FLATTENED_POM));

    assertTrue(
        failure
            .getMessage()
            .contains("process-resources"),
        () -> "The failure does not say which phase writes the file: "
            + failure.getMessage());

  }

  @Test
  @DisplayName("What a build wrote below target is left out")
  public void whatABuildWroteBelowTargetIsLeftOut(
      @TempDir final Path root) throws IOException {

    writePom(root, PublishedPoms.THE_SOURCE_POM, """
        <project>
          <artifactId>root</artifactId>
        </project>
        """);
    writePom(root.resolve("target").resolve("test-classes").resolve("example"),
        PublishedPoms.THE_SOURCE_POM, """
            <project>
              <artifactId>example</artifactId>
              <dependencies>
                <dependency>
                  <groupId>org.projectlombok</groupId>
                  <artifactId>lombok</artifactId>
                </dependency>
              </dependencies>
            </project>
            """);

    assertDoesNotThrow(
        () -> PublishedPoms
            .ofTheRepositoryAt(root, PublishedPoms.THE_SOURCE_POM)
            .handAnApplicationNoToolOfTheBuild(THE_TOOLS));

  }

  @Test
  @DisplayName("The repository root is found above the module which runs the test")
  public void theRepositoryRootIsFoundAboveTheModuleWhichRunsTheTest(
      @TempDir final Path root) throws IOException {

    writePom(root, PublishedPoms.THE_SOURCE_POM, """
        <project>
          <artifactId>root</artifactId>
          <dependencies>
            <dependency>
              <groupId>org.projectlombok</groupId>
              <artifactId>lombok</artifactId>
            </dependency>
          </dependencies>
        </project>
        """);
    final var module = root.resolve("runtime");
    writePom(module, PublishedPoms.THE_SOURCE_POM, """
        <project>
          <artifactId>runtime</artifactId>
        </project>
        """);

    final var failure = whileTheWorkingDirectoryIs(module,
        () -> assertThrows(AssertionError.class,
            () -> PublishedPoms
                .ofTheRepositoryUnderTest(PublishedPoms.THE_SOURCE_POM)
                .handAnApplicationNoToolOfTheBuild(THE_TOOLS)));

    assertTrue(
        failure
            .getMessage()
            .contains("pom.xml declares org.projectlombok:lombok"),
        () -> "The POM above the module running the test was not read: "
            + failure.getMessage());

  }

  @Test
  @DisplayName("A working directory which is no module says so")
  public void aWorkingDirectoryWhichIsNoModuleSaysSo(
      @TempDir final Path somewhere) {

    final var failure = whileTheWorkingDirectoryIs(somewhere,
        () -> assertThrows(AssertionError.class,
            () -> PublishedPoms.ofTheRepositoryUnderTest(PublishedPoms.THE_SOURCE_POM)));

    assertTrue(
        failure
            .getMessage()
            .contains("holds no pom.xml"),
        () -> "The failure does not say what is missing: "
            + failure.getMessage());

  }

  @Test
  @DisplayName("A version which is a property of the file itself is no finding")
  public void aVersionWhichIsAPropertyOfTheFileItselfIsNoFinding(
      @TempDir final Path root) throws IOException {

    writePom(root, PublishedPoms.THE_SOURCE_POM, """
        <project>
          <artifactId>root</artifactId>
          <properties>
            <liquibase.version>5.0.4</liquibase.version>
          </properties>
          <dependencies>
            <dependency>
              <groupId>org.liquibase</groupId>
              <artifactId>liquibase-core</artifactId>
              <version>${liquibase.version}</version>
            </dependency>
            <dependency>
              <groupId>io.vanillabp</groupId>
              <artifactId>sibling</artifactId>
              <version>${project.version}</version>
            </dependency>
          </dependencies>
        </project>
        """);

    assertDoesNotThrow(
        () -> PublishedPoms
            .ofTheRepositoryAt(root, PublishedPoms.THE_SOURCE_POM)
            .handAnApplicationNoPropertyInsteadOfAValue());

  }

  @Test
  @DisplayName("A version which is a property of a POM further up is reported")
  public void aVersionWhichIsAPropertyOfAPomFurtherUpIsReported(
      @TempDir final Path root) throws IOException {

    writePom(root, PublishedPoms.THE_SOURCE_POM, """
        <project>
          <artifactId>root</artifactId>
          <properties>
            <mapstruct.version>1.6.3</mapstruct.version>
          </properties>
        </project>
        """);
    writePom(root.resolve("runtime"), PublishedPoms.THE_SOURCE_POM, """
        <project>
          <artifactId>runtime</artifactId>
          <dependencies>
            <dependency>
              <groupId>org.mapstruct</groupId>
              <artifactId>mapstruct</artifactId>
              <version>${mapstruct.version}</version>
            </dependency>
          </dependencies>
        </project>
        """);

    final var failure = assertThrows(AssertionError.class,
        () -> PublishedPoms
            .ofTheRepositoryAt(root, PublishedPoms.THE_SOURCE_POM)
            .handAnApplicationNoPropertyInsteadOfAValue());

    assertTrue(
        failure
            .getMessage()
            .contains(
                "runtime/pom.xml declares org.mapstruct:mapstruct, version ${mapstruct.version}"),
        () -> "The failure does not name the file, the dependency and the property: "
            + failure.getMessage());

  }

  @Test
  @DisplayName("A BOM import whose version is a property of a POM further up is reported")
  public void aBomImportWhoseVersionComesFromFurtherUpIsReported(
      @TempDir final Path root) throws IOException {

    writePom(root, PublishedPoms.THE_SOURCE_POM, """
        <project>
          <artifactId>root</artifactId>
          <dependencyManagement>
            <dependencies>
              <dependency>
                <groupId>io.quarkus</groupId>
                <artifactId>quarkus-bom</artifactId>
                <version>${quarkus.version}</version>
                <type>pom</type>
                <scope>import</scope>
              </dependency>
            </dependencies>
          </dependencyManagement>
        </project>
        """);

    final var failure = assertThrows(AssertionError.class,
        () -> PublishedPoms
            .ofTheRepositoryAt(root, PublishedPoms.THE_SOURCE_POM)
            .handAnApplicationNoPropertyInsteadOfAValue());

    assertTrue(
        failure
            .getMessage()
            .contains("pom.xml manages io.quarkus:quarkus-bom, version ${quarkus.version}"),
        () -> "The failure does not name the management entry: "
            + failure.getMessage());

  }

  @Test
  @DisplayName("A scope and an exclusion are read as well as a version")
  public void aScopeAndAnExclusionAreReadAsWellAsAVersion(
      @TempDir final Path root) throws IOException {

    writePom(root, PublishedPoms.THE_SOURCE_POM, """
        <project>
          <artifactId>root</artifactId>
          <dependencies>
            <dependency>
              <groupId>org.example</groupId>
              <artifactId>library</artifactId>
              <version>1.0.0</version>
              <scope>${library.scope}</scope>
              <exclusions>
                <exclusion>
                  <groupId>${unwanted.group}</groupId>
                  <artifactId>unwanted</artifactId>
                </exclusion>
              </exclusions>
            </dependency>
          </dependencies>
        </project>
        """);

    final var failure = assertThrows(AssertionError.class,
        () -> PublishedPoms
            .ofTheRepositoryAt(root, PublishedPoms.THE_SOURCE_POM)
            .handAnApplicationNoPropertyInsteadOfAValue());

    assertTrue(
        failure
            .getMessage()
            .contains("scope ${library.scope}"),
        () -> "The failure does not report the scope: "
            + failure.getMessage());
    assertTrue(
        failure
            .getMessage()
            .contains("exclusion groupId ${unwanted.group}"),
        () -> "The failure does not report the exclusion: "
            + failure.getMessage());

  }

  @Test
  @DisplayName("A dependency a parent manages passes, because its version is no property")
  public void aDependencyAParentManagesPasses(
      @TempDir final Path root) throws IOException {

    writePom(root, PublishedPoms.THE_SOURCE_POM, """
        <project>
          <artifactId>root</artifactId>
          <properties>
            <liquibase.version>5.0.4</liquibase.version>
          </properties>
          <dependencyManagement>
            <dependencies>
              <dependency>
                <groupId>org.liquibase</groupId>
                <artifactId>liquibase-core</artifactId>
                <version>${liquibase.version}</version>
              </dependency>
            </dependencies>
          </dependencyManagement>
        </project>
        """);
    writePom(root.resolve("runtime"), PublishedPoms.THE_SOURCE_POM, """
        <project>
          <artifactId>runtime</artifactId>
          <dependencies>
            <dependency>
              <groupId>org.liquibase</groupId>
              <artifactId>liquibase-core</artifactId>
            </dependency>
          </dependencies>
        </project>
        """);

    assertDoesNotThrow(
        () -> PublishedPoms
            .ofTheRepositoryAt(root, PublishedPoms.THE_SOURCE_POM)
            .handAnApplicationNoPropertyInsteadOfAValue());

  }

  @Test
  @DisplayName("A property only a plugin uses is no finding")
  public void aPropertyOnlyAPluginUsesIsNoFinding(
      @TempDir final Path root) throws IOException {

    writePom(root, PublishedPoms.THE_SOURCE_POM, """
        <project>
          <artifactId>root</artifactId>
          <build>
            <plugins>
              <plugin>
                <groupId>org.liquibase</groupId>
                <artifactId>liquibase-maven-plugin</artifactId>
                <version>${liquibase.version}</version>
              </plugin>
            </plugins>
          </build>
        </project>
        """);

    assertDoesNotThrow(
        () -> PublishedPoms
            .ofTheRepositoryAt(root, PublishedPoms.THE_SOURCE_POM)
            .handAnApplicationNoPropertyInsteadOfAValue());

  }

  /** The import of the Spring Boot BOM, as a platform parent writes it. */
  private static final String SPRING_BOOT_BOM = """
      <dependencyManagement>
        <dependencies>
          <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-dependencies</artifactId>
            <version>4.1.3</version>
            <type>pom</type>
            <scope>import</scope>
          </dependency>
        </dependencies>
      </dependencyManagement>
      """;

  /** The import of the Quarkus BOM, as a platform parent writes it. */
  private static final String QUARKUS_BOM = """
      <dependencyManagement>
        <dependencies>
          <dependency>
            <groupId>io.quarkus</groupId>
            <artifactId>quarkus-bom</artifactId>
            <version>3.40.2</version>
            <type>pom</type>
            <scope>import</scope>
          </dependency>
        </dependencies>
      </dependencyManagement>
      """;

  @Test
  @DisplayName("A repository whose platform parents each import their own BOM passes")
  public void aRepositoryWhosePlatformParentsEachImportTheirOwnBomPasses(
      @TempDir final Path root) throws IOException {

    writePom(root, PublishedPoms.THE_SOURCE_POM, """
        <project>
          <artifactId>root</artifactId>
        </project>
        """);
    writePom(root.resolve("spring-boot"), PublishedPoms.THE_SOURCE_POM, """
        <project>
          <parent>
            <artifactId>root</artifactId>
          </parent>
          <artifactId>spring-boot-parent</artifactId>
          %s
        </project>
        """.formatted(SPRING_BOOT_BOM));
    writePom(root.resolve("spring-boot/runtime"), PublishedPoms.THE_SOURCE_POM, """
        <project>
          <parent>
            <artifactId>spring-boot-parent</artifactId>
          </parent>
          <artifactId>spring-boot-runtime</artifactId>
        </project>
        """);
    writePom(root.resolve("quarkus"), PublishedPoms.THE_SOURCE_POM, """
        <project>
          <parent>
            <artifactId>root</artifactId>
          </parent>
          <artifactId>quarkus-parent</artifactId>
          %s
        </project>
        """.formatted(QUARKUS_BOM));
    writePom(root.resolve("quarkus/runtime"), PublishedPoms.THE_SOURCE_POM, """
        <project>
          <parent>
            <artifactId>quarkus-parent</artifactId>
          </parent>
          <artifactId>quarkus-runtime</artifactId>
        </project>
        """);

    assertDoesNotThrow(
        () -> PublishedPoms
            .ofTheRepositoryAt(root, PublishedPoms.THE_SOURCE_POM)
            .onlyOnePlatformBomPerModule());

  }

  @Test
  @DisplayName("A platform BOM in the root POM is reported, because every module inherits it")
  public void aPlatformBomInTheRootPomIsReported(
      @TempDir final Path root) throws IOException {

    writePom(root, PublishedPoms.THE_SOURCE_POM, """
        <project>
          <artifactId>root</artifactId>
          %s
        </project>
        """.formatted(SPRING_BOOT_BOM));

    final var failure = assertThrows(AssertionError.class,
        () -> PublishedPoms
            .ofTheRepositoryAt(root, PublishedPoms.THE_SOURCE_POM)
            .onlyOnePlatformBomPerModule());

    assertTrue(
        failure
            .getMessage()
            .contains(
                "pom.xml, the root POM, imports org.springframework.boot:spring-boot-dependencies"),
        () -> "The failure does not name the import of the root POM: "
            + failure.getMessage());

  }

  @Test
  @DisplayName("A module whose chain of parents brings both BOMs is reported with each import")
  public void aModuleWhoseChainOfParentsBringsBothBomsIsReported(
      @TempDir final Path root) throws IOException {

    writePom(root, PublishedPoms.THE_SOURCE_POM, """
        <project>
          <artifactId>root</artifactId>
        </project>
        """);
    writePom(root.resolve("integration"), PublishedPoms.THE_SOURCE_POM, """
        <project>
          <parent>
            <artifactId>root</artifactId>
          </parent>
          <artifactId>integration-parent</artifactId>
          %s
        </project>
        """.formatted(SPRING_BOOT_BOM));
    writePom(root.resolve("integration/quarkus"), PublishedPoms.THE_SOURCE_POM, """
        <project>
          <parent>
            <artifactId>integration-parent</artifactId>
          </parent>
          <artifactId>quarkus-runtime</artifactId>
          %s
        </project>
        """.formatted(QUARKUS_BOM));

    final var failure = assertThrows(AssertionError.class,
        () -> PublishedPoms
            .ofTheRepositoryAt(root, PublishedPoms.THE_SOURCE_POM)
            .onlyOnePlatformBomPerModule());

    final var module = Path.of("integration", "quarkus", PublishedPoms.THE_SOURCE_POM);
    final var parent = Path.of("integration", PublishedPoms.THE_SOURCE_POM);
    assertTrue(
        failure
            .getMessage()
            .contains("%s gets both: %s imports io.quarkus:quarkus-bom, %s imports "
                .formatted(module, module, parent)
                + "org.springframework.boot:spring-boot-dependencies"),
        () -> "The failure does not name the module and both imports: "
            + failure.getMessage());
    assertFalse(
        failure
            .getMessage()
            .contains("the root POM"),
        () -> "The root POM imports nothing, but is reported: "
            + failure.getMessage());

  }

  @Test
  @DisplayName("A parent spring-boot-starter-parent counts as the Spring Boot BOM")
  public void aParentSpringBootStarterParentCountsAsTheSpringBootBom(
      @TempDir final Path root) throws IOException {

    writePom(root, PublishedPoms.THE_SOURCE_POM, """
        <project>
          <artifactId>root</artifactId>
        </project>
        """);
    writePom(root.resolve("application"), PublishedPoms.THE_SOURCE_POM, """
        <project>
          <parent>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-parent</artifactId>
            <relativePath/>
          </parent>
          <artifactId>application</artifactId>
          %s
        </project>
        """.formatted(QUARKUS_BOM));

    final var failure = assertThrows(AssertionError.class,
        () -> PublishedPoms
            .ofTheRepositoryAt(root, PublishedPoms.THE_SOURCE_POM)
            .onlyOnePlatformBomPerModule());

    assertTrue(
        failure
            .getMessage()
            .contains("has the parent org.springframework.boot:spring-boot-starter-parent"),
        () -> "The failure does not name the parent: "
            + failure.getMessage());

  }

  @Test
  @DisplayName("A parent found at the relativePath with another artifactId ends the chain")
  public void aParentWithAnotherArtifactIdEndsTheChain(
      @TempDir final Path root) throws IOException {

    writePom(root, PublishedPoms.THE_SOURCE_POM, """
        <project>
          <artifactId>root</artifactId>
        </project>
        """);
    writePom(root.resolve("spring-boot"), PublishedPoms.THE_SOURCE_POM, """
        <project>
          <parent>
            <artifactId>root</artifactId>
          </parent>
          <artifactId>spring-boot-parent</artifactId>
          %s
        </project>
        """.formatted(SPRING_BOOT_BOM));
    // Maven finds a parent at '../pom.xml' only where that file carries the artifactId the
    // child names. This one names a parent from outside the repository.
    writePom(root.resolve("spring-boot/quarkus-example"), PublishedPoms.THE_SOURCE_POM, """
        <project>
          <parent>
            <artifactId>parent-from-somewhere-else</artifactId>
          </parent>
          <artifactId>quarkus-example</artifactId>
          %s
        </project>
        """.formatted(QUARKUS_BOM));

    assertDoesNotThrow(
        () -> PublishedPoms
            .ofTheRepositoryAt(root, PublishedPoms.THE_SOURCE_POM)
            .onlyOnePlatformBomPerModule());

  }

  /**
   * Runs something while the working directory, which the assertion reads, is set to the
   * given directory. The property is put back afterwards, because every later test in this
   * fork reads it too.
   */
  private static AssertionError whileTheWorkingDirectoryIs(
      final Path directory,
      final Supplier<AssertionError> what) {

    final var before = System.getProperty("user.dir");
    System.setProperty("user.dir", directory.toString());
    try {
      return what.get();
    } finally {
      System.setProperty("user.dir", before);
    }

  }

  /** Writes one POM, creating the module's directory where it is not there yet. */
  private static void writePom(
      final Path module,
      final String fileName,
      final String content) throws IOException {

    Files.createDirectories(module);
    Files.writeString(module.resolve(fileName), content);

  }

}
