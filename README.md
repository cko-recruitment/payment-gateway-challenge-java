# Payment Gateway

[![CI](https://github.com/OWNER/payment-gateway-challenge-java/actions/workflows/verify.yml/badge.svg)](https://github.com/OWNER/payment-gateway-challenge-java/actions/workflows/verify.yml)
![Java](https://img.shields.io/badge/Java-21-blue)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.3-brightgreen)
![Build](https://img.shields.io/badge/build-Maven-C71A36)
![Tests](https://img.shields.io/badge/tests-87%20passing-brightgreen)

## 1. Overview

A card-payment authorization gateway built with **Java 21** and **Spring Boot 3.3**. It exposes two
REST endpoints — `POST /payments` to authorize a payment against a bank simulator and
`GET /payments/{id}` to read one back — and models every outcome as one of four terminal states.

The service is contract-first: the OpenAPI document is the single source of truth, the controller
implements the generated interface, and the whole design is shaped around four properties a payment
gateway cannot get wrong (section 2). Total footprint: ~2,800 lines of production code and 87 tests
that run in about ten seconds without a database, a broker or a simulator.

## 2. Key Design Considerations

Payment gateways fail differently from ordinary CRUD services: a duplicated authorization costs a
merchant real money, a leaked card number is a regulatory incident, and an ambiguous error message
turns into a support ticket. These four properties are therefore the pillars of the design, not
nice-to-haves.

| Pillar | Why it is non-negotiable | How this codebase guarantees it |
|---|---|---|
| **Idempotency** | Mobile clients and Gateways retry. A retry must never authorize twice, and a retry with a different body must never silently replay the first answer. | Atomic slot claim (`ConcurrentHashMap.putIfAbsent`) **before** validation; SHA-256 request fingerprint; `409` while in flight, `422` on fingerprint mismatch, replay when complete. |
| **PCI confinement** | The gateway must be able to say "a card number cannot reach this layer" and prove it. | PAN and CVV exist only in the inbound DTO and the outbound `ProcessorRequest`; `Payment`, logs and metrics physically cannot hold them. Enforced by types, a reflection test and ArchUnit rules. |
| **Deterministic errors** | Merchants automate on error codes; ambiguity causes either double charges or lost sales. | One error vocabulary (`GatewayErrorCode`) mapped once to status/`type`/`title`; a problem body carries exactly five fields and never leaks downstream text. |
| **Extensible routing** | Adding a processor must not mean editing the orchestrator. | `PaymentProcessor` abstraction, routing map built from configuration, and ArchUnit rules that keep `service` depending on interfaces only. |

## 3. Assumptions & Run Lean Decisions

This is an offline, single-instance take-home exercise. The following assumptions keep the focus on
the authorization logic instead of infrastructure that would add no new insight at this size.

| Assumption | Consequence |
|---|---|
| **In-memory storage is enough** | `ConcurrentHashMap` behind `PaymentRepository` / `IdempotencyStore` interfaces. Swapping in a database is an implementation change, not a redesign. |
| **The bank simulator fixes the contract** | The simulator requires a raw card number and decides outcomes by the last digit of the card (odd → authorized, even → declined, `0` → 503). That drives both the E2E card numbers and the decision not to tokenize. |
| **No real vault** | Tokenization is a separate security domain; simulating one would add a hop without teaching anything. The PCI boundary is explicit instead (section 8). |
| **No automatic reconciliation** | `UNKNOWN` is stored permanently and surfaced honestly; a fake reconciliation loop without a real acquirer report would be worse than none. |
| **Single instance, local downstream** | No circuit breaker, no distributed locking, no Kubernetes manifests. The failure modes are still mapped exhaustively. |


## 4. Architecture

```mermaid
graph TD
    Client["Merchant client"] -->|"POST /payments"| Api["Payment API<br/>Controller"]
    Client -->|"GET payment by id"| Api
    Api --> Cmd["Command Service<br/>orchestration + idempotency"]
    Api --> Qry["Query Service<br/>read by id"]
    Cmd --> Idem["Idempotency Store<br/>atomic claim + TTL"]
    Cmd --> Valid["Validator<br/>Luhn, currency, expiry"]
    Cmd --> Route["Routing Engine<br/>merchant to processor"]
    Cmd --> Repo["Payment Repository<br/>in-memory"]
    Qry --> Repo
    Route --> Adapter["Bank Adapter<br/>PCI boundary"]
    Adapter -->|"HTTP POST /payments"| Bank["Bank Simulator<br/>:8080"]
```

| Package | Responsibility |
|---|---|
| `controller` | Implements the generated OpenAPI interface. Protocol translation and delegation only; no business rules. |
| `service.command` | Orchestrates the write path: fingerprint, idempotency claim, validation, routing, processor call, persistence. |
| `service.query` | Read path. Depends on the repository only — enforced by an ArchUnit rule. |
| `service.idempotency` | Fingerprint derivation, atomic slot claim, terminal-state storage, TTL sweep. |
| `service.validation` | Business rules the schema cannot express: Luhn, currency whitelist, expiry. |
| `routing` / `processor` | Processor abstraction and its configuration-driven map; the adapter is the only place raw card data may exist. |
| `domain` / `repository` | PCI-free aggregate, error codes, storage abstraction and its in-memory implementation. |
| `exception` | One advice that renders every RFC 7807 problem response from the error code. |
| `observability` | HTTP metrics and correlation id (interceptor), business metrics, and the log allowlist. |

## 5. Core Flows

### Payment states

```mermaid
stateDiagram-v2
    [*] --> CREATED
    CREATED --> AUTHORIZED : processor approved
    CREATED --> DECLINED : processor declined
    CREATED --> REJECTED : gateway refused the request
    CREATED --> UNKNOWN : timeout, 5xx or connection failure
    AUTHORIZED --> [*]
    DECLINED --> [*]
    REJECTED --> [*]
    UNKNOWN --> [*]
    note right of UNKNOWN
        API-terminal: no automatic reconciliation.
        Retry requires a NEW Idempotency-Key.
    end note
```

| State | Meaning | Status |
|---|---|---|
| `AUTHORIZED` | The bank approved the payment. | `201` |
| `DECLINED` | The bank refused it. The request was fine; the card was not. | `201` |
| `REJECTED` | The gateway refused before calling any processor (validation failed, or no route exists). Cached for the idempotency key and never persisted, so a lookup returns `404`. | `400` |
| `UNKNOWN` | The gateway cannot tell whether the downstream processed the payment. Stored permanently; the same key keeps replaying it. | `500` / `502` / `503` / `504`, chosen by cause |

`UNKNOWN` is deliberately split into four statuses so clients can automate correctly: **500** when the
gateway itself failed (`GATEWAY_INTERNAL_ERROR`), **502** when the downstream answered but the outcome
is uncertain (`PROCESSOR_UNCERTAIN`), **503** when the downstream was never reached
(`PROCESSOR_UNAVAILABLE`), and **504** when it did not answer in time (`PROCESSOR_TIMEOUT`). All four
stay `retryable = true`; retrying safely means a **new** idempotency key.

### Idempotency replay

```mermaid
sequenceDiagram
    autonumber
    participant C as Merchant client
    participant A as Payment API
    participant S as Command Service
    participant I as Idempotency Store

    C->>A: POST /payments (same Idempotency-Key)
    A->>S: process(request, key)
    S->>I: checkAndMarkPending(key, fingerprint)
    I-->>S: COMPLETED, with the stored result
    Note over S: validation and processor are not called
    S-->>A: stored Payment
    A-->>C: identical response to the first call
```

The slot is claimed before validation, so two concurrent identical requests cannot both reach the
bank, and a replay never re-runs validation or charges twice. `409` means "still in flight"; `422`
means "same key, different request".


## 6. API Contract

| Endpoint | Status | `type` (RFC 7807) | `gatewayErrorCode` | `retryable` |
|---|---|---|---|---|
| `POST /payments` | `201` | — (payment body) | — | `false` |
| `POST /payments` | `400` | `urn:gateway:error:invalid-request` | `INVALID_REQUEST` | `false` |
| `GET /payments/{id}` | `404` | `urn:gateway:error:invalid-request` | `PAYMENT_NOT_FOUND` | `false` |
| `POST /payments` | `409` | `urn:gateway:error:idempotency-in-progress` | `IDEMPOTENCY_IN_PROGRESS` | `true` |
| `POST /payments` | `422` | `urn:gateway:error:idempotency-key-reused` | `IDEMPOTENCY_KEY_REUSED` | `false` |
| `POST /payments` | `500` | `urn:gateway:error:internal-error` | `GATEWAY_INTERNAL_ERROR` | `true` |
| `POST /payments` | `502` | `urn:gateway:error:processor-uncertain` | `PROCESSOR_UNCERTAIN` | `true` |
| `POST /payments` | `503` | `urn:gateway:error:processor-unavailable` | `PROCESSOR_UNAVAILABLE` | `true` |
| `POST /payments` | `504` | `urn:gateway:error:processor-timeout` | `PROCESSOR_TIMEOUT` | `true` |

Problem bodies carry exactly `type`, `title`, `status`, `gatewayErrorCode` and `retryable` — no
`detail`, no `instance`, no downstream text. Status, `type` and `title` are all derived from the
`GatewayErrorCode`, so the vocabulary has one mapping table in one class. The 404 case reuses the
`invalid-request` URN because the contract defines no dedicated 404 type; `gatewayErrorCode` is the
precise discriminator. Field-level detail (patterns, bounds, schemas) lives in the OpenAPI document
at `src/main/resources/openapi/payment-gateway.yaml`, and the interactive Swagger UI is served at
`/swagger-ui/index.html` while the application runs.

## 7. Testing Strategy

87 tests in the default build, plus 5 end-to-end tests that run only against the real simulator.

**Functional**

| Layer | What it proves | Command |
|---|---|---|
| Unit (no Spring) | Domain rules, bank error mapping, fingerprint and TTL arithmetic, orchestration order, both mappers, metric contracts | `make test-unit` |
| Integration (`@WebMvcTest` + `@SpringBootTest`) | Every status code, the exact five-field problem shape, header handling, the real bean graph, actuator surface, Swagger document, scheduled TTL sweep | `make test-integration` |
| End-to-end (`@Tag("e2e")`) | The five payment paths over real HTTP against the real bank simulator | `make e2e` |

**Non-functional**

| Check | What it protects | Command |
|---|---|---|
| Architecture (ArchUnit) | No PCI fields in `domain`/`service`; the read path cannot reach write-path collaborators | `make test-arch` |
| Contract assertions | Response shape and the exact problem-body field set, asserted field by field in the web-layer tests | `make test-integration` |
| Observability gates | `payment.api.*` and business counters move with the correct tags; the payment log line carries the correlation id and no card data | `make test-unit` |
| Swagger smoke test | The generated OpenAPI document is served with the payment paths | `make test-integration` |

`make verify` runs the whole suite and builds the jar; `make verify-gate` adds the JaCoCo threshold
(≥ 80 % lines on hand-written code, currently ~94 %) and the OWASP scan.


## 8. Observability & Security

| Metric | Type | Tags |
|---|---|---|
| `payment.api.requests` | counter | `method`, `http_status` (the status the client actually received) |
| `payment.api.duration` | timer | `method`, `http_status` |
| `payment.outcome` | counter | `status` ∈ {AUTHORIZED, DECLINED, REJECTED, UNKNOWN} |
| `payment.idempotency.events` | counter | `result` ∈ {ABSENT, PENDING, COMPLETED, MISMATCH} |

Every request carries a correlation id — supplied via `X-Correlation-Id` or generated, echoed back,
placed in the logging MDC and cleared afterwards. Exactly one INFO line is emitted per payment:

```text
10:01:04.632 [http-nio-8090-exec-6] INFO  [p3-demo-456] c.e.g.o.PaymentLoggingAspect - payment PaymentLogView[paymentId=9a2339d4-..., status=UNKNOWN, gatewayErrorCode=PROCESSOR_UNAVAILABLE, amount=1000, currency=USD, cardNumberLastFour=4291, merchantAccount=merchant-a, correlationId=p3-demo-456, durationMs=21]
```

Actuator exposes `health` and `prometheus` only; `env` and `heapdump` are disabled. No metric is
tagged with a payment id, a card fragment or an authorization code — tag values are enum names only.

**PCI lifecycle** — the card number exists in one place and dies there:

| Stage | Full card number | CVV |
|---|---|---|
| Inbound request DTO | yes (the PCI boundary) | yes |
| Command service → processor request | yes (the only hand-off) | yes |
| Outbound call to the bank | yes | yes |
| Persisted payment | **no** — last four digits only | **no** |
| Idempotency record | **no** — SHA-256 of eight fields | **no**, never part of the fingerprint |
| Logs | **no** — allowlisted projection | **no** |
| Metrics | **no** | **no** |

The guarantees are structural rather than redaction-based: `Payment`, the log projection and the
metric tag set physically cannot hold a card number or a CVV, and a reflection test plus ArchUnit
rules fail the build if that changes.

## 9. Packaging & Hosting

- **Dockerfile** — a single runtime stage on `eclipse-temurin:21-jre-jammy`, running as the non-root
  `appuser`. The jar is built on the host (`make verify`) and copied in. A multi-stage
  Maven-to-JRE build is the right production shape, but it downloads a large Maven base image on
  every cold build; the trade-off is deliberate and documented in the file itself.
- **Docker Compose** — starts `gateway` (port 8090) and `bank_simulator` (port 8080) on one network,
  injects `BANK_URL`, and probes the gateway with a `wget`-based healthcheck against
  `/actuator/health` (the jammy image already ships `wget`, so no package is installed for it).
- **Continuous integration** — `.github/workflows/verify.yml` runs `make verify` on every push and
  pull request to `main`, with JDK 21 and the Maven dependency cache warmed by `setup-java`.

## 10. AI-Assisted Engineering (Methodology)

This project was built with **Spec-Driven Development (SDD)** driven by an AI agent, and the working
documents are kept in the repository root on purpose — they are the evidence of the process:

| Document | Role in the process |
|---|---|
| `PROJECT_CHARTER.md` | The constitution: invariants (INV-1…INV-5), non-goals, build and dependency constraints, workflow rules. Every session starts by reading it, so the agent cannot silently drift. |
| `SPEC.md` | The specification: state machine, idempotency contract with the fingerprint field table, error-mapping tables, PCI lifecycle and validation boundaries — written before any code. |
| `SLICES.md` | The vertical-slice plan: each slice declares its scope (files to create, modify, never touch), the exact test list, the verification command and the invariants it protects. |

*Note: `SLICES.md` has been fully translated into English to demonstrate the precise AI orchestration structure. `PROJECT_CHARTER.md` and `SPEC.md` are retained in their original working language (Chinese) to serve as the authentic prompt history and architectural raw data.*

The loop was strict TDD per slice: write the failing test, show the failure, implement the minimum,
refactor, then stop at a gate for human review (`mvn test -Dtest=...`, never `mvn verify`, which is
the release gate). Architectural claims are enforced by executable rules instead of review comments —
ArchUnit for layer and PCI boundaries, a reflection test for the response DTO, and
reverse-verification experiments that deliberately break a rule to watch it fail before restoring it.

Two examples of the process surviving contact with reality: the idempotency claim was moved ahead of
business validation once a concurrency test proved the original order could double-charge; and
`UNKNOWN` gained its 500/502/503/504 split only after the error semantics were written down
explicitly enough to see that a single status could not describe four different causes.

## 11. Quick Start

```bash
make verify      # compile, run all 87 tests, build the jar (no simulator needed)
make docker-up   # gateway on :8090 plus the bank simulator on :8080
make e2e         # start the simulator, run the 5 end-to-end paths, stop it
make verify-gate # release gate: full build + coverage threshold + OWASP scan
```

Authorize a payment (replace the two `<...>` placeholders — any Luhn-valid 16-digit number works,
and its **last digit** picks the simulator outcome: odd → authorized, even → declined,
`0` → uncertain / 502):

```bash
curl -s -X POST http://localhost:8090/payments \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: demo-order-42' \
  -d '{
        "merchantAccount": "merchant-a",
        "referenceId": "order-42",
        "amount": 1000,
        "currency": "USD",
        "source": {
          "type": "card",
          "cardNumber": "<luhn-valid card number>",
          "cvv": "<cvv>",
          "expiryMonth": 12,
          "expiryYear": 2030
        }
      }'
```

```json
{
  "id": "0f8fad5b-d9cb-469f-a165-70867728950e",
  "status": "AUTHORIZED",
  "gatewayErrorCode": null,
  "retryable": false,
  "cardNumberLastFour": "4291",
  "amount": 1000,
  "currency": "USD",
  "authorizationCode": "b3f1c9a2-...",
  "createdAt": "2026-01-01T10:15:30Z"
}
```

Replaying the same `Idempotency-Key` returns this exact response without touching the bank; changing
the body under the same key returns `422`.

- **Configuration** — externalized in `application.yml` (`server.port`, `bank.merchant-accounts`,
  the actuator surface). `BANK_URL` overrides the downstream location in containers.
