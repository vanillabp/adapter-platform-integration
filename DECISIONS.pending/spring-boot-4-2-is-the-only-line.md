### Spring Boot 4.2 is the only Spring Boot line of version 2, and the target of the upgrade from version 1

Decided by the maintainer on 2026-12-21: 4.2 is the only Spring Boot line and the target of the
upgrade. The paragraph on Spring Boot 4.1 applications he added on 2026-12-22. The upgrade path in
the paragraph after it was proposed by the agent, and the maintainer confirmed it on 2026-12-22.

**What.** VanillaBP 2 builds, tests and releases against one Spring Boot line, 4.2. The platform
imports the newest 4.2 release in the POMs which import the Spring Boot BOM, and every Spring
version this repository pins by hand (in `test-utils`) is the one which that release manages. There
is no second line for Spring Boot 4.1.

Applications which still run on Spring Boot 4.1 keep working with the artifacts built on 4.2. The
BOM of this repository manages VanillaBP artifacts only, so the Spring Boot version of the
application decides, and the platform calls no API which Spring Boot 4.1 lacks. The maintainer would
like it to stay so, but it is not a must. A change which needs API that only Spring Boot 4.2 has is
weighed first: if many libraries demand 4.2, 4.1 is given up; if it is only a few small things and
the old way still works, the old way may stay until Spring Boot 4.3.

The upgrade from version 1 ends on Spring Boot 4.2 as well. The path below applies the
maintainer's earlier rule for the upgrade target 4.1 (the changes of Spring Boot 4 and those of
version 2 do not land in the same step) to 4.2. An application below 4.2 first moves to
Spring Boot 4.2 while it still runs on version 1, together with the last releases of version 1.
`spring-boot-support` 1.4.0 and `camunda8-spring-boot-adapter` 1.10.1 start on Spring Boot 4.2 the
same way as on 4.1. If an artifact of version 1 does not start on 4.2, that first step takes
Spring Boot 4.1, and the application moves to 4.2 together with version 2. Either way, the changes
of Spring Boot 4 and those of version 2 do not land in the same step.

**Why.** One line means one set of versions to test and one set of security fixes to follow. Spring
Boot 4.2 is the line which gets those fixes. Several open security alerts were versions which only
the 4.2 BOM raises.

**What this replaces.** No entry of `DECISIONS.md` named 4.1. The target 4.1 was written in
`UPGRADE.md`, in the wiki page "Migrating from version 1" and in the stop list of `vanillabp/ops`.
The first two name 4.2 now. The stop list belongs to the maintainer and is lifted there.

**What follows.** The BPMS adapters, the Business Cockpit and the blueprints import the Spring Boot
BOM themselves. The BOM of this repository manages VanillaBP artifacts only, so each of them raises
its own import to 4.2.

Where this is referred to: `UPGRADE.md` (the runtime and the dependencies), the wiki page
"Migrating from version 1" (section Runtime).
