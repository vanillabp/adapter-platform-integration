package io.vanillabp.migration.test.values;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZonedDateTime;
import java.util.Date;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import io.vanillabp.integration.adapter.migration.values.ValueConversion;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * The same expression gives another text on Camunda 7 and on Camunda 8. A handler which declares a
 * point in time gets the same value from both.
 */
@ExtendWith(SuppressOutputExtension.class)
public class APointInTimeInTheFormOfFeelTest {

  private static Object read(
      final String text,
      final Class<?> type) {

    return ValueConversion.convert(text, type, "the parameter 'reviewedAt'");

  }

  @ParameterizedTest
  @CsvSource({
      // measured: ${now().toInstant().toString()} on Camunda 7
      "2026-09-26T08:08:29.728Z, 2026-09-26T08:08:29.728Z",
      // measured: =string(now()) on Camunda 8, whose broker runs in GMT
      "2026-09-26T08:12:21.785@GMT, 2026-09-26T08:12:21.785Z",
      // the same expression on a broker with another zone, and a value with an offset
      "2026-09-26T10:12:21.785@Europe/Berlin, 2026-09-26T08:12:21.785Z", "2026-01-26T10:12:21@Europe/Berlin, 2026-01-26T09:12:21Z", "2026-09-26T10:12:21.785+02:00, 2026-09-26T08:12:21.785Z"
  })
  @DisplayName("Every form names the same point in time, for each type which holds one")
  public void theSamePointInTime(
      final String text,
      final Instant expected) {

    assertEquals(expected, read(text, Instant.class));
    assertEquals(Date.from(expected), read(text, Date.class));
    assertEquals(expected, ((OffsetDateTime) read(text, OffsetDateTime.class)).toInstant());
    assertEquals(expected, ((ZonedDateTime) read(text, ZonedDateTime.class)).toInstant());

  }

  @Test
  @DisplayName("A zoned value keeps the region")
  public void theRegionIsKept() {

    assertEquals(
        ZonedDateTime.parse("2026-09-26T10:12:21+02:00[Europe/Berlin]"),
        read("2026-09-26T10:12:21@Europe/Berlin", ZonedDateTime.class));

  }

  @ParameterizedTest
  @CsvSource({
      "2026-10-25T02:30:00@Europe/Berlin", "2026-03-29T02:30:00@Europe/Berlin"
  })
  @DisplayName("A local time which exists twice or never is refused, and the message says why")
  public void theHourOfTheClockChange(
      final String text) {

    final var refusal = assertThrows(IllegalStateException.class, () -> read(text, Instant.class));

    assertTrue(refusal.getMessage().contains("names no single point in time"), refusal.getMessage());
    assertTrue(refusal.getMessage().contains("the parameter 'reviewedAt'"), refusal.getMessage());
    assertTrue(refusal.getMessage().contains("with an offset or in UTC"), refusal.getMessage());

  }

  @Test
  @DisplayName("A text without any zone names no point in time, and a type without a zone gets none")
  public void nothingIsGuessedOrDropped() {

    assertThrows(IllegalStateException.class, () -> read("2026-09-26T10:12:21", Instant.class));
    assertThrows(IllegalStateException.class, () -> read("2026-09-26", Instant.class));
    assertThrows(IllegalStateException.class, () -> read("2026-09-26T10:12:21@Nowhere/Land", Instant.class));
    assertThrows(IllegalStateException.class, () -> read("2026-09-26T10:12:21@GMT", LocalDateTime.class));
    assertThrows(IllegalStateException.class, () -> read("10:12:21@Europe/Berlin", LocalTime.class));
    assertThrows(IllegalStateException.class, () -> read("10:12:21@Europe/Berlin", OffsetTime.class));

  }

}
