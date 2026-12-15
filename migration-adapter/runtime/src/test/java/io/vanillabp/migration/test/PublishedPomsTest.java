package io.vanillabp.migration.test;

import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import io.vanillabp.integration.test.utils.PublishedPom;
import io.vanillabp.integration.test.utils.PublishedPoms;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * What the POMs of this repository hand an application: no tool which only translates our
 * source, and no property where a version belongs.
 * <p>
 * Lombok and the two platform processors do their work while javac runs. They have nothing
 * left to do once the class file exists. An application asked for a workflow engine, not
 * for them. Every jar it did not ask for is one more thing to scan, to ship, and to answer a
 * CVE report about. The scope which says that is {@code provided}. It puts the jar on our
 * own compile path and hands it to nobody.
 * <p>
 * The second assertion is about the versions in those POMs. A version written as
 * {@code ${some.version}} resolves in our own build, where the POM which holds the value is
 * in the reactor. It stops resolving for a consumer on the day that POM stops defining the
 * property. On 2026-09-27 that turned every Quarkus blueprint red, while this repository
 * stayed green.
 * <p>
 * What the checks know sits in {@link PublishedPoms} of the module 'test-utils'. Every
 * repository of VanillaBP can make these mistakes, and they all make them in the same way.
 * This test is the caller which names the file this repository publishes and the tools
 * this build uses.
 * <p>
 * The third assertion is about the platform BOMs. A Spring Boot module takes the Spring Boot
 * BOM, a Quarkus module the Quarkus BOM, and the root POM takes neither. A module which gets
 * both builds with versions the other platform chose.
 * <p>
 * This repository publishes the POM which the flatten plugin writes, so the first two checks
 * read that file. It is what an application resolves. A module which has not written the file
 * yet in this run, because it comes later in the reactor, is read from its source POM. The
 * third check reads the source POMs in any case, because only they name the parents and the
 * imports.
 * <p>
 * The fourth assertion is about the addresses in the POM of this module. Maven appends the
 * name of each module to the url and the scm addresses it inherits, and such an address opens
 * nothing. This module inherits them through two parents, like the published modules of both
 * platforms. So if the root POM stops switching the appending off, this module shows it too.
 * The BOM does not inherit the root POM and writes its addresses out itself.
 */
@ExtendWith(SuppressOutputExtension.class)
public class PublishedPomsTest {

  /** The one address every artifact of this repository names, whichever module it is. */
  private static final String REPOSITORY = "https://github.com/vanillabp/adapter-platform-integration";

  /**
   * The tools which translate the source. Each one is read by javac and by nothing which
   * runs afterwards.
   */
  private static final Set<String> TOOLS_OF_THIS_BUILD = Set
      .of(
          "org.projectlombok:lombok",
          "org.springframework.boot:spring-boot-autoconfigure-processor",
          "io.quarkus:quarkus-extension-processor");

  @Test
  @DisplayName("no POM of this repository hands an application a tool of the build")
  public void noPomHandsAnApplicationAToolOfTheBuild() {

    PublishedPoms
        .ofTheRepositoryUnderTest(PublishedPoms.THE_FLATTENED_POM)
        .handAnApplicationNoToolOfTheBuild(TOOLS_OF_THIS_BUILD);

  }

  @Test
  @DisplayName("no POM of this repository hands an application a property instead of a value")
  public void noPomHandsAnApplicationAPropertyInsteadOfAValue() {

    PublishedPoms
        .ofTheRepositoryUnderTest(PublishedPoms.THE_FLATTENED_POM)
        .handAnApplicationNoPropertyInsteadOfAValue();

  }

  @Test
  @DisplayName("no module of this repository gets the BOMs of both platforms")
  public void noModuleGetsTheBomsOfBothPlatforms() {

    PublishedPoms
        .ofTheRepositoryUnderTest(PublishedPoms.THE_FLATTENED_POM)
        .onlyOnePlatformBomPerModule();

  }

  @Test
  @DisplayName("the published POM of this module names an address which opens")
  public void thePublishedPomNamesAnAddressWhichOpens() {

    PublishedPom
        .ofTheModuleUnderTest()
        .pointsAt(REPOSITORY);

  }

}
