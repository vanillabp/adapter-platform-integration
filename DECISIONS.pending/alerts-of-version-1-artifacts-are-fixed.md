### A security alert from a version-1 artifact of the migration tests is fixed, not dismissed

Decided by the maintainer on 2026-12-21.

**What.** A migration test runs artifacts of version 1, so that it proves the path from version 1 to
version 2. Such an artifact can bring a library with a known vulnerability, and GitHub then reports
an alert for the repository. That alert is fixed like any other: by a newer version of the library,
for example a version override in test scope. It is not dismissed as "test only" or "version 1
only". The override is right only as long as the migration test still proves the path from version
1. If it no longer does, the test needs another fix, not a weaker override.

Nobody of the team dismisses an alert. Where a code-scanning result is no real problem, the pull
request lists it with rule, file and reason, and the maintainer decides.

**Why.** An open alert says nothing about where the library is used, and a dismissed one hides the
next real alert of the same library. A repository without open alerts shows a new one at once. And
a test scope still runs on the machines which build the repository.

**What this applies to here.** This repository runs no artifact of version 1 today. The rule holds
for every migration test added later, and for the adapter repositories, which have such tests.
