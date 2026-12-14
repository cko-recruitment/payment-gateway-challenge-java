# Design decisions and assumptions

Status: P1 models, validation, JSON configuration, and retrieval migration are implemented.
POST processing, bank integration, and HTTP rejection handling remain planned. See
[progress](progress.md) for verification and the next task.
These decisions resolve gaps in the supplied assignment. They are not additional requirements
from Checkout.com. Change a decision when the requirements or evidence warrant it, and update
its tests and documentation together. A separate approval ceremony is not needed for each choice.

Keep this as a short decision log. For a substantial new choice, record the context, decision,
reason, and consequence here; separate ADR files are unnecessary at the current project size.

## D1 - Extend the existing application

Use Java 17, the checked-in Gradle wrapper, Spring MVC, the configured `RestTemplate`,
constructor injection, and the existing controller/service/repository structure. Add a small
bank client and Jakarta Bean Validation. Keep the provided framework versions for this task
unless a concrete compatibility or security issue requires a change.

Reason: the starter already supplies the needed HTTP, testing, and OpenAPI capabilities.
The assessment rewards maintainability; additional frameworks and generic abstractions
would add work without meeting another requirement.

Consequence: no additional database, repository interface hierarchy, reactive stack, or
resilience framework. A single thread-safe in-memory repository is enough.

## D2 - Gateway HTTP and JSON contract

Preserve the starter's `GET /payment/{id}` and add `POST /payment`. The bank's separate route
remains `/payments`. `@RestController("api")` in the starter names a bean; it does not add
an `/api` route prefix.

Keep snake_case on input and the starter's camelCase response fields. The assignment does
not mandate routes or naming. Retaining the existing retrieval contract limits unrelated
changes; `cardNumberLastFour` changes to a string to preserve leading zeroes.

Example input (expiry is illustrative and must be future at execution time):

```json
{
  "card_number": "2222405343240001",
  "expiry_month": 12,
  "expiry_year": 2030,
  "currency": "GBP",
  "amount": 100,
  "cvv": "012"
}
```

POST returns HTTP 201 and `Location: /payment/{id}` for both bank-authorized and
bank-declined payments, because each produces a retrievable gateway record. GET returns
HTTP 200 with the same shape. A gateway-generated UUID is independent of the bank code.

```json
{
  "id": "f92d6b7b-30e6-40b6-b0a2-65c446d1aac2",
  "status": "Authorized",
  "cardNumberLastFour": "0001",
  "expiryMonth": 12,
  "expiryYear": 2030,
  "currency": "GBP",
  "amount": 100
}
```

Only `Authorized` and `Declined` are stored payment statuses. A rejection is an unsuccessful
creation attempt and has no payment ID or retrieval record.

## D3 - Validation boundaries

- Card number and CVV must be JSON strings matching ASCII `[0-9]` with lengths 14-19
  and 3-4 respectively. Preserve leading zeroes. Do not trim, remove separators, run a
  Luhn check, or add card-brand restrictions; those rules are absent from the assignment.
- Require integer JSON tokens for expiry month/year and amount. Disable fractional-to-integer
  and string-to-number coercion for these fields, and numeric-to-string coercion for PAN/CVV.
  Use nullable input fields so omission and null cannot silently become zero.
- Reject additional JSON values or garbage following the request object. Trailing JSON
  whitespace is allowed. The shared mapper enables `FAIL_ON_TRAILING_TOKENS` so validation
  cannot accept a valid first object while silently ignoring the rest of the document.
- Accept exactly `GBP`, `USD`, and `EUR`, case-sensitive. This is the chosen three-code
  allowlist; do not accept every currency recognized by the JDK.
- Interpret the expiry requirement literally: `YearMonth(expiry)` must be strictly after
  `YearMonth.now(clock)`. Reject the current month; allow a later month in the current year.
  Use a UTC `Clock` bean and fixed clocks in tests. Reject invalid or unrepresentable years
  as client errors. This assumption excludes cards expiring in the current month.
- Choose strictly positive amounts representable by Java `long` (1 to 9223372036854775807)
  in minor units. No decimal conversion or floating-point arithmetic is needed. Positivity
  and the upper bound are assumptions: the assignment specifies only a required integer.

Reason: explicit boundaries keep behavior deterministic and prevent an AI session from
silently adding validation rules. Uppercase currencies, the expiry boundary, and positive
amounts should be explained during the take-home review.

P1 implementation: `PostPaymentRequest` is an immutable record with Jakarta constraints;
its `toString()` redacts the entire request. `FutureExpiryValidator` receives the application's
UTC `Clock` through constructor injection using Spring's constraint validator factory. Missing
or invalid-range months are left to field constraints; unsupported years produce a validation
failure. Expiry failures are class-level violations, so the future HTTP error mapper must
include global validation errors as well as field errors.

`JacksonConfiguration` rejects scalar coercion for integer and textual types through Boot's
shared mapper customizer. This also applies to future bank DTOs. Missing/null fields remain
null for Bean Validation to reject. This uses the existing Jackson support without custom
deserializers. Binding and validation are tested separately until POST is introduced in P3.

## D4 - Safe payment storage

Keep the full card number and CVV only in the transient incoming request and outgoing bank
request. They must never enter the repository, API responses, logs, or exception messages.
Remove or redact the starter's request `toString()`, which currently includes CVV.

Persist one immutable payment value containing only the required response fields, keyed by
UUID in a `ConcurrentHashMap`. Sharing that safe representation for POST and GET is enough
for this small application; avoid maintaining duplicate response classes with identical fields.
Return the last four digits as an exactly four-character string.

P1 implementation: the shared stored/returned value is the `Payment` record; the duplicated
`PostPaymentResponse` and unused `GetPaymentResponse` classes were removed. The record's
constructor rejects a non-final status or a last-four value other than four ASCII digits,
preventing an accidental full PAN from entering the repository through that field. Constructor
error messages contain no supplied values; request validation owns the input metadata rules.

The repository's `ConcurrentHashMap` change was brought forward from P3 while migrating its
value type. That completes the storage model without leaving a mutable response or an unsafe
map for later orchestration to use. No persistence abstraction was added.

Reason: the assignment permits in-memory storage and requires masked retrieval. Keeping
less data makes both implementation and review simpler. In-memory records disappear on
restart and are local to one process; this solution does not claim production readiness.

## D5 - Bank wire format and outcome handling

The bank client sends `POST {bank.base-url}/payments` with these fields only:

```json
{
  "card_number": "2222405343240001",
  "expiry_date": "12/2030",
  "currency": "GBP",
  "amount": 100,
  "cvv": "012"
}
```

Format expiry as zero-padded `MM/YYYY`, using a stable locale. Default the configurable bank
base URL to `http://localhost:8080`; keep the gateway at its existing port 8090. Configure
connect and read timeouts, initially 2 seconds and 5 seconds respectively.

Require a valid JSON bank response with a boolean `authorized`. Map true to `Authorized`
and false to `Declined`. Require a nonblank `authorization_code` for an authorized result;
allow the simulator's empty code for a decline. The bank code is not part of the gateway
response or the stored payment. Do not reproduce the card-ending simulator logic in code.

Store and return a payment only after a definitive, valid bank response. No technical failure
is converted into a decline. Do not automatically retry: a timeout can leave the actual bank
outcome unknown, and retrying a payment without idempotency could duplicate it. Durable
reconciliation and idempotency are outside this assessment's scope.

## D6 - Errors and rejection semantics

| Situation | HTTP response | Bank call / stored payment |
| --- | --- | --- |
| Invalid POST fields, malformed JSON, or wrong JSON types | 400, `status: Rejected`, safe message and optional field errors | No bank call; no record |
| Malformed retrieval UUID | 400, safe message | No bank call; no new record |
| Payment UUID not found | 404, safe message | No bank call; no new record |
| Bank HTTP 503 or connection failure | 503, safe availability message | At most one attempt; no record |
| Bank connect/read timeout | 504, safe timeout message | At most one attempt; no record |
| Bank HTTP 400, other non-success status, or invalid success body | 502, safe upstream message | One attempt; no record |

Example validation error:

```json
{
  "status": "Rejected",
  "message": "Payment request is invalid",
  "errors": [
    { "field": "card_number", "message": "must contain 14 to 19 digits" }
  ]
}
```

Malformed JSON may use the same status/message without field errors. Other error categories
need a safe `message`; they do not have a payment status or payment ID. Never echo rejected
values or raw bank response bodies, including through framework exception text.

Reason: a decline is a bank decision, rejection is input validation, and infrastructure failure
has no definitive payment result. The brief leaves HTTP error behavior unspecified. In
particular, a bank 400 after gateway validation indicates an integration problem, so return 502.

## D7 - Test the boundaries without Docker

Use the existing JUnit 5, Mockito, and Spring test support. Use `MockRestServiceServer` for
the bank client's real serialization and response handling; use MockMvc for HTTP behavior.
Exercise service orchestration and a POST -> GET application flow with the bank HTTP layer
stubbed. Use fixed clocks and independent in-memory test state.

Reason: most behavior is deterministic mapping, validation, and storage. These tests run
quickly without Docker; the supplied simulator remains a separate smoke-test target. Add
no coverage percentage target or extra testing framework solely for the assessment.

P1 uses a minimal Spring validation context with a fixed clock, a Jackson test slice importing
the production customizer, focused storage/clock-boundary tests, and the existing full-context
MockMvc retrieval tests. Retrieval checks both final statuses and exactly the seven allowed
response fields. No production POST route or bank test double was added for this phase.

Record exact verification outcomes in [progress](progress.md), including smoke checks that
could not be run. Keep [the acceptance matrix](implementation-plan.md#acceptance-matrix)
aligned with this contract.

## D8 - Local quality and security gates

The user requested automated security/cleanliness tooling after P1. Use Gradle's built-in
Checkstyle plugin plus the SpotBugs plugin with FindSecBugs. Wire the checks into the existing
`check`/`build` lifecycle for production and test code. Fail on findings, retain HTML/XML
reports, and keep tool versions pinned in `build.gradle`.

The initial pins are Checkstyle 12.3.1 (the Java 17-compatible line), SpotBugs Gradle plugin
6.5.15, SpotBugs engine 4.10.5, and FindSecBugs 1.14.0. Use maximum SpotBugs effort and include
low-confidence findings so potential issues are reviewed rather than silently discarded.

For Groovy configuration, use `Effort.MAX` and direct field access `Confidence.@LOW`.
The Kotlin-compiled `Confidence` enum generates a nested class named `LOW`; plain
`Confidence.LOW` resolves to that class in Groovy and cannot be assigned as an enum value.
Direct field access reads the actual constant and avoids IntelliJ's false `valueOf` warning.
Configure the two report tasks by their literal names (`spotbugsMain`/`spotbugsTest`) to
avoid the IDE's incorrect generic-type warning for `withType(SpotBugsTask)`.

Reason: a reviewer can run useful checks with the existing JDK/wrapper and no analysis server,
account, token, or source-code upload. A SonarQube deployment adds infrastructure to this small
assessment; the local tools cover the requested source hygiene and security-pattern analysis.
No dependency vulnerability database or coverage-percentage gate is introduced.

The Checkstyle rules cover common import, brace, whitespace, indentation, and line-length
mistakes. They preserve `.editorconfig`, including its final-newline policy, and leave the
simulator untouched. These checks report problems without automatically rewriting files.

Use Gradle's native Spring Boot BOM support, scoped to application dependencies, instead of
the starter's global `io.spring.dependency-management` plugin. The global management downgraded
the analysis tools' Commons Lang dependency and crashed SpotBugs (`SystemProperties` missing).
The native platform keeps Spring Boot 3.1.5 as the application baseline while allowing each
analysis tool to resolve its own dependencies. Avoid tool fixes that force newer libraries
onto the application runtime.

The original filters in `config/spotbugs/exclude.xml` cover two cases: `SPRING_ENDPOINT` is
[endpoint inventory](https://find-sec-bugs.github.io/bugs.htm#SPRING_ENDPOINT), and
`EI_EXPOSE_REP2` is excluded only for the service constructor accepting
`PaymentsRepository`, whose shared mutable state is intentional Spring dependency injection.
Other mutability/security warnings remain enabled. The starter's unnecessary retrieval debug
log was removed after a log-injection warning, and JSON tests now declare the specific Jackson
exception rather than a blanket `Exception`. This keeps the gate useful without adding
sanitization to a log line the application does not need.

The protocol regression added for D9 has one further test-only `UNENCRYPTED_SOCKET` filter,
restricted to the exact `TomcatRequestParsingTest` method and parameter types. It sends raw
HTTP solely to its own server bound to `127.0.0.1` on a random port, with no card data. Raw
HTTP is necessary to construct trailers that a normal HTTP client would refuse to send.
The unencrypted-socket detector remains enabled for production code and every other method.

Sources: [Gradle Checkstyle integration](https://docs.gradle.org/8.2.1/userguide/checkstyle_plugin.html),
[SpotBugs Gradle integration](https://github.com/spotbugs/spotbugs-gradle-plugin),
[FindSecBugs](https://find-sec-bugs.github.io/),
[Checkstyle runtime compatibility](https://checkstyle.org/), and
[Spring Boot's native BOM support](https://docs.spring.io/spring-boot/docs/3.1.5/gradle-plugin/reference/htmlsingle/#managing-dependencies.gradle-bom-support).

## D9 - Fix the P1 review findings

F1: override the starter's embedded Tomcat 10.1.15 with application-scoped dependency
constraints for `tomcat-embed-core`, `tomcat-embed-el`, and `tomcat-embed-websocket`, all using
10.1.63. This release is published for all three modules and stays within the Java 17-compatible
Tomcat 10.1 family. Keep Spring Boot 3.1.5 and the Gradle wrapper unchanged; this is a targeted
server security update rather than an application framework migration.

Reason: the packaged 10.1.15 falls within the affected range of CVE-2023-46589. Native BOM
constraints let a patched server release win over the starter's older recommendation without
changing the analysis tools' dependencies. Keep the three embedded modules aligned when
changing this pin. Sources: [Apache's security advisory](https://tomcat.apache.org/security-10.html)
and [Tomcat version/Java compatibility](https://tomcat.apache.org/whichversion.html).

`TomcatRequestParsingTest` exercises the real embedded server with a test-only request reader.
It accepts a valid chunked body and requires HTTP 400 for invalid or oversized trailers even
when the reader handles the resulting `IOException`. This checks the container error-handling
path involved in the advisory. The test servlet is registered only by `@TestConfiguration`;
it does not add a production payment-processing route. No bank service or Docker is used.
This direct HTTP regression is not a full reverse-proxy penetration test or a complete
dependency CVE audit.

F2: enable `DeserializationFeature.FAIL_ON_TRAILING_TOKENS` in the existing shared Jackson
customizer. Field validation alone cannot inspect unread bytes. Tests reject a second object,
array, scalar, or invalid text after the payment object and preserve legal trailing whitespace.
The single-document rule will also apply to the bank response DTOs introduced in P2.

F3: correct the handoff's stale Git snapshot. P1 is already committed at `c55bcf6`; these
review fixes are subsequent working-tree changes. Inspect Git again before each session;
the progress document records a snapshot and cannot track later user commits automatically.