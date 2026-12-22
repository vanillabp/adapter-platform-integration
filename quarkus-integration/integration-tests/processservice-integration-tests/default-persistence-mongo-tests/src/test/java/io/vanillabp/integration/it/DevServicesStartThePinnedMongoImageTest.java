package io.vanillabp.integration.it;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import io.vanillabp.integration.test.utils.ContainerImages;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * The Quarkus Dev Services start the MongoDB of these tests, and they do not read
 * {@link ContainerImages#MONGODB}. The Surefire configuration of {@code quarkus-integration}
 * hands them the image instead, from the Maven property {@code mongodb.image}.
 * <p>
 * Without it the Dev Services start their own default, an older MongoDB than the one the
 * other tests run against. That went unnoticed until Docker Hub failed to deliver exactly that
 * older image. This test fails when the Maven property and the field drift apart.
 */
@ExtendWith(SuppressOutputExtension.class)
class DevServicesStartThePinnedMongoImageTest {

  private static final String IMAGE_OF_THE_DEV_SERVICES = "quarkus.mongodb.devservices.image-name";

  @Test
  @DisplayName("The Dev Services start the MongoDB which ContainerImages pins")
  void theDevServicesStartThePinnedImage() {

    assertEquals(
        ContainerImages.MONGODB,
        System.getProperty(IMAGE_OF_THE_DEV_SERVICES),
        "Set the property mongodb.image in quarkus-integration/pom.xml to the value of"
            + " ContainerImages.MONGODB in test-utils");

  }

}
