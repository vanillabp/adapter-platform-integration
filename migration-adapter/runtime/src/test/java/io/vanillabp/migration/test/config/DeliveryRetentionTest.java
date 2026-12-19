package io.vanillabp.migration.test.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import io.vanillabp.integration.adapter.migration.config.DeliveryProperties;
import io.vanillabp.integration.adapter.migration.config.MigrationAdapterProperties;
import io.vanillabp.integration.adapter.migration.config.PhaseTwoOutboxProperties;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.integration.test.utils.startup.StartupFindingsReader;
import io.vanillabp.integration.test.utils.startup.StartupFindingsReader.StartupFinding;

/**
 * One number used to govern two windows. The outbound window then ended with the dispatch,
 * and the two stopped being the same kind of setting. On the outbox side, the retention
 * decides how long a dispatched entry stays readable for support. On the delivery side, it
 * decides whether a late redelivery runs the business code a second time. So there are two
 * properties now, and this test pins how they relate.
 * <p>
 * The relation is the whole feature. An installation which never cared notices nothing. One
 * which lowered the old number keeps the behaviour it had. And one which wants the
 * correctness half longer than the operational half can say so. What must not happen is a
 * silent change. The startup message is there to prevent that.
 * <p>
 * A negative assertion on a message names words which a positive assertion of this class
 * names as well. Then a changed text turns the positive one red, and the negative one cannot
 * pass by accident.
 */
@ExtendWith(SuppressOutputExtension.class)
public class DeliveryRetentionTest {

  /**
   * What the validated configurations of one test reported. This message goes there
   * instead of into a line of its own.
   */
  private final StringBuilder reported = new StringBuilder();

  private String loggedLines() {

    return reported.toString();

  }

  private static MigrationAdapterProperties properties(
      final Duration outboxRetention,
      final Duration deliveryRetention) {

    final var outbox = new PhaseTwoOutboxProperties();
    if (outboxRetention != null) {
      outbox.setRetention(outboxRetention);
    }
    final var delivery = new DeliveryProperties();
    delivery.setRetention(deliveryRetention);
    final var properties = new MigrationAdapterProperties();
    properties.setOutbox(outbox);
    properties.setDelivery(delivery);
    return properties;

  }

  @Test
  @DisplayName("Neither property set: seven days on both halves")
  public void bothHalvesDefaultToSevenDays() {

    final var properties = properties(null, null);

    assertEquals(Duration.ofDays(7), properties.getOutbox().getRetention());
    assertEquals(Duration.ofDays(7), properties.resolvedDeliveryRetention());
    assertEquals(
        PhaseTwoOutboxProperties.DEFAULT_RETENTION,
        properties.resolvedDeliveryRetention(),
        "the delivery default IS the outbox default, so a changed default moves both");

  }

  @Test
  @DisplayName("Only the outbox retention set: the delivery half follows it")
  public void theDeliveryHalfFollowsTheOutboxRetention() {

    // the upgrade case. This number governed both windows before. So an installation which
    // lowered it keeps the behaviour it had, instead of silently gaining a longer
    // correctness window
    final var properties = properties(Duration.ofDays(2), null);

    assertEquals(Duration.ofDays(2), properties.resolvedDeliveryRetention());

  }

  @Test
  @DisplayName("Only the delivery retention set: the outbox keeps its default")
  public void theOutboxDoesNotFollowTheOtherWayRound()

  {

    final var properties = properties(null, Duration.ofDays(30));

    assertEquals(Duration.ofDays(30), properties.resolvedDeliveryRetention());
    assertEquals(Duration.ofDays(7), properties.getOutbox().getRetention());

  }

  @Test
  @DisplayName("Both set: each half is its own number")
  public void bothSetAreTwoNumbers() {

    final var properties = properties(Duration.ofDays(1), Duration.ofDays(30));

    assertEquals(Duration.ofDays(30), properties.resolvedDeliveryRetention());
    assertEquals(Duration.ofDays(1), properties.getOutbox().getRetention());

  }

  @Test
  @DisplayName("An absent outbox section still yields a delivery retention")
  public void anAbsentOutboxSectionDoesNotCostTheDefault() {

    // a binder which maps an absent section onto null must not end the boot. And it must
    // not answer null for a period with which the cleanup is constructed
    final var properties = new MigrationAdapterProperties();
    properties.setOutbox(null);
    properties.setDelivery(null);

    assertEquals(Duration.ofDays(7), properties.resolvedDeliveryRetention());

  }

  @Test
  @DisplayName("The rule lives in one place, and the platforms call it")
  public void theResolutionIsOneFunction() {

    // the delivery logs on Quarkus resolve their retention lazily and cannot ask a bound
    // core properties object. So they call this, and that is why it is public and pinned
    final var delivery = new DeliveryProperties();
    assertEquals(
        Duration.ofDays(7),
        DeliveryProperties.resolveRetention(delivery, Duration.ofDays(7)));
    delivery.setRetention(Duration.ofDays(30));
    assertEquals(
        Duration.ofDays(30),
        DeliveryProperties.resolveRetention(delivery, Duration.ofDays(7)));
    assertEquals(
        Duration.ofDays(7),
        DeliveryProperties.resolveRetention(null, Duration.ofDays(7)),
        "an absent section means the outbox number");

  }

  @Test
  @DisplayName("An installation which moved only the outbox number is told that both moved")
  public void movingOnlyTheOutboxNumberIsReported() {

    validated(properties(Duration.ofDays(2), null));

    final var log = loggedLines();
    assertTrue(log.contains(PhaseTwoOutboxProperties.RETENTION_PROPERTY), log);
    assertTrue(log.contains(DeliveryProperties.RETENTION_PROPERTY), log);
    assertTrue(log.contains("PT48H"), log);
    // the sentence which makes the difference something to act on
    assertTrue(log.contains("@WorkflowTask method a second time"), log);

  }

  @Test
  @DisplayName("An installation which set only the delivery number is told the outbox did not follow")
  public void settingOnlyTheDeliveryNumberIsReported() {

    validated(properties(null, Duration.ofDays(30)));

    final var log = loggedLines();
    assertTrue(log.contains(DeliveryProperties.RETENTION_PROPERTY), log);
    assertTrue(log.contains("P30D") || log.contains("PT720H"), log);
    assertTrue(log.contains(PhaseTwoOutboxProperties.RETENTION_PROPERTY), log);

  }

  @Test
  @DisplayName("Setting both, or neither, is worth no word")
  public void agreementIsSilent() {

    validated(properties(Duration.ofDays(1), Duration.ofDays(30)));
    validated(properties(null, null));

    assertTrue(
        !loggedLines().contains("retention"),
        "an application which said what it means is not lectured about it: "
            + loggedLines());
    // the keys the message names when it speaks, so a renamed key keeps this test right
    assertTrue(!loggedLines().contains(PhaseTwoOutboxProperties.RETENTION_PROPERTY), loggedLines());
    assertTrue(!loggedLines().contains(DeliveryProperties.RETENTION_PROPERTY), loggedLines());

  }

  /**
   * Runs the startup check of an otherwise minimal application. The message about the two
   * retentions is written there.
   */
  private void validated(
      final MigrationAdapterProperties properties) {

    properties
        .setAdapters(
            java.util.Map
                .of("dummy", io.vanillabp.integration.adapter.migration.config.AdapterConfigProperties
                    .ofType("dummy")));
    properties
        .setWorkflowModules(
            java.util.Map
                .of(
                    "test-module",
                    io.vanillabp.integration.adapter.migration.config.WorkflowModuleAdapterProperties
                        .builder()
                        .workflowModuleId("test-module")
                        .build()));
    properties.setPrioritizedAdapters(java.util.List.of("dummy"));
    properties.validateProperties(java.util.List.of("dummy"), java.util.List.of("test-module"));
    reported
        .append(StartupFindingsReader.findingsOf(properties.startupFindings()).stream().map(StartupFinding::entry)
            .collect(java.util.stream.Collectors.joining("\n")))
        .append('\n');

  }

}
