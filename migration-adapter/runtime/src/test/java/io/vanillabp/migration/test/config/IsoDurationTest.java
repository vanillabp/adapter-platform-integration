package io.vanillabp.migration.test.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import io.vanillabp.integration.adapter.migration.config.IsoDuration;
import io.vanillabp.integration.adapter.migration.config.IsoDuration.Lowest;
import io.vanillabp.integration.adapter.migration.config.TimeKeys;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * The edges of reading a time: the forms which are not ISO-8601 and what each message tells a
 * developer to write instead. The platforms show that a start ends with these messages, on
 * Spring Boot and on Quarkus.
 */
@ExtendWith(SuppressOutputExtension.class)
public class IsoDurationTest {

  private static final String KEY = "vanillabp.outbox.poll-interval";

  @Test
  @DisplayName("An ISO-8601 duration is fine, in upper or lower case")
  public void anIsoDurationIsFine() {

    assertEquals(Optional.empty(), IsoDuration.whatIsWrongWith(KEY, "PT10S", Lowest.ONE_MILLISECOND));
    assertEquals(Optional.empty(), IsoDuration.whatIsWrongWith(KEY, " pt0.5s ", Lowest.ONE_MILLISECOND));
    assertEquals(Optional.empty(), IsoDuration.whatIsWrongWith(KEY, "P7D", Lowest.ZERO));
    assertEquals(Optional.empty(), IsoDuration.whatIsWrongWith(KEY, "PT0S", Lowest.ZERO));
    assertEquals(Duration.ofMillis(500), IsoDuration.parse(" PT0.5S "));
    assertNull(IsoDuration.parse(null));
    assertNull(IsoDuration.parse(" "));

  }

  @Test
  @DisplayName("A number without a unit is shown as milliseconds and as seconds")
  public void aNumberWithoutAUnitGetsBothReadings() {

    assertEquals(
        "'vanillabp.outbox.poll-interval' is 30, a number without a unit. Spring Boot reads such a number as milliseconds and Quarkus as seconds, so VanillaBP reads neither. Write an ISO-8601 duration: 'PT0.03S' if you meant 30 milliseconds, or 'PT30S' if you meant 30 seconds.",
        IsoDuration.whatIsWrongWith(KEY, "30", Lowest.ONE_MILLISECOND).orElseThrow());
    assertEquals(
        "'vanillabp.outbox.poll-interval' is 0.5, a number without a unit. Spring Boot reads such a number as milliseconds and Quarkus as seconds, so VanillaBP reads neither. Write an ISO-8601 duration: 'PT0.5S' if you meant 0.5 seconds.",
        IsoDuration.whatIsWrongWith(KEY, "0.5", Lowest.ONE_MILLISECOND).orElseThrow(),
        "half a millisecond is too short for the key, so only the reading in seconds is offered");
    assertEquals(
        "'vanillabp.metrics.gauge-cache' is 0, a number without a unit. Write it as an ISO-8601 duration: 'PT0S'.",
        IsoDuration.whatIsWrongWith("vanillabp.metrics.gauge-cache", "0", Lowest.ZERO).orElseThrow());
    assertEquals(
        "'vanillabp.outbox.poll-interval' is 0, a number without a unit. Write an ISO-8601 duration of one millisecond or longer, such as 'PT5S'.",
        IsoDuration.whatIsWrongWith(KEY, "0", Lowest.ONE_MILLISECOND).orElseThrow());
    assertEquals(
        "'vanillabp.outbox.poll-interval' is -5, a negative number without a unit. Write an ISO-8601 duration of one millisecond or longer, such as 'PT5S'.",
        IsoDuration.whatIsWrongWith(KEY, "-5", Lowest.ONE_MILLISECOND).orElseThrow());

  }

  @Test
  @DisplayName("A short form gets its ISO form, days written as days")
  public void aShortFormGetsItsIsoForm() {

    assertEquals("'k' is '300ms'. Write it as an ISO-8601 duration: 'PT0.3S'.",
        IsoDuration.whatIsWrongWith("k", "300ms", Lowest.ZERO).orElseThrow());
    assertEquals("'k' is '1.5h'. Write it as an ISO-8601 duration: 'PT1H30M'.",
        IsoDuration.whatIsWrongWith("k", "1.5h", Lowest.ZERO).orElseThrow());
    assertEquals("'k' is '7D'. Write it as an ISO-8601 duration: 'P7D'.",
        IsoDuration.whatIsWrongWith("k", "7D", Lowest.ZERO).orElseThrow());
    assertEquals("'k' is '1.5d'. Write it as an ISO-8601 duration: 'PT36H'.",
        IsoDuration.whatIsWrongWith("k", "1.5d", Lowest.ZERO).orElseThrow());
    assertEquals("'k' is '500us'. Write it as an ISO-8601 duration: 'PT0.0005S'.",
        IsoDuration.whatIsWrongWith("k", "500us", Lowest.ZERO).orElseThrow());
    assertEquals(
        "'k' is '500us', which is shorter than one millisecond. Write one millisecond or longer, such as 'PT5S'.",
        IsoDuration.whatIsWrongWith("k", "500us", Lowest.ONE_MILLISECOND).orElseThrow());
    assertEquals("'k' is '0s', which is zero. Write one millisecond or longer, such as 'PT5S'.",
        IsoDuration.whatIsWrongWith("k", "0s", Lowest.ONE_MILLISECOND).orElseThrow());
    assertEquals("'k' is '-5s', which is negative. Write 'PT0S' or more.",
        IsoDuration.whatIsWrongWith("k", "-5s", Lowest.ZERO).orElseThrow());

  }

  @Test
  @DisplayName("Anything else gets an example, and the edges of an ISO duration are refused")
  public void theRestIsRefusedWithAnExample() {

    assertEquals("'k' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key.",
        IsoDuration.whatIsWrongWith("k", " ", Lowest.ZERO).orElseThrow());
    assertEquals("'k' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key.",
        IsoDuration.whatIsWrongWith("k", null, Lowest.ZERO).orElseThrow());
    assertEquals(
        "'k' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key to keep the default 'P7D'.",
        IsoDuration.whatIsWrongWith("k", "", Lowest.ZERO, Duration.ofDays(7)).orElseThrow());
    assertEquals(
        "'k' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key to keep the default 'PT1H'.",
        IsoDuration.whatIsWrongWith("k", "", Lowest.ZERO, Duration.ofHours(1)).orElseThrow());
    assertEquals(
        "'k' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key to keep the default 'PT0S'.",
        IsoDuration.whatIsWrongWith("k", "", Lowest.ZERO, Duration.ZERO).orElseThrow());
    assertEquals(
        "'vanillabp.outbox.poll-interval' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key to keep the default 'PT10S'.",
        TimeKeys.whatIsWrongWith(KEY, "poll-interval", "").orElseThrow());
    assertEquals(
        "'vanillabp.workflow-modules.m.delivery.retention' is empty. Write an ISO-8601 duration such as 'PT5S', or remove the key.",
        TimeKeys.whatIsWrongWith("vanillabp.workflow-modules.m.delivery.retention", "retention", "").orElseThrow());
    assertEquals(
        "'k' is '5 seconds', which is no ISO-8601 duration. Write one such as 'PT5S' for five seconds, 'PT5M' for five minutes or 'P1D' for one day.",
        IsoDuration.whatIsWrongWith("k", "5 seconds", Lowest.ZERO).orElseThrow());
    assertEquals("'k' is 'PT-1S', which is negative. Write 'PT0S' or more.",
        IsoDuration.whatIsWrongWith("k", "PT-1S", Lowest.ZERO).orElseThrow());
    assertEquals(
        "'k' is 'PT0.0001S', which is shorter than one millisecond. Write one millisecond or longer, such as 'PT5S'.",
        IsoDuration.whatIsWrongWith("k", "PT0.0001S", Lowest.ONE_MILLISECOND).orElseThrow());
    assertEquals("'k' is 'PT9223372036854775807S', which is longer than VanillaBP can count. Write at most '%s'."
        .formatted(Duration.ofMillis(Long.MAX_VALUE)),
        IsoDuration.whatIsWrongWith("k", "PT9223372036854775807S", Lowest.ZERO).orElseThrow());
    assertThrows(IllegalArgumentException.class, () -> IsoDuration.parse("5s"));

  }

  @Test
  @DisplayName("All problems end the start in one sorted message, and the keys of the platform are known")
  public void allProblemsComeInOneMessage() {

    assertEquals(
        """
            A key which holds a time takes an ISO-8601 duration only, such as 'PT10S', 'PT5M' or 'P7D'. \
            Spring Boot and Quarkus read the other forms differently, so VanillaBP reads none of them. \
            Change these values:
              a
              b""",
        IsoDuration.refusal(List.of("b", "a", "b")).getMessage());
    assertEquals(Optional.of(Lowest.ONE_MILLISECOND), TimeKeys.lowestOf("poll-interval"));
    assertEquals(Optional.of(Lowest.ZERO), TimeKeys.lowestOf("max-task-age"));
    assertEquals(Optional.empty(), TimeKeys.lowestOf("max-entries"));
    assertEquals(Optional.empty(), TimeKeys.whatIsWrongWith("k", "max-entries", "5s"));

  }

}
