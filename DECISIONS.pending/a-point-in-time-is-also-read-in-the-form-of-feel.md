### A point in time is also read in the form in which FEEL writes it

An addendum to decision 57. It said that the way back reads exactly the text which the way out writes,
and nothing else. For a point in time that is no longer true.

**What was wrong.** A value which an expression of the model writes never went the way out. The same
expression gives another text on each engine:

|  Engine   |            Expression             |             Text              | Where it is from |
|-----------|-----------------------------------|-------------------------------|------------------|
| Camunda 7 | `${now().toInstant().toString()}` | `2026-09-26T08:08:29.728Z`    | measured         |
| Camunda 8 | `=string(now())`                  | `2026-09-26T08:12:21.785@GMT` | measured         |

FEEL writes the zone region and no offset, and the zone of the broker decides which region. So a
`@TaskParam Instant` worked on Camunda 7 and failed on Camunda 8, with one Java code for both.

**What.** `Instant`, `Date`, `OffsetDateTime` and `ZonedDateTime` are also read from
`<local date and time>@<region>`. The platform never writes this form.

|                        Text                        |                     Read as a point in time                     |
|----------------------------------------------------|-----------------------------------------------------------------|
| `2026-09-26T08:12:21.785Z`                         | yes, as before                                                  |
| `2026-09-26T10:12:21+02:00`                        | yes, as before                                                  |
| `2026-09-26T08:12:21.785@GMT`, `...@Europe/Berlin` | yes, new                                                        |
| `2026-10-25T02:30:00@Europe/Berlin`                | refused: this hour exists twice, and the form names no offset   |
| `2026-09-26T10:12:21`, `2026-09-26`                | refused: no zone, and a guess would be the zone of some machine |

A `LocalDateTime`, a `LocalTime` and an `OffsetTime` do not read the region form. The first two would
drop the zone without a word, and the third has no date which would give the region an offset.

**Why the platform reads it, and does not refuse the model.** Whether a text reaches a handler with
such a value is known only when the expression runs. A check at deployment would have to understand
FEEL. And there is nothing wrong with the model.

**What is an assumption.** Only the two texts in the first table were measured. That a broker with
another zone writes that zone's region, and that a value with an offset keeps it, follows from the FEEL
documentation. The test in the Camunda 8 adapter proves it or proves it wrong.

Where this is referred to: javadoc of `TextValueTypes`. Tests: `APointInTimeInTheFormOfFeelTest` in the
core, `APointInTimeOfBothEnginesTest` on Spring Boot and on Quarkus.
