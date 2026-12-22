### Maven repeats a request which Central refuses with 429 or 503 four times

Decided by the maintainer on 2026-12-21: the count is four. The reason below was proposed by the
agent, and the maintainer confirmed it on 2026-12-22.

**What.** `.mvn/maven.config` sets `aether.connector.http.retryHandler.count` and
`aether.transport.http.retryHandler.count` to `4`. So the resolver repeats one refused request at
most four times instead of twice. The pause before each repeat stays as it was: as long as
`Retry-After` asks, up to 35 minutes, and n times 15 seconds without the header.

**Why.** A build which runs into the block of Maven Central should wait it out and go on, not fail.
With two repeats, a second block during the same request ended the build. Each repeat costs only
time. When Central sends `Retry-After` with long pauses, a build which still fails after four
repeats has met more than an hour and a half of blocks. Without the header the four pauses add up
to two and a half minutes (15, 30, 45 and 60 seconds), so four repeats ride out a short refusal,
not a long block.

**What this replaces.** Decision 140 in the repository's `DECISIONS.md` names the value `2` in its
table and says "repeats a request at most twice". That part of decision 140 is superseded by this
entry. The rest of decision 140 still holds. The entry itself is not edited until this one gets its
number.
