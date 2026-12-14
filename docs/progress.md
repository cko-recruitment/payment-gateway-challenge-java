# Progress and continuation

Updated: 2026-12-14 (Europe/Tallinn).

## Current state

- User authorized P1 implementation and then local security/cleanliness tooling, with tests
  and updates to decisions/progress.
- Branch: `P1/payment-gateway`, based on `main` at `78be4c6`.
- P1 is implemented. POST processing, bank integration, and public rejection/error responses
  are still pending in their planned phases.
- No commits, pushes, or pull requests have been created. Planning and implementation
  changes remain in the working tree.

## Implementation checklist

- [x] P0: inspect assignment/starter/simulator, establish branch and baseline, prepare plan.
- [x] P1: safe models, JSON handling, and request validation.
- [ ] P2: acquiring bank client with deterministic contract tests.
- [ ] P3: POST processing, safe storage, and GET round trips.
- [ ] P4: rejection, technical errors, and complete boundary coverage.
- [ ] P5: runnable README, full build, simulator demo, and final review.

The full slice definitions and acceptance checks are in [the plan](implementation-plan.md).
The working contract and assumptions are in [design decisions](decisions.md).

## P1 changes

- Replaced the mutable request with a record accepting a full card number and string CVV;
  expiry fields and `Long` amount are nullable for required-field validation.
- Added Jakarta Bean Validation for required fields, ASCII digit/length rules, GBP/USD/EUR,
  positive amounts, and strictly future combined expiry with an injected UTC clock.
- Added shared Jackson configuration rejecting fractional/string/boolean coercion into
  integer fields and numeric/boolean coercion into string fields; overflow is also rejected.
- Consolidated the two response classes into one immutable `Payment` record with a string
  last-four field. Its constructor protects masking and final-status storage invariants.
- Migrated retrieval and the repository to the new record; moved the planned thread-safe
  map change into P1. The GET route and existing not-found response are preserved.
- Removed the request's bank-format expiry helper; P2 owns bank wire DTOs and formatting.
  Request string output is redacted.

## Quality/security follow-up

- Added Checkstyle and SpotBugs with FindSecBugs to `check` and therefore `build`, covering
  production and test code. Versions are pinned in `build.gradle`; findings fail the build.
- Checkstyle follows the starter's Java formatting. The two SpotBugs filters are limited to
  endpoint inventory and the service's intentional repository injection; reasons are in
  [D8](decisions.md#d8---local-quality-and-security-gates).
- Switched to the native application-scoped Spring Boot BOM to isolate tool dependencies;
  the starter's global dependency management crashed the newer analysis runtime.
- Fixed two style issues, removed an unnecessary retrieval debug log flagged for possible
  log injection, and narrowed JSON-test exception declarations.
- Added [running instructions and report locations](../README.md#quality-and-security-checks).
  No SonarQube service, token, or source-code upload is required. Dependency CVEs were not
  audited by these checks.

## Verification and local environment

- The shell defaults to Java 8 through `JAVA_HOME`; the repository requires JDK 17.
- JDK 17 is already installed at `C:\Program Files\Java\jdk-17`. Set `JAVA_HOME` in the
  current shell when running the wrapper; no global environment change is necessary.
- The reported IntelliJ sync failure used Java 8 because `.idea/gradle.xml` selected
  `#JAVA_HOME`, while the project SDK was already `17`. The ignored local Gradle setting
  now selects SDK `17`; reload the Gradle project in IntelliJ to apply it. Terminal sessions
  still need the `JAVA_HOME` selection below. README documents both settings.
- The later commit-inspection errors came from stale Gradle script metadata and an
  unregistered Checkstyle DTD. Ran IntelliJ's **Sync All Gradle Projects** and fetched the
  DTD through **Alt+Enter > Fetch external resource**. The unresolved-import and XML errors
  cleared. Updated the Groovy configuration to avoid false enum/task-type warnings;
  [D8](decisions.md#d8---local-quality-and-security-gates) records the enum field-access detail.
  README now also includes Git Bash syntax and IDE inspection troubleshooting.
- After that cleanup, `.\gradlew.bat check --no-daemon` passed with JDK 17; existing test and
  analysis outputs were up to date. Verified in IntelliJ that the blocking Gradle/XML errors
  and the Groovy enum/task-type warnings cleared. No inspections were disabled.
- The full build command below completed successfully: **125 tests passed**, with zero failures,
  errors, or skips across five test classes. The count includes parameterized cases:
  validation 54, JSON binding 55, safe payment invariants 9, UTC clock boundaries 4, retrieval 3.
- Tests cover missing/null/blank inputs, length and ASCII digit boundaries, supported
  currencies, expiry month/year and rollover, positive long amounts, JSON types/overflow,
  leading zeroes, sensitive string output/messages, and the safe retrieval contract.
- `checkstyleMain`, `checkstyleTest`, `spotbugsMain`, and `spotbugsTest` passed with zero
  unexcluded findings. Both SpotBugs XML reports confirm FindSecBugs is enabled and there
  are no analysis errors. Executable and plain JARs were produced under `build/libs/`.
- Documentation checks passed: 25 local links/anchors resolve across five Markdown files.
  Whitespace/EditorConfig, XML configuration, and `git diff --check` passed. No obsolete
  model references remain.
- The existing Git index was preserved; no files were staged or unstaged by this work.
- `.editorconfig` and `imposters/` remain unchanged. No additional testing library was added.
- Docker Compose v2.24.6 is installed. The bank simulator was inspected but not started;
  no live bank integration or smoke check was performed.

Working PowerShell verification command:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-17'
.\gradlew.bat build --no-daemon --continue
```

Before final submission, use the same JDK selection with `.\gradlew.bat clean build`.

## Next task

Start P2 when requested: implement a dedicated bank client using the existing `RestTemplate`,
separate bank wire DTOs, configurable URL/timeouts, and `MM/YYYY` formatting. Add deterministic
`MockRestServiceServer` tests for the exact request, both final outcomes, unavailable/timeout
cases, and malformed/non-success responses. Follow [D5](decisions.md#d5---bank-wire-format-and-outcome-handling).
The immutable payment model and thread-safe repository are already available for P3.

No additional user input blocks P2. HTTP rejection/error mapping, validating the future POST
boundary with `@Valid`, and full POST -> GET flows remain for P3/P4; P1 tests binding and
validation without claiming those HTTP behaviors exist.

## Handoff format for subsequent sessions

Replace the snapshot above instead of appending a transcript. Record the current branch and
scope, completed slices, exact verification commands/results, unresolved blockers, and the
next concrete task. Keep implementation state here and rationale in the decision log.