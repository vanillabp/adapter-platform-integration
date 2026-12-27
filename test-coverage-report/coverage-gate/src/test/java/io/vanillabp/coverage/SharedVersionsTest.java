package io.vanillabp.coverage;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import io.vanillabp.integration.test.utils.SharedVersions;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * The versions of the modules which both platforms use, against the BOMs of Spring Boot and
 * Quarkus. {@link SharedVersions} says what is compared and why.
 * <p>
 * {@code test-utils} is named next to the shared parent, because it writes the version of
 * Spring at its own dependencies. That version follows the Spring Boot of this repository.
 */
@ExtendWith(SuppressOutputExtension.class)
public class SharedVersionsTest {

  @Test
  @DisplayName("Each version which both platforms share is the older of the two they manage")
  public void eachSharedVersionIsTheOlderOneOfBothPlatforms() {

    SharedVersions
        .ofTheRepositoryUnderTest("spring-boot-integration/pom.xml", "quarkus-integration/pom.xml")
        .areTheOlderOnesOfBothPlatforms("shared-parent/pom.xml", "test-utils/pom.xml");

  }

}
