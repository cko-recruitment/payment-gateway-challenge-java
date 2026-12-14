# Progress and continuation

Updated: 2026-12-14 (Europe/Tallinn).

## Current state

- User authorized fixes for the P1 review findings: Tomcat dependencies, trailing JSON,
  and this handoff's stale Git state.
- Branch: `P1/payment-gateway`. The P1 baseline is committed at `c55bcf6`, based on `main`
  at `78be4c6`. Git information here is a session snapshot; check live Git before continuing.
- P1 is implemented. POST processing, bank integration, and public rejection/error responses
  are still pending in their planned phases.
- This session's review fixes remain uncommitted in the working tree. This session has
  created no commits, pushes, or pull requests.

## Implementation checklist

- [x] P0: inspect assignment/starter/simulator, establish branch and baseline, prepare plan.
- [x] P1: safe models, JSON handling, and request validation.
- [x] P1 review fixes: dependencies, JSON completion, handoff, and regression tests verified.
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
- Checkstyle follows the starter's Java formatting. SpotBugs filters cover endpoint inventory,
  the service's intentional repository injection, and one loopback-only protocol test method;
  reasons are in
  [D8](decisions.md#d8---local-quality-and-security-gates).
- Switched to the native application-scoped Spring Boot BOM to isolate tool dependencies;
  the starter's global dependency management crashed the newer analysis runtime.
- Fixed two style issues, removed an unnecessary retrieval debug log flagged for possible
  log injection, and narrowed JSON-test exception declarations.
- Added [running instructions and report locations](../README.md#quality-and-security-checks).
  No SonarQube service, token, or source-code upload is required. Dependency CVEs were not
  audited by these checks.

## Review fixes

- Constrained embedded Tomcat core, EL, and WebSocket to 10.1.63 while retaining Spring Boot
  3.1.5, JDK 17, and the Gradle wrapper. Inspect the packaged JAR as well as declared versions.
- Added a real embedded-server test: valid chunked input must return 200; invalid and oversized
  trailers must return 400 even when application code handles the input-read exception.
  The fixture binds only to `127.0.0.1` on a random port and adds no production servlet.
- Enabled `FAIL_ON_TRAILING_TOKENS` in the shared Jackson mapper. Added seven trailing-content
  rejection cases and four legal trailing-whitespace cases.
- Before the fixes, the focused run executed 69 cases and failed nine: all seven JSON suffixes
  were accepted, and both malformed HTTP trailers returned 200. This confirmed the regressions
  against the original configuration. The final build passed with all 139 tests, zero failures,
  errors, or skips, and all four quality/security analysis tasks passing.
- Inspected the packaged application JAR: core, EL, and WebSocket are all Tomcat 10.1.63;
  the test-only servlet is absent. This fixes the reviewed dependency issue without claiming
  a complete dependency audit or reverse-proxy penetration test.
- Corrected the committed-baseline snapshot above. Reasons and verification limits are in
  [D9](decisions.md#d9---fix-the-p1-review-findings). P2 remains the next implementation slice.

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
- The committed P1 baseline passed 125 tests. Review fixes add 14 regression cases for a total
  of **139 tests** across six classes: validation 54, JSON binding 66, safe payment invariants 9,
  UTC clock boundaries 4, retrieval 3, and real Tomcat HTTP parsing 3.
- Tests cover missing/null/blank inputs, length and ASCII digit boundaries, supported
  currencies, expiry month/year and rollover, positive long amounts, JSON types/overflow,
  leading zeroes, sensitive string output/messages, and the safe retrieval contract.
- `checkstyleMain`, `checkstyleTest`, `spotbugsMain`, and `spotbugsTest` passed with zero
  unexcluded findings. Both SpotBugs XML reports confirm FindSecBugs is enabled and there
  are no analysis errors. Executable and plain JARs were produced under `build/libs/`.
- Documentation checks passed: all 27 local links/anchors resolve across five Markdown files.
  Changed-file whitespace/EditorConfig, XML configuration, and `git diff --check` passed.
  No obsolete model references remain.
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