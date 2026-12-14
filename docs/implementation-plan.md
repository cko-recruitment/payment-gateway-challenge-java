# Payment gateway implementation plan

This plan is for the offline take-home assessment. Its goal is a small, explainable solution
with automated tests and enough durable context for another AI session to continue safely.
Current completion state and the next task belong in [progress](progress.md).

## Requirements from the supplied assignment

The table preserves the assignment's requirements. Choices it leaves open are documented
separately in [design decisions](decisions.md).

| ID | Requirement |
| --- | --- |
| R1 | Accept a card payment and return `Authorized`, `Declined`, or `Rejected` as appropriate. |
| R2 | Require a card number of 14-19 numeric characters. |
| R3 | Require an expiry month from 1-12 and an expiry month/year combination in the future. |
| R4 | Require a three-character ISO currency code; support no more than three currencies. |
| R5 | Require an integer amount in minor currency units. |
| R6 | Require a CVV of 3-4 numeric characters. |
| R7 | Reject invalid requests without calling the acquiring bank; no payment is created. |
| R8 | For bank-authorized and bank-declined payments, return an ID, status, last four card digits, expiry month/year, currency, and amount. |
| R9 | Retrieve a previously made payment by its ID with the same safe payment details. |
| R10 | Integrate the supplied bank simulator; retain its configuration unchanged. |
| R11 | In-memory storage is sufficient. Code must compile and have automated tests. |
| R12 | Document key design considerations and assumptions; favor simplicity and maintainability. |

The simulator accepts `POST http://localhost:8080/payments` with `card_number`,
`expiry_date` (`MM/YYYY`), `currency`, `amount`, and `cvv`. Odd final card digits produce
HTTP 200 with `authorized: true`; 2/4/6/8 produce HTTP 200 with `authorized: false`;
0 produces HTTP 503. Missing required bank fields produce HTTP 400. These are simulator
behaviors, not rules to reimplement inside the gateway.

## Starter baseline and intended shape

These observations describe the unmodified starter inspected in P0. See
[progress](progress.md) for what has since been implemented.

- The starter targets Java 17, Spring Boot 3.1.5, and Gradle wrapper 8.2.1.
- Existing `GET /payment/{id}` reads a mutable response from a `HashMap` repository.
- `processPayment` only generates a UUID; no POST route or bank call exists.
- The incoming model currently accepts last-four digits instead of a full card number,
  represents CVV as an integer, and includes CVV in `toString()`.
- Two controller tests cover retrieval and not-found. They do not test payment processing.
- A configured `RestTemplate`, Spring test dependencies, and OpenAPI UI already exist.

Extend the existing controller -> service -> repository flow with a small bank client.
The client owns bank DTOs, serialization, and transport error translation. The service
orchestrates a bank call and stores a safe payment only after a definite bank outcome.
The controller and exception advice own HTTP behavior. Retrieval uses only the repository.
Bean Validation handles input rules, including a small cross-field expiry validator.

The planned route names, JSON examples, expiry boundary, currency allowlist, amount range,
and error mapping are specified once in [design decisions](decisions.md).

## Implementation slices

Execute in this order after implementation is requested. Each slice should leave the build
compiling and its relevant tests green. The suggested commit subjects are organizational
guidance; this plan does not create commits automatically.

### P0 - Establish the baseline and working context

- Check the branch and worktree; use `P1/payment-gateway` for the first implementation phase.
- Verify JDK 17 and the checked-in wrapper; run the existing tests.
- Read the simulator and record assumptions, acceptance checks, and continuation state.
- See [progress](progress.md) for the completed baseline and local environment details.

### P1 - Correct the data models and validation

Suggested commit: `feat: define safe payment models and request validation`

- Replace incoming last-four digits with a full `card_number` string. Use strings for CVV
  and outgoing last-four digits, nullable integers for expiry fields, and `Long` for amount.
- Add `spring-boot-starter-validation` for Jakarta validation support.
- Implement required fields, digit/length checks, currency allowlist, amount constraints,
  and cross-field expiry validation with an injectable UTC clock.
- Configure JSON handling to reject fractional or coerced input for typed payment fields.
- Create one immutable safe payment representation and consolidate duplicate response models
  where useful. Update existing retrieval fixtures for last-four strings.
- Remove sensitive request `toString()` output. Retain neither full card number nor CVV in
  the stored payment representation.

Done when: model/JSON boundary tests cover the rules in the decisions document, leading
zeroes survive, and existing retrieval tests still pass. No bank calls are needed here.

User-requested follow-up to P1: `check` now includes Checkstyle and SpotBugs with FindSecBugs.
Run it for subsequent Java changes and review generated reports. Keep any justified exclusions
narrow and documented in [D8](decisions.md#d8---local-quality-and-security-gates).

### P2 - Implement the acquiring bank client

Suggested commit: `feat: integrate acquiring bank simulator client`

- Use the existing `RestTemplate` through a dedicated bank client with separate wire DTOs.
- Externalize the bank base URL and finite connect/read timeouts in application configuration.
- Map validated input to exactly the simulator's JSON shape and zero-padded expiry date.
- Map the bank's boolean authorization result; validate the response before trusting it.
- Translate unavailable, timeout, non-success, and malformed-response cases into typed
  technical failures. Do not automatically retry payment requests.

Done when: `MockRestServiceServer` tests assert the outgoing path/body, authorized and
declined responses, and technical failure classifications. Tests need no running simulator.

### P3 - Process and retrieve payments end to end

Suggested commit: `feat: process and retrieve payment outcomes`

- Add `POST /payment` with request validation, using the contract in the decisions document.
- Orchestrate one bank call. On authorization or decline, assign a gateway UUID, derive
  the last four digits, save one safe payment, and return the complete representation.
- Reuse the thread-safe in-memory map and immutable payment values introduced in P1.
  Avoid new persistence layers.
- Preserve `GET /payment/{id}` and return the same response shape for stored outcomes.
- Return a `Location` header on creation. Keep bank authorization codes internal to the
  client interaction; they are not required in the gateway response.

Done when: a controller/service integration test with a stubbed bank can POST then GET
an authorized payment and a declined payment; the UUID and every response field match.
Retrieval must make no bank call.

### P4 - Complete rejection and technical error behavior

Suggested commit: `fix: handle rejected payments and bank failures safely`

- Extend the exception advice to cover validation, malformed JSON/types, bad UUIDs,
  missing payments, and the bank client's typed failures with the planned HTTP statuses.
- Return explicit `Rejected` on invalid POSTs without an ID or a stored payment.
- Exclude rejected values and raw upstream error content from responses and logs.
- Fill the acceptance matrix below. Prove rejected and technical-failure paths do not save
  a payment; rejected requests do not reach the bank; failures are not retried.

Done when: all required outcomes and boundary cases pass deterministically, including the
existing retrieval behavior. The full test suite runs without Docker or external HTTP.

### P5 - Document, demonstrate, and review

Suggested commit: `docs: document payment API usage and assessment tradeoffs`

- Update the README with JDK 17 setup, wrapper commands, simulator startup, gateway startup,
  ports, configuration, OpenAPI location, and copyable POST/GET/error examples.
- Provide synthetic demo cards for authorized, declined, and unavailable bank responses.
  Generate a future expiry when preparing the examples so they remain usable.
- Run `clean build`, including the full tests and quality/security checks. When Docker is
  available, run the simulator smoke sequence: odd final digit -> create + retrieve;
  2/4/6/8 -> declined + retrieve;
  0 -> 503; invalid request -> rejected; unknown ID -> 404.
- Inspect the final diff for leaked card data, unnecessary dependencies, and unrelated work.
- Update decisions to match the delivered code and progress with exact verification results.
- Prepare to explain the flow, a validation boundary, the bank failure mapping, and the
  limits of the in-memory implementation. Follow the recruiter's submission instructions.

Done when: a reviewer can run and demonstrate the assessment from the README and every
claimed result has verification evidence. Do not open a PR against `cko-recruitment`.

## Acceptance matrix

Use parameterized tests for repetitive boundaries. Choose the narrowest useful level;
exercise one complete POST -> stored result -> GET flow through the application context.

| Case | Expected check | Suggested level |
| --- | --- | --- |
| Required fields | Missing/null each field; blank string fields -> rejected | Validation + MockMvc |
| Card number | 14/19 digits accepted; 13/20, spaces, letters, Unicode digits rejected | Validation |
| CVV | 3/4 digits accepted, including `012`; 2/5 digits and non-digits rejected | Validation |
| Expiry | Month 0/13 rejected; past/current month rejected; next month and year rollover accepted with fixed clock | Validation |
| Currency | Only the three chosen uppercase codes accepted | Validation |
| Amount | Missing/null, zero/negative, fraction, numeric string, and overflow rejected; positive integer accepted | JSON + validation |
| JSON types | Numeric PAN/CVV, string expiry fields, and malformed JSON rejected | MockMvc |
| JSON document | Extra JSON values or garbage after the request object rejected; trailing whitespace accepted | Jackson binding |
| Invalid POST | HTTP 400, `Rejected`, no ID, no bank interactions, no save, no sensitive echo | MockMvc + service |
| Bank request | Exact field names, full synthetic PAN, string CVV, `MM/YYYY`, integer amount | Bank client |
| Bank result | True -> Authorized; false with empty authorization code -> Declined | Bank client + service |
| Technical failure | 503/connect failure -> 503; timeout -> 504; bank 400/other errors or invalid body -> 502; no save/retry | Client + HTTP mapping |
| Round trip | Both final outcomes retrievable with matching ID and all required safe fields | Application integration |
| Last four | Synthetic card ending `0001` returns the string `"0001"` on POST and GET | Application integration |
| Lookup failure | Unknown UUID -> 404; malformed UUID -> 400 | MockMvc |
| Data handling | Responses, stored records, request string output, and validation/bank errors exclude full PAN/CVV | Relevant boundary tests + diff review |

## Scope and session discipline

Do not add a database, deployment stack, distributed messaging, merchant authentication,
automatic retries, refunds, or idempotency for this assessment. Document the relevant limits
instead of implementing production infrastructure.

For AI-assisted work, start each session with [AGENTS.md](../AGENTS.md) and choose the next
unfinished slice from [progress](progress.md). Read only relevant implementation files, keep
decisions and tests aligned, and leave an actionable handoff. A useful implementation prompt is:

> Read AGENTS.md and the linked planning documents. Implement P1 only. Follow the documented
> contract, run the relevant checks, review the diff, and update docs/progress.md with actual
> outcomes and the next task. Explain any design change you need to make.

If the user authorizes the full implementation, complete the remaining slices in sequence
without treating each slice boundary as a new approval requirement.