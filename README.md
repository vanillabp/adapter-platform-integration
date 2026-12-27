![Header](./readme/vanillabp-headline.png)

# VanillaBP platform integration

[![](https://img.shields.io/badge/Lifecycle-Incubating-blue)](https://github.com/Camunda-Community-Hub/community/blob/main/extension-lifecycle.md#incubating-)
[![Apache License V.2](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](./LICENSE)

This repository connects the [VanillaBP SPI](https://github.com/vanillabp/spi-for-java) to the
platforms an application runs on.

VanillaBP brings [hexagonal architecture](https://en.wikipedia.org/wiki/Hexagonal_architecture_(software))
to business process applications on the JVM. Its main goal: an application uses a business process
management system (BPMS), but stays decoupled from it and easy to maintain.
To learn more, visit [https://www.vanillabp.io](https://www.vanillabp.io).

The VanillaBP SPI (service provider interface) is an aspect-oriented API: the application marks its
code with annotations, and VanillaBP does the rest. To bring it to life, we integrate it into each
[supported platform](#documentation-and-supported-platforms). The aim is a good experience for the
developer, in the way each platform usually works.

1. [Documentation and supported platforms](#documentation-and-supported-platforms)<br>
   The platforms VanillaBP supports, their coverage, and the versions this release is tested against.
2. [Learn when a version of the platform changes](#learn-when-a-version-of-the-platform-changes)<br>
   For maintainers of an adapter: how to hear about a new release and the versions it promises.
3. [Contribution](#contribution)<br>
   Where to start, the modules, the rules worth knowing, and how to build.
4. [Decision log](#decision-log)<br>
   The decisions the code relies on, and how the code cites them.
5. [Noteworthy & Contributors](#noteworthy--contributors)<br>
   Who built VanillaBP, and why.
6. [License](#license)<br>
   The license, Apache 2.0.

## Documentation and supported platforms

These platforms are supported today:

1. **Spring Boot**<br>[![Coverage](https://img.shields.io/badge/dynamic/regex?url=https%3A%2F%2Fvanillabp.github.io%2Fadapter-platform-integration%2Fspring-boot-report%2Findex.html&search=Total.*%3F.([0-9]%2B)[^0-9]*%3F%25&replace=%241%25&flags=m&label=Coverage&color=green&cacheSeconds=60)](https://vanillabp.github.io/adapter-platform-integration/spring-boot-report)
2. **Quarkus**<br>[![Coverage](https://img.shields.io/badge/dynamic/regex?url=https%3A%2F%2Fvanillabp.github.io%2Fadapter-platform-integration%2Fquarkus-report%2Findex.html&search=Total.*%3F.([0-9]%2B)[^0-9]*%3F%25&replace=%241%25&flags=m&label=Coverage&color=green&cacheSeconds=60)](https://vanillabp.github.io/adapter-platform-integration/quarkus-report)

Once a week, both platforms run the same fixed work against the current commit and against a
baseline: the newest release, or a pinned commit until the first release exists. The graphs show the
median of the current commit divided by the median of the baseline, week by week. A line near 1.0
means that a change did not make VanillaBP cost more. It does not say how fast your application will
be, because the work does nothing besides VanillaBP and its BPMS answers at once. A changed number of
database statements per start, task or message opens an issue at once. A time opens one when it is
more than ten percent slower in two weeks in a row. [`load-test/README.md`](./load-test/README.md)
says what the run measures and how to run it yourself.

![Load run, Spring Boot](https://raw.githubusercontent.com/wiki/vanillabp/adapter-platform-integration/load/spring-boot.svg)
![Load run, Quarkus](https://raw.githubusercontent.com/wiki/vanillabp/adapter-platform-integration/load/quarkus.svg)

If you want to use VanillaBP, read the [wiki](https://github.com/vanillabp/adapter-platform-integration/wiki).
It explains the concepts, and it has the details for each platform.

This release is built and tested against Spring Boot **4.2.1**, Quarkus **4.0.2.1** and Java **21**. Applications on Spring Boot 4.1 run with it as well.
A newer patch or minor version of either platform should work, but we do not test it here. A new
major version needs an upgrade of VanillaBP itself, and `UPGRADE.md` names the minimum an
application needs. There are no release lines per platform version. The
[Camunda 8 adapter](https://github.com/vanillabp/camunda8-adapter#release-lines)
is different: its artifacts carry the minor version of the cluster. Camunda 8 forces that, because
the client a build was compiled against is the lowest cluster version it accepts. Spring Boot and
Quarkus are dependencies of the application, and the application picks their versions itself.

## Learn when a version of the platform changes

Do you maintain an adapter or an extension of your own? Then you pin a version of this platform,
and the platform promises a few versions to you: the lowest Spring Boot and Quarkus your adapter may
bring, the oldest adapter it still serves, and the versions which reach the application or your
tests. Your own Renovate or Dependabot stays the normal way to learn about a new release. Both find
`io.vanillabp:vanillabp-bom` on Maven Central.

[Issue #463](https://github.com/vanillabp/adapter-platform-integration/issues/463)
is a second way, in addition to your tool. It stays open for good and is pinned at the top of the
issues. A daily job writes a table into it: the newest release on Maven Central, and each promised
version, once in that release and once on `main`. The table starts with the time of the job's last
run. A version the job could not read shows up as a row which says so.

To get the news, subscribe to the issue: open it and click *Subscribe*. Or watch this repository
with *Custom*, and tick only *Issues*. A GitHub account is all you need, and nobody has to add
you to a list.

The job edits the body every day, and an edited body sends no mail. It writes a comment only when a
version in the table changed since its last run, and every subscriber gets that comment. A comment
on `main` tells you what the next release will ask for. A comment on the newest release tells you
what is there now. A comment does not mean that your adapter is broken, and it does not ask you to
do anything today. If the issue was closed by mistake, the job opens it again and says so.

## Contribution

[`CONTRIBUTING.md`](./CONTRIBUTING.md) says how to build this repository, how we write, and what a
pull request should contain.

If you want to contribute to VanillaBP, first read the `README.md` files of the modules. They
describe how things are built. Please create an [issue](./issues) first, so other contributors know
what you are working on.

[`diagrams/README.md`](./diagrams) lists the pictures which belong to those READMEs. It has the
architecture overview as a drawing, and a table which says which section of
`migration-adapter/README.md` holds each Mermaid diagram.

*Hint:* This repository does not hold adapters for a specific BPMS. It holds the infrastructure which
such adapters plug into. [https://www.vanillabp.io](https://www.vanillabp.io) lists the supported
BPMS and links to their adapter repositories.

Do you want to write an adapter for another BPMS, in a repository of your own? Read
[`migration-adapter/ADAPTER-AUTHORS.md`](./migration-adapter/ADAPTER-AUTHORS.md). It is written for
a team without access to this workspace. It describes the two interfaces to implement, the calls the
core expects back, what your answers promise and what a wrong answer costs.

Do you want to build something which plugs into the deployment but is not a BPMS adapter, the way
the Business Cockpit does? Read
[`migration-adapter/EXTENSION-AUTHORS.md`](./migration-adapter/EXTENSION-AUTHORS.md). It is written
for the same kind of team. It describes the six calls of the wiring service and the order they run
in, where the settings of such an extension live, and what it must not do.

### Where a snapshot comes from

Snapshots go to the snapshot repository of Maven Central. Only `main` publishes them, no other
branch. There is one snapshot version per module. So a branch which published would overwrite what
`main` published, and a consumer could get a set of modules which never existed together in one
tree. This really happened. On 2026-08-20, eighteen blueprint jobs failed with a `NoSuchMethodError`.
It named a method which existed only on one story branch: one module came from there, and another
came from `main`.

So a pull request builds and tests, but does not deploy. The publish job of `main` runs in a
concurrency group, so two pushes cannot mix. Please do not add a branch trigger to try something out
quickly. A snapshot which you install locally does the same job and reaches nobody else.

### Modules

Each `README.md` file describes its submodules and links to their README files.

These are the top-level modules, by directory name:

1. **bom:**<br>
   The BOM (bill of materials, artifact `io.vanillabp:vanillabp-bom`). An application imports it to
   get matching versions of all VanillaBP artifacts. The BPMS adapters are not part of it on purpose,
   because they are released on their own. Its parent is the release parent, *not* this aggregator.
   Importing a BOM imports its *effective* dependency management. So if the BOM inherited from here,
   it would pin Lombok and every other version of the root POM in every application.
   The BOM gives each tool of the build a scope, and that scope applies to the application which uses
   the tool. A module which is itself a library of test tools writes its own scope where it declares
   the tool. It uses the tool in `src/main/java`, and the managed scope `test` would stop it from
   compiling.
2. **migration-adapter:**<br>
   The core of VanillaBP, shared by all platforms. The goal is to build as much logic as possible in
   plain Java, without anything specific to a platform. Then a new feature reaches all platforms with
   little effort. [Details...](./migration-adapter)
3. **spring-boot-integration:**<br>
   Support for VanillaBP in Spring Boot applications. [Details...](./spring-boot-integration)
4. **quarkus-integration:**<br>
   Support for VanillaBP in Quarkus applications. [Details...](./quarkus-integration)
5. **test-coverage-report:**<br>
   This module generates the test coverage reports. Click the
   [badge of a platform](#documentation-and-supported-platforms) to open its report.
   Its module `coverage-gate` is built last. It breaks the build in two cases. The first is coverage
   below the line, which `coverage.threshold.spring-boot` and `coverage.threshold.quarkus` in the root
   POM set, in percent of covered instructions. That is the same number the badge shows. The second
   is a module which produces coverage data that no aggregated report reads.
   Both properties are 85, the number every VanillaBP repository uses as its gate. The rule is 90 per
   platform. So a report between the two passes the build, but still shows a gap which somebody owes
   a test for.
   The gate reports what it measured on every run, green ones included. It is the one test class in
   VanillaBP which prints while it passes (`@PrintsWhenPassing`).
   The Quarkus number includes what runs in a forked application. A prod-mode test hands the JaCoCo
   agent to the JVM it forks. The class ids of that run match the class files the report analyses,
   so nothing from that run is dropped. We measured this in `camunda7-adapter` on 2026-09-18. The
   javadoc of `TestCoverageUtils` has the numbers. It also names the one case where Quarkus does
   change a class id.
6. **test-utils:**<br>
   A small module with utilities which tests on all platforms use.
   It also holds `PublishedPoms`. Every VanillaBP repository calls this assertion to check what its
   published POMs hand an application. The repository names the file its modules publish and the
   tools of its own build. The javadoc of that class says why.<br>
   `PublishedPom` checks the flattened POM of one module: the exact version of a dependency, no
   parent, the addresses of the repository, and nothing about where the artifact is deployed. A
   module's own test calls it. The javadoc of both classes says which one to use when.<br>
   `SharedVersions` checks the versions which a repository pins for modules of both platforms. Each
   one has to be the older of the two versions which Spring Boot and Quarkus manage. The repository
   names the parent POM of each platform and the POMs which hold such pins. A pin which is another
   version on purpose says so in a comment next to it.<br>
   `PhaseTwoOutboxReader` is where a test asks what the phase-two outbox holds. It reads the
   entries, their state, their attempts and what each call belongs to. It reads the payloads next to
   them. It also writes the few things a test has to write: an entry which is due now, an entry which
   waits, and every entry opened again the way an operator repairs one. Every table name and every
   state it uses comes from the platform class which declares it. So a rename is followed in that one
   module, and not in every test which reads the outbox. This class exists so that no test spells a
   table or a column itself.<br>
   `MongoPhaseTwoOutboxReader` does the same for an application on MongoDB. It works on the database
   which a Spring Boot template or a Quarkus client hands it. It answers the same questions about
   entries and payloads, and it writes the entries a test has to plant. It takes the collection names
   and the three status values from the platform classes which declare them.<br>
   `Await` waits in a test until a condition holds, and fails with a message which says what it
   waited for. `CapturedOutput` uses it to wait for a sentence in the output. A test waits where
   another thread brings about what it checks. A wait which asks a BPMS cluster names how often it
   may ask, so the cluster is not asked ten times a second.<br>
   `IdentifiersReachingTheEngine` reads the main sources of an adapter. It reports each place which
   hands a BPMN error code, a message name, a signal name or an escalation code to the engine
   without the scoping helper. The adapter names the calls which do that, per kind, and the check
   stays the same for all adapters. `ErrorCodesReachingTheEngine` is the same check for error codes
   alone.<br>
   `StartupFindingsReader` reads what VanillaBP found while an application started, one entry per
   finding. A test then asserts the scope and the message of the same finding.
7. **bpms-double:**<br>
   The BPMS double, a fake BPMS for tests. It is published, so a repository outside this one can
   start a VanillaBP application in a test without a real BPMS. The platform's own tests run against
   this adapter, and that is what proves it for others. [Details...](./bpms-double)
8. **load-harness:**<br>
   Drives a fixed amount of work through VanillaBP and the BPMS double, counts the database
   statements it costs and compares two builds. It is published as `io.vanillabp:load-harness`, so
   an adapter repository runs the same work against its own BPMS.
   [The weekly load run...](./load-test)
9. **load-test:**<br>
   The two applications of the weekly load run, one per platform. They are built only with the Maven
   profile `load-test`, so a normal build does not pay for them. `bin/load-run.sh` builds and runs
   them. [Details...](./load-test)
10. **shared-parent:**<br>
    A parent POM and no module of its own. The modules which both platforms use name it as their
    parent: `test-utils`, `schema`, the modules of `migration-adapter`, `bpms-double/core`,
    `load-harness` and `coverage-gate`. It holds the versions of the libraries these modules use, at
    the older of the two versions which the Spring Boot BOM and the Quarkus BOM manage. So the shared
    code uses only API which both platforms have. A Spring Boot module or a Quarkus module never
    inherits it, and takes every version from the BOM of its own platform. Like every parent POM of
    this repository, it is not published. The flatten plugin writes the POM a module publishes. That
    POM names every version itself and has no parent.

### Implementation

This repository holds the following VanillaBP functions:

1. Platform integration:
   1. Loading the VanillaBP configuration in the way each platform usually loads configuration. This
      includes the configuration files per workflow module, and the conventions which make an
      explicit configuration optional.
   2. Finding [workflow modules](https://github.com/vanillabp/adapter-platform-integration/wiki/Workflow-modules).
   3. Running the deployment pipeline of each workflow module (`readBpmn` → `prepareBpmn` →
      `wireBpmn` → `readDmn` → `deployResources` → `startWorkflowProcessing`) for every configured
      adapter and [extension](https://github.com/vanillabp/adapter-platform-integration/wiki/Extensions).
      The `.dmn` files of the module are read after its BPMN files and deployed together with them,
      in the same deployment
      ([decision tables](https://github.com/vanillabp/adapter-platform-integration/wiki/Workflow-modules#decision-tables-travel-with-the-processes-calling-them)).
   4. Ending the start with `DeploymentService#endOfStartup()`. A platform integration owes the core
      this order: deploy, check, close. First `deployResources`. Then the checks which only work once
      an adapter has deployed (today the election capability of the prioritized adapters). Then
      `endOfStartup()`. If the last call is missing, the application starts as if the start had found
      nothing: no block in the log and no collected refusal. Each platform decides when that moment
      comes, and the two platforms say it in different ways (see the javadoc of `endOfStartup()`).
      `TheOrderOfAStartTest` of each platform pins the order.
   5. Finding services annotated with
      [@WorkflowService](https://github.com/vanillabp/spi-for-java/wiki/Wiring-a-process).
   6. Building a [ProcessService](https://github.com/vanillabp/spi-for-java/wiki/The-process-service) for each
      deployed process. Workflow services use it.
   7. Running [@WorkflowTask](https://github.com/vanillabp/spi-for-java/wiki/Wiring-a-task) methods for the
      adapters. This means: find the handler, load the workflow aggregate, bind the parameters, run
      the method in a transaction, save the aggregate, and map the outcome (completed / BPMN error /
      left open).
   8. Turning a workflow aggregate into the values a BPMS gets to see
      (`@SyncWithBPMS`/`@NoSyncWithBPMS`). There is one model, and every adapter uses it.
   9. A reliable second phase for a remote BPMS: the transaction outbox, its idempotency contract and
      the dispatch router.
   10. The read-only API for viewing workflows and their history across all BPMS. This includes a
       namespace per adapter for the ids of process definitions.
2. Support for migration between BPMS:
   1. Migrating within the same BPMS:
      1. From on-premise to SaaS.
      2. Between different versions.
   2. Migrating from one BPMS to another.
   3. Electing the BPMS which holds a particular workflow. VanillaBP asks the configured adapters in
      order of priority, and it remembers the answer.

### Rules and decisions worth knowing before contributing

The current implementation follows these conventions. If you keep to them, a new feature reaches
all platforms at once. The details and the reasons are in the `README.md` of each module.
[`UPGRADE.md`](./UPGRADE.md) is something else: it says what an application has to do when it moves
from VanillaBP 1.
These conventions are not what the code cites. A comment points at an entry of the
[decision log](./DECISIONS.md).

1. **Features are built in `migration-adapter`** (plain Java). A platform integration only does what
   only it can do: read configuration, scan and analyze business code, create beans, run
   transactions. If a feature needs behavior specific to a platform, express it as an interface which
   the core owns (for example `TransactionRunner`).
2. **Three SPIs, kept apart on purpose.** Applications implement the *integration SPI*
   (`vanillabp-integration-spi`): aggregate persistence, a custom outbox, the election cache. BPMS
   adapters implement the *adapter SPI* (`vanillabp-adapter-spi`). The *extension SPI*
   (`vanillabp-extension-spi`) has everything an extension uses: the interface to take part in
   deploying a workflow module, and what it reads from VanillaBP. An extension depends on it alone
   and gets the integration SPI with it, never the core. A type never lives in more than one of
   them.
3. **One adapter instance per configured adapter id**, not per adapter type. Migration is built on
   this. It is also why there are process and deployment services per id.
4. **Validate at startup, guide in the message.** A configuration error shows up when the
   application starts, and the message names the property keys to add. An application without
   configuration should still start, and its own log should lead the developer to a working setup.
5. **At least once, and never pretend exactly once.** Anything the outbox sends may be sent again.
   Operations carry a key for idempotency (a repeated call has no further effect). Remaining gaps are
   documented, not hidden.
6. **Never read state back from the BPMS into the aggregate.** The aggregate is the single source of
   truth. The only values read from a BPMS are those which a `@TaskParam` asks for explicitly.
7. **Tests: acceptance tests first**, per platform, against the published
   [BPMS double](./bpms-double). Coverage is measured separately per platform. The rule is 90% of
   instructions. `test-coverage-report/coverage-gate` breaks the build below 85% (see module 5
   above). The acceptance test proves a story, not unit coverage.
8. **A sentence which promises behavior is part of the behavior.** A javadoc, `README.md` or wiki
   sentence which promises something either has a test which fails when it stops being true, or it
   says that it is an assumption and what would prove it wrong. A story which changes behavior reads
   the claims about that behavior again before it is done. (We went through the SPIs and the wikis
   once, to start from a clean state.)

### Building

This project publishes Java 21 class files, so an application on Java 21 can use it. The build
itself runs on a JDK 21 or newer, and the workflows use the one named in `.github/workflows`. There
are also `spotless` formatters for all supported file types, so the code style stays the same
everywhere.

This command builds the project, runs all tests and generates the code coverage report:

```shell
mvn install
```

*Hint:* Use `mvn install`, not `mvn package`. The Quarkus integration tests do not load modules from
the `target` directories of the submodules. They load them from the local Maven repository, which
`mvn install` fills. Do not write `mvn install verify` either. `install` already runs every phase of
`verify`. With both, Maven walks two lifecycles per module and reports every compiler warning twice.

## Decision log

[`DECISIONS.md`](./DECISIONS.md) holds the decisions which several places in this repository rely
on. It is the one thing the code may cite. A citation reads `see decision 7 in the repository's
DECISIONS.md`. Numbers are never reused. An entry which was overturned stays and names the entry
which replaced it. So a citation written today still leads to the right place in a year.

## Noteworthy & Contributors

[VanillaBP](https://www.github.com/vanillabp/spi-for-java) was developed by [Phactum](https://www.phactum.at) with the
intention of giving back to the community as it has benefited the community in the past.

![Phactum](./readme/phactum.png)

## License

Copyright 2026 Phactum Softwareentwicklung GmbH

Licensed under the Apache License, Version 2.0
