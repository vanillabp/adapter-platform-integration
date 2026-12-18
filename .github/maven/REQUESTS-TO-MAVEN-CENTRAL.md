# Where the CI asks Maven Central, and what makes it ask less

Maven Central limits the requests of one address. Above the limit it answers with HTTP 429 Too
Many Requests. The workflows of every VanillaBP repository share the addresses of the GitHub
runners with everybody else. So a busy day can end in red jobs although no code is wrong.

This text holds the measurement of 2026-12-18 and the measures which came out of it. It lives next
to `settings.xml`, because the settings, `.mvn/maven.config` and the cache steps of the workflows
are what it is about.

## What was measured

All failed runs of 18 VanillaBP repositories from 2026-11-15 to 2026-12-18: 260 runs. The log of
every failed job was read (252 logs were still there) and searched for a 429.

- 32 jobs in 26 runs of 8 repositories failed with a 429. All of them failed while Maven resolved
  an artifact (`Could not transfer artifact`, `Non-resolvable import POM`). None failed in a test.
- 31 of the 32 jobs had restored a Maven cache, of about 250 MB to 3 GB. One job found none.
- 15 of the 26 runs were pull requests, 12 of them from Renovate. 3 were pushes to `main`, all of
  them a version bump which had just been merged. 8 were scheduled runs.
- Most days had one or two such jobs. From 2026-11-24 to 2026-11-26 there were 17.

The artifact which failed shows why the cache did not help. In 26 of 32 jobs it was a version which
no cache could hold yet: a Renovate bump (`quarkus-bom` 4.0.0 and 4.0.1, `spring-boot-dependencies`
4.1.3 and 4.2.0, `camunda-client-java`, Spring Cloud, three Maven plugins), a new release of an
engine (`operaton-engine` 2.2.2, five jobs of one blueprints night), or a new release of our own
(`release-parent` and `spi-for-java` 2.0.0). In the other 6 jobs it was `io.vertx:vertx-core`
4.5.28 in the cockpit applications of the blueprints, a version which had not changed for weeks.
The cache of that workflow lacks it.

How many files a job fetches cannot be read from the logs. Every Maven call runs with
`--no-transfer-progress`, so a download leaves no line.

## The repeats after a 429 did not wait the block out

The block of Maven Central lasts about half an hour. `.mvn/maven.config` asks the resolver to
repeat a refused request twice, and to wait for as long as a `Retry-After` header says, up to 35
minutes (decision 140 in the repository's DECISIONS.md). The logs show something else:

- The first refused request can be timed in 8 jobs, where it came right at the start of the build.
  7 of them failed 46 to 48 seconds after Maven started, the eighth after four and a half minutes.
  46 seconds are the two short pauses which Maven 3.9 takes when it gets no `Retry-After`: 15 and
  30 seconds. No job waited for half an hour and then went on.
- 7 of the 32 jobs ran with the Maven 3.10 of the runner image and not with Maven 3.9. Maven 3.10
  ships Maven Resolver 2, which reads these settings under other names
  (`aether.transport.http.retryHandler.*` instead of `aether.connector.http.retryHandler.*`). So
  for those jobs the file changed nothing, and the resolver took its own defaults: at most five
  minutes of pause. Both 429 failures of this repository were such jobs: the native build of
  2026-11-24 and of 2026-11-25.

## Where the cache does not help

| Gap                                                     | Seen                                           | In this repository                                                                                                                     |
|---------------------------------------------------------|------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------|
| A pull request brings a version which no cache holds    | 12 Renovate runs                               | Cannot be closed by a cache. Only the repeats help.                                                                                    |
| The first run on `main` after a bump                    | 3 runs                                         | The job `publish` and both native jobs fetch the new version at the same time, on three runners.                                       |
| A matrix whose jobs all fetch the same new file at once | 5 jobs of one blueprints night, 6 cockpit jobs | Two native jobs only. The blueprints solved it for the night with one job which fetches what the cache lacks before the matrix starts. |
| A pull request does not read the cache of `main`        | not seen                                       | The restore keys end in `maven-`, so a pull request reads the newest cache of `main`.                                                  |
| A new cache key after a bump starts empty               | not seen                                       | The same restore keys fall back to the older cache.                                                                                    |
| `dependency:go-offline` in every job                    | not seen                                       | Not used.                                                                                                                              |

## Measures

| Measure                                                                                                                                         | Effect                                                                                                                                                                                                                                          | State                                                                                                               |
|-------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------|
| Every job which runs Maven brings Maven 3.9, also the native build.                                                                             | The settings of `.mvn/maven.config` apply in every job. Both failures of this repository came from the one job without it.                                                                                                                      | done here                                                                                                           |
| `.mvn/maven.config` carries the four settings also under the names of Maven Resolver 2.                                                         | A build with Maven 3.10, on a runner or a laptop, repeats a refused request like Maven 3.9 does.                                                                                                                                                | done here                                                                                                           |
| The jobs of *Build and publish snapshots* count the released POMs and JARs which were not in the cache, see `report-fetched-artifacts.sh`.      | The next measurement can say how many requests the cache saves, per job and per run. Today nobody can.                                                                                                                                          | done here                                                                                                           |
| A longer pause where Central sends no `Retry-After`: 10 minutes before the first repeat and 20 before the second, instead of 15 and 30 seconds. | Each of the timed failures above would have waited up to half an hour, about as long as a block lasts, instead of going red at once. A run started again by hand right away makes the block longer. A job which never meets a 429 pays nothing. | proposed, waits for the maintainer: decision 140 names the 15 seconds and the reason for them                       |
| One job fetches what the cache lacks, and the matrix jobs only read (`needs`).                                                                  | Saves the parallel fetches of a matrix after a bump.                                                                                                                                                                                            | not here: two native jobs, and they would wait an hour for the job `publish`. Right for repositories with a matrix. |
| Fewer parallel matrix jobs (`max-parallel`).                                                                                                    | Spreads the fetches of a matrix over time.                                                                                                                                                                                                      | not here, for the same reason                                                                                       |

A proxy in front of Maven Central (Reposilite, Nexus) stays rejected. The measurement found no case
in which a cache could not help because it was a cache. It found versions which no cache could hold
yet, and repeats which gave up too early. Both are closed above. A proxy is worth a new look only if
the counts of `report-fetched-artifacts.sh` show that the cache cannot help any more.
