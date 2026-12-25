### Quarkus 4 is the only Quarkus line from release 2.1, and a later 2.1.x moves to its LTS

Decided by the maintainer on 2026-12-23, after the assessment in the story "Assess what Quarkus 4
means for the users of VanillaBP". The decision and the first paragraph of the reasons are the
maintainer's. The second paragraph of the reasons, "What this replaces" and "What follows" come from
the agent's assessment in that story.

**What.** Release 2.1 of VanillaBP 2 is built, tested and released against Quarkus 4. The platform
imports the newest Quarkus 4 release in the POMs which import the Quarkus BOM. A later 2.1.x release
moves to the first Quarkus 4 LTS release. Quarkus proposes 4.2 as that release.

There is one release line only. The 2.0.x releases stay on Quarkus 3.40, and no further 2.0.x
release is planned for applications which stay on Quarkus 3. An application on 2.0 moves to 2.1
together with Quarkus 4.

When 2.1 is released is not part of this decision.

**Why.** Version 2.0 has been out for a month. Hardly any application runs it in production, and
those which do are small, so few users have to move. A second line for Quarkus 3 would need
releases of its own, and Maven Central limits the number and the size of the deployments per month.
A full release of VanillaBP already takes about 60 % of these limits. The aim is to need less of
them, so that a feature can also be released in the middle of a month.

For VanillaBP itself the move is small. In the trial with Quarkus 4.0.2, the platform, the Camunda 7
adapter and the Business Cockpit compiled without a change of the code. The tests which failed had a
removed configuration key, the wording of one error message and test pins as their causes, a few
lines per repository. Nothing in the API or the keys of VanillaBP changes for users with the move.
What users have to do comes from Quarkus 4 itself: Jackson 3, Hibernate ORM 8, Vert.x 5 and the
removed configuration keys.

**What this replaces.** No entry of `DECISIONS.md` named a Quarkus line. `UPGRADE.md`, the wiki page
"Migrating from version 1", the upgrade skill of `vanillabp/skills` and the `CONTRIBUTING.md` of the
blueprints name Quarkus 3.37, which was out of date already. Quarkus 4 is on the stop list of
`vanillabp/ops`. The stop list belongs to the maintainer and is lifted there.

**What follows.** The BPMS adapters, the Business Cockpit and the blueprints import the Quarkus BOM
themselves, so each of them raises its own import to 4 in a pull request of its own. A pin which
follows a library of the Quarkus BOM moves with it, for example the versions which the shared
modules take as the older of the two platform versions. The documents above are changed to name
Quarkus 4 by the pull request which moves this repository.

CDI 5 brings an annotation of its own for a bean which steps back for a bean of the application:
`@Reserve`, with a `@Priority`. Quarkus marks its `@DefaultBean` for removal. The one default bean of
the Quarkus extension, the election cache in memory, uses `@Reserve` now. A bean of the application
replaces it as before.

Where this is referred to: `UPGRADE.md`, section "The runtime and the dependencies", and `README.md`,
which names the versions of the build.
