# Slices Plan (Phase 1)

> Package root is `com.example.gateway`, per PROJECT_CHARTER section 7.
> **Per-slice GATE**: the gate for every slice is `mvn test -Dtest=XxxTest` (or `mvn test`), not `mvn verify`. `mvn verify -Pcoverage-gate` is the final Definition-of-Done gate, run once Slice 12 is complete.

## Cross-slice contract

- `BankSimulatorAdapter` returns `ProcessorResult` only. It never creates `Payment`, never touches `PaymentRepository`, never touches `IdempotencyService`.
- `RoutingEngine` returns `Optional<PaymentProcessor>`. Mapping empty to `INVALID_REQUEST` is `PaymentCommandService`'s responsibility.
- **`PROCESSOR_UNAVAILABLE` → `Payment.status=UNKNOWN` → HTTP `503` → `retryable=true` → `markCompleted(UNKNOWN)`.** The client must retry with a new key; the same key returns the first UNKNOWN.
- `PROCESSOR_TIMEOUT` → `504`, `PROCESSOR_UNCERTAIN` → `502`, `GATEWAY_INTERNAL_ERROR` → `500`, all with `Payment.status=UNKNOWN` → otherwise identical to the line above.
- `INVALID_REQUEST` → `Payment.status=REJECTED` → HTTP `400` → `retryable=false` → `markCompleted(REJECTED)`. The request itself is wrong, so the merchant must correct it.
- Both `REJECTED` and `UNKNOWN` are terminal domain statuses; the HTTP code split (`400` vs `5xx`) happens in `GlobalExceptionHandler`, not in domain.
- These mappings are asserted in Slice 7 (domain status) and Slice 10 (HTTP code). Any change to one must be reflected in the other.

---

## Slice overview

| # | Slice | Key tests | Invariants |
|---|---|---|---|
| 1 | OpenAPI + Maven plugin chain + Makefile + compilation | contract generation succeeds; `make build` passes | — |
| 2 | domain model + PaymentRepository + ArchUnit | domain holds no PCI fields; query service does not call save | INV-1 |
| 3 | PaymentProcessor interface + BankSimulatorAdapter (mapping table and Math.toIntExact) | odd → AUTHORIZED, even → DECLINED, 0 → UNKNOWN/UNCERTAIN, connection refused → UNKNOWN/UNAVAILABLE | INV-3, INV-5 |
| 4 | RoutingEngine + multi-processor routing | selects by merchantAccount; no processor available → Optional.empty() | INV-4 |
| 5 | PaymentRequestValidator + business-rule tests | Luhn, currency whitelist, expiry date | — |
| 6 | IdempotencyService + fingerprint + TTL sweep | PENDING → 409, COMPLETED → returns the first response, MISMATCH → 422, fingerprint excludes cvv, different referenceId → different fingerprint | INV-2 |
| 7 | PaymentCommandService core orchestration | four-state mapping, idempotency check before business validation, UNKNOWN is stored | INV-2, INV-3, INV-5 |
| 8 | ProcessorInvoker + exception mapping | timeout → UNKNOWN/TIMEOUT, internal error → UNKNOWN/INTERNAL_ERROR, connection refused → UNKNOWN/UNAVAILABLE | INV-3, INV-5 |
| 9 | PaymentQueryService + read-path isolation tests | the read path does not depend on processor / idempotency | — |
| 10 | Controller + @WebMvcTest | status codes, Problem Details, no PAN/CVV in responses, UNKNOWN semantics, authorizationCode only for AUTHORIZED | INV-1 |
| 11 | AOP + PaymentLogView + PaymentMetrics + Actuator surface | logs contain no PAN/CVV, metric tags contain no PAN and no authorizationCode | INV-1 |
| 12 | AsciiDoc + PlantUML + README decision record | nine diagrams render, design.html is self-contained | — |

---

## Slice 1 in detail

### SCOPE

**Files to CREATE**
- `src/main/resources/openapi/payment-gateway.yaml`
- `Makefile`

**Files to MODIFY**
- `pom.xml`
- `.gitignore` (add a `target/` entry)

**Files to DELETE**
- `build.gradle`
- `settings.gradle`
- `gradlew`
- `gradlew.bat`
- `gradle/wrapper/gradle-wrapper.properties`
- `gradle/wrapper/gradle-wrapper.jar`

**DO NOT TOUCH**
- Any file under `src/main/java`
- Any file under `src/test/java`
- `imposters/**`
- `docker-compose.yml`

### TESTS

- **No behavior test applies; verification is build success.**
- Justification per Charter 4.2: this slice only establishes contract generation and build plumbing. There is no domain behavior or public service method whose branch coverage can be meaningfully asserted by a unit test. The correct gate is that the OpenAPI generator runs and the project compiles.

### VERIFICATION

- `mvn -B generate-sources`
- `make build`

### INVERSED INVARIANTS

- None. Build success only proves the contract and Maven plugin chain are wired correctly.

---

## Slice 2 in detail

### SCOPE

**Files to CREATE**
- `src/main/java/com/example/gateway/domain/Payment.java`
- `src/main/java/com/example/gateway/domain/PaymentStatus.java`
- `src/main/java/com/example/gateway/domain/GatewayErrorCode.java`
- `src/main/java/com/example/gateway/domain/IdempotencyRecord.java`
- `src/main/java/com/example/gateway/repository/PaymentRepository.java`
- `src/main/java/com/example/gateway/repository/InMemoryPaymentRepository.java`
- `src/test/java/com/example/gateway/architecture/ArchitectureTest.java`
- `src/test/java/com/example/gateway/domain/DomainModelTest.java`

**Files to MODIFY**
- None

**DO NOT TOUCH**
- `src/main/java/com/checkout/payment/gateway/**`
- `src/test/java/com/checkout/payment/gateway/**`
- `src/main/resources/**`
- `pom.xml`
- `Makefile`
- `docker-compose.yml`
- `imposters/**`

### TESTS

- `paymentDoesNotExposeCardNumberOrCvv`
  - reflection: `Payment.class` declares no field named `cardNumber` or `cvv`.
- `domainAndServiceDoNotReferencePciTypes`
  - Rule A: classes under `..domain..` must NOT declare a field named `cardNumber` or `cvv`.
  - Rule B: classes under `..service..` must NOT declare a field named `cardNumber` or `cvv`.
  - Rule C: classes under `..domain..` must NOT reference `PaymentRequest`, `PaymentSource`, or any class declaring a `cardNumber` / `cvv` field.
  - Rule D (NOT a rule, explicitly documented as excluded): `..service..` MAY reference `PaymentRequest` — this is necessary to pass PAN/CVV through to `ProcessorRequest`. This is a deliberate design choice, not an oversight.
- `queryServiceMustNotCallPaymentRepositorySave`
  - ArchUnit rule: classes under `..service.query..` must not call `PaymentRepository.save`.
  - **The rule is declared here; `PaymentQueryService` only appears in Slice 9, so in this slice the rule passes because the candidate set is empty. Once Slice 9 adds that class, the rule becomes substantive.**

### VERIFICATION

- `mvn test -Dtest=ArchitectureTest,DomainModelTest`

### INVERSED INVARIANTS

- **INV-1**.

---

## Slice 3 in detail

### SCOPE

**Files to CREATE**
- `src/main/java/com/example/gateway/routing/PaymentProcessor.java`
- `src/main/java/com/example/gateway/routing/ProcessorRequest.java`
- `src/main/java/com/example/gateway/routing/ProcessorResult.java`
- `src/main/java/com/example/gateway/processor/BankSimulatorAdapter.java`
- `src/test/java/com/example/gateway/processor/BankSimulatorAdapterTest.java`

**Files to MODIFY**
- None

**DO NOT TOUCH**
- `src/main/java/com/checkout/payment/gateway/**`
- `src/main/java/com/example/gateway/domain/**`
- `src/main/java/com/example/gateway/repository/**`
- `src/main/java/com/example/gateway/service/**`
- `src/main/java/com/example/gateway/routing/RoutingEngine.java`
- `src/main/resources/**`
- `pom.xml`
- `Makefile`

### TESTS

- `authorizesWhenCardNumberEndsWithOddSuffix`
  - `ProcessorResult.status=AUTHORIZED`, `gatewayErrorCode=null`, `retryable=false`, `authorizationCode` is not blank.
- `declinesWhenCardNumberEndsWithEvenSuffix`
  - `ProcessorResult.status=DECLINED`, `gatewayErrorCode=null`, `retryable=false`.
- `unknownUncertainWhenBankReturns503ForZeroSuffix`
  - `ProcessorResult.status=UNKNOWN`, `gatewayErrorCode=PROCESSOR_UNCERTAIN`, `retryable=true`.
- `unknownUnavailableWhenConnectionRefused`
  - simulate a refused connection.
  - `ProcessorResult.status=UNKNOWN`, `gatewayErrorCode=PROCESSOR_UNAVAILABLE`, `retryable=true`.
- `unknownTimeoutWhenReadTimeout`
  - simulate a read timeout.
  - `ProcessorResult.status=UNKNOWN`, `gatewayErrorCode=PROCESSOR_TIMEOUT`, `retryable=true`.
- `unknownUncertainWhenBankReturnsOther5xx`
  - simulate a non-timeout 5xx.
  - `ProcessorResult.status=UNKNOWN`, `gatewayErrorCode=PROCESSOR_UNCERTAIN`, `retryable=true`.
- `unknownUncertainWhenBankReturns4xx`
  - Simulate bank simulator returns HTTP 400 with body `{ "error_message": "..." }`
  - Assert `ProcessorResult.status = UNKNOWN`
  - Assert `gatewayErrorCode = PROCESSOR_UNCERTAIN`
  - Assert `retryable = true`
  - Assert `ProcessorResult` contains no `cardNumber` or `cvv`
- `processorResultDoesNotExposePciFields`
  - reflection: `ProcessorResult.class` declares no `cardNumber` / `cvv` field.

**Note**: `BankSimulatorAdapter` converts amounts with `Math.toIntExact(amount)`; the business upper bound guarantees it can never overflow.

### VERIFICATION

- `mvn test -Dtest=BankSimulatorAdapterTest`

### INVERSED INVARIANTS

- **INV-3**: a raw bank error code never leaks out as a domain error code.
- **INV-5**: every uncertain failure, and every failure where the downstream was certainly not reached, maps to `UNKNOWN` with a specific `gatewayErrorCode`.

---

## Slice 4 in detail

### SCOPE

**Files to CREATE**
- `src/main/java/com/example/gateway/routing/RoutingEngine.java`
- `src/test/java/com/example/gateway/routing/RoutingEngineTest.java`

**Files to MODIFY**
- None

**DO NOT TOUCH**
- `src/main/java/com/checkout/payment/gateway/**`
- `src/main/java/com/example/gateway/domain/**`
- `src/main/java/com/example/gateway/repository/**`
- `src/main/java/com/example/gateway/service/**`
- `src/main/java/com/example/gateway/processor/**`
- `src/main/java/com/example/gateway/routing/PaymentProcessor.java`
- `src/main/java/com/example/gateway/routing/ProcessorRequest.java`
- `src/main/java/com/example/gateway/routing/ProcessorResult.java`
- `src/main/resources/**`
- `pom.xml`
- `Makefile`

### TESTS

- `routesKnownMerchantAccountToConfiguredProcessor`
  - register one `PaymentProcessor` for `merchantAccount="merchant-a"`.
  - assert that `RoutingEngine.select("merchant-a")` returns an `Optional` containing that instance.
- `returnsEmptyOptionalForUnknownMerchantAccount`
  - assert it returns `Optional.empty()` and does not throw.
  - **Do not assert `INVALID_REQUEST` here** — that mapping belongs to `PaymentCommandService`.
- `routingEngineDoesNotReferenceGatewayErrorCodeOrPaymentStatus`
  - ArchUnit or classpath check: `RoutingEngine` does not depend on `GatewayErrorCode` / `PaymentStatus`.

### VERIFICATION

- `mvn test -Dtest=RoutingEngineTest`

### INVERSED INVARIANTS

- **INV-4**.

---

## Slice 5 in detail

### SCOPE

**Files to CREATE**
- `src/main/java/com/example/gateway/service/validation/PaymentRequestValidator.java`
- `src/test/java/com/example/gateway/service/validation/PaymentRequestValidatorTest.java`

**Files to MODIFY**
- None

**DO NOT TOUCH**
- `src/main/java/com/checkout/payment/gateway/**`
- `src/main/java/com/example/gateway/domain/**`
- `src/main/java/com/example/gateway/repository/**`
- `src/main/java/com/example/gateway/routing/**`
- `src/main/java/com/example/gateway/processor/**`
- `src/main/java/com/example/gateway/service/idempotency/**`
- `src/main/java/com/example/gateway/service/command/**`
- `src/main/java/com/example/gateway/service/query/**`
- `src/main/resources/**`
- `pom.xml`
- `Makefile`

### TESTS

- `validLuhnPassesValidation`
- `invalidLuhnFailsValidation`
- `whitelistedCurrencyPassesValidation` (one case each for USD / EUR / GBP, or parameterized)
- `nonWhitelistedCurrencyFailsValidation` (JPY)
- `futureExpiryPassesValidation`
- `pastExpiryFailsValidation`

**Amount bounds are not tested here**: `amount >= 1` and `<= 1_000_000_000` are enforced by the OpenAPI schema layer and do not belong to `PaymentRequestValidator`.

### VERIFICATION

- `mvn test -Dtest=PaymentRequestValidatorTest`

### INVERSED INVARIANTS

- None directly.

---

## Slice 6 in detail

### SCOPE

**Files to CREATE**
- `src/main/java/com/example/gateway/service/idempotency/IdempotencyService.java`
- `src/main/java/com/example/gateway/service/idempotency/IdempotencyStore.java`
- `src/main/java/com/example/gateway/service/idempotency/InMemoryIdempotencyStore.java`
- `src/test/java/com/example/gateway/service/idempotency/IdempotencyServiceTest.java`

**Files to MODIFY**
- None

**DO NOT TOUCH**
- `src/main/java/com/checkout/payment/gateway/**`
- `src/main/java/com/example/gateway/domain/Payment.java`
- `src/main/java/com/example/gateway/domain/PaymentStatus.java`
- `src/main/java/com/example/gateway/domain/GatewayErrorCode.java`
- `src/main/java/com/example/gateway/repository/**`
- `src/main/java/com/example/gateway/routing/**`
- `src/main/java/com/example/gateway/processor/**`
- `src/main/java/com/example/gateway/service/command/**`
- `src/main/java/com/example/gateway/service/query/**`
- `src/main/java/com/example/gateway/service/validation/**`
- `src/main/resources/**`
- `pom.xml`
- `Makefile`

### TESTS

- `absentKeyIsAtomicallyMarkedPending`
- `pendingKeyThrowsConflict`
  - assert `gatewayErrorCode=IDEMPOTENCY_IN_PROGRESS`.
- `completedSameFingerprintReturnsStoredResponse`
- `completedDifferentFingerprintThrowsUnprocessable`
  - assert `gatewayErrorCode=IDEMPOTENCY_KEY_REUSED`.
- `fingerprintIgnoresCvv`
- `fingerprintChangesWithReferenceId`
- `fingerprintChangesWithCurrency`
- `cleanupRemovesExpiredPendingRecord`
- `fingerprintSignatureDoesNotAcceptCvv`
  - reflection: the `IdempotencyService.fingerprint` signature has no `cvv` parameter.

### VERIFICATION

- `mvn test -Dtest=IdempotencyServiceTest`

### INVERSED INVARIANTS

- **INV-2**, **INV-1** (the fingerprint excludes cvv).

---

## Slice 7 in detail

### SCOPE

**Files to CREATE**
- `src/main/java/com/example/gateway/service/command/PaymentCommandService.java`
- `src/test/java/com/example/gateway/service/command/PaymentCommandServiceTest.java`

**Files to MODIFY**
- None

**DO NOT TOUCH**
- `src/main/java/com/checkout/payment/gateway/**`
- `src/main/java/com/example/gateway/domain/**`
- `src/main/java/com/example/gateway/repository/**`
- `src/main/java/com/example/gateway/routing/**`
- `src/main/java/com/example/gateway/processor/**`
- `src/main/java/com/example/gateway/service/idempotency/**`
- `src/main/java/com/example/gateway/service/validation/**`
- `src/main/java/com/example/gateway/service/query/**`
- `src/main/resources/**`
- `pom.xml`
- `Makefile`

### TESTS

- `authorizesWhenProcessorReturnsAuthorized`
  - `Payment.status=AUTHORIZED`, response carries `authorizationCode`.
- `declinesWhenProcessorReturnsDeclined`
  - `Payment.status=DECLINED`, `gatewayErrorCode=null`, response has no `authorizationCode`.
- `validationFailureMarksCompletedRejectedAndDoesNotLeavePending`
  - mock a validator failure.
  - `Payment.status=REJECTED`, `gatewayErrorCode=INVALID_REQUEST`.
  - verify `IdempotencyService.markCompleted(REJECTED)` is called and no PENDING slot is left behind.
- `noRouteMarksCompletedRejected`
  - mock `RoutingEngine.select` to return `Optional.empty()`.
  - `Payment.status=REJECTED`, `gatewayErrorCode=INVALID_REQUEST`.
  - verify `markCompleted(REJECTED)` is called.
- `processorUnavailableMapsToUnknown`
  - mock `ProcessorInvoker` to return `ProcessorResult(status=UNKNOWN, gatewayErrorCode=PROCESSOR_UNAVAILABLE)`.
  - `Payment.status=UNKNOWN`, `gatewayErrorCode=PROCESSOR_UNAVAILABLE`.
  - verify `markCompleted(UNKNOWN response)` is called.
- `processorTimeoutMapsToUnknownAndStoresResponse`
  - `Payment.status=UNKNOWN`, `gatewayErrorCode=PROCESSOR_TIMEOUT`.
  - verify the UNKNOWN result is stored.
- `processorUncertainMapsToUnknownAndStoresResponse`
  - `Payment.status=UNKNOWN`, `gatewayErrorCode=PROCESSOR_UNCERTAIN`.
- `gatewayInternalErrorMapsToUnknownAndStoresResponse`
  - `Payment.status=UNKNOWN`, `gatewayErrorCode=GATEWAY_INTERNAL_ERROR`.
- `idempotencyCheckRunsBeforeValidation`
  - using Mockito `InOrder`, assert `IdempotencyService.checkAndMarkPending` runs before `PaymentRequestValidator.validate`.
- `validationSkippedWhenIdempotencyCompleted`
  - mock idempotency to return `COMPLETED`.
  - assert the stored response is returned and `PaymentRequestValidator.validate` is never called.

### VERIFICATION

- `mvn test -Dtest=PaymentCommandServiceTest`

### INVERSED INVARIANTS

- **INV-2**, **INV-3**, **INV-5**.

---

## Slice 8 in detail

### SCOPE

**Files to CREATE**
- `src/main/java/com/example/gateway/service/command/ProcessorInvoker.java`
- `src/test/java/com/example/gateway/service/command/ProcessorInvokerTest.java`

**Files to MODIFY**
- None

**DO NOT TOUCH**
- `src/main/java/com/checkout/payment/gateway/**`
- `src/main/java/com/example/gateway/domain/**`
- `src/main/java/com/example/gateway/repository/**`
- `src/main/java/com/example/gateway/routing/**`
- `src/main/java/com/example/gateway/processor/**`
- `src/main/java/com/example/gateway/service/idempotency/**`
- `src/main/java/com/example/gateway/service/validation/**`
- `src/main/java/com/example/gateway/service/query/**`
- `src/main/resources/**`
- `pom.xml`
- `Makefile`

### TESTS

- `normalResultPassesThroughUnchanged`
- `connectionExceptionMappedToProcessorUnavailable`
  - assert `ProcessorResult.status=UNKNOWN`, `gatewayErrorCode=PROCESSOR_UNAVAILABLE`, `retryable=true`.
- `timeoutExceptionMappedToProcessorTimeout`
  - assert `status=UNKNOWN`, `gatewayErrorCode=PROCESSOR_TIMEOUT`, `retryable=true`.
- `runtimeExceptionMappedToGatewayInternalError`
  - assert `status=UNKNOWN`, `gatewayErrorCode=GATEWAY_INTERNAL_ERROR`, `retryable=true`.

**Note**: the 5xx → `PROCESSOR_UNCERTAIN` mapping is already covered in Slice 3 (`BankSimulatorAdapter`) and does not belong to `ProcessorInvoker`; this slice does not test 5xx again.

### VERIFICATION

- `mvn test -Dtest=ProcessorInvokerTest`

### INVERSED INVARIANTS

- **INV-3**, **INV-5**.

---

## Slice 9 in detail

### SCOPE

**Files to CREATE**
- `src/main/java/com/example/gateway/service/query/PaymentQueryService.java`
- `src/test/java/com/example/gateway/service/query/PaymentQueryServiceTest.java`

**Files to MODIFY**
- `src/test/java/com/example/gateway/architecture/ArchitectureTest.java` (add the query isolation rule)

**DO NOT TOUCH**
- `src/main/java/com/checkout/payment/gateway/**`
- `src/main/java/com/example/gateway/domain/**`
- `src/main/java/com/example/gateway/repository/InMemoryPaymentRepository.java`
- `src/main/java/com/example/gateway/routing/**`
- `src/main/java/com/example/gateway/processor/**`
- `src/main/java/com/example/gateway/service/idempotency/**`
- `src/main/java/com/example/gateway/service/validation/**`
- `src/main/java/com/example/gateway/service/command/**`
- `src/main/resources/**`
- `pom.xml`
- `Makefile`

### TESTS

- `findByIdReturnsResponseWhenPresent`
- `findByIdThrowsPaymentNotFoundWhenMissing`
- `queryServiceMustNotDependOnProcessorIdempotencyOrRouting`
  - ArchUnit: `PaymentQueryService` does not reference `PaymentProcessor`, `IdempotencyService` or `RoutingEngine`.

**Slice 9 decisions (locked):**
- `findById(UUID)` returns `Payment` (domain), not `PaymentResponse`. `Payment -> PaymentResponse` is Slice 10's job (consistent with D2 from Slice 7).
- `PaymentNotFoundException` is nested inside `PaymentQueryService`. Promotion to top-level `com.example.gateway.exception.*` is deferred to Slice 10's TASK 4a.
- ArchUnit rule name: `queryServiceMustNotDependOnProcessorIdempotencyOrRouting` (declarative "must not" form).
- ArchUnit rules are declared as `@Test` methods against the shared `PROJECT_CLASSES` `ClassFileImporter` (established in Slice 2), NOT as `@ArchTest` fields. Deliberate: keeps `ArchitectureTest` independent of ArchUnit's JUnit engine class caching.
- Reverse verification (Charter 10.5): both Slice 2's `queryServiceMustNotCallPaymentRepositorySave` and Slice 9's `queryServiceMustNotDependOnProcessorIdempotencyOrRouting` were proven non-vacuous by temporarily injecting a violation (a `save()` call and a `RoutingEngine` field respectively), observing the expected `ArchitectureTest` failure, then restoring from a byte-identical backup (md5 `927b38d7...`). Suite green before and after.

**Key point**: now that this slice adds `PaymentQueryService`, the `queryServiceMustNotCallPaymentRepositorySave` rule declared in Slice 2 moves **from an empty candidate set to real verification**.

### VERIFICATION

- `mvn test -Dtest=PaymentQueryServiceTest,ArchitectureTest`

### INVERSED INVARIANTS

- None directly.

---

## Slice 10 in detail

### SCOPE

**Files to CREATE**
- `src/main/java/com/example/gateway/controller/PaymentController.java`
- `src/main/java/com/example/gateway/exception/GlobalExceptionHandler.java`
- `src/test/java/com/example/gateway/controller/PaymentControllerTest.java`

**Files to MODIFY**
- None

**DO NOT TOUCH**
- `src/main/java/com/checkout/payment/gateway/**`
- `src/main/java/com/example/gateway/domain/**`
- `src/main/java/com/example/gateway/repository/**`
- `src/main/java/com/example/gateway/routing/**`
- `src/main/java/com/example/gateway/processor/**`
- `src/main/java/com/example/gateway/service/**`
- `src/main/resources/**`
- `pom.xml`
- `Makefile`

### TESTS

**Success paths**:
- `postPaymentReturnsAuthorized`
  - 201, `status=AUTHORIZED`, `gatewayErrorCode=null`, `retryable=false`, `authorizationCode` is not blank, JSON contains no `cardNumber` / `cvv`.
- `postPaymentReturnsDeclined`
  - 201, `status=DECLINED`, `gatewayErrorCode=null`, `authorizationCode=null`.
- `postPaymentReturnsUnknown`
  - 5xx by code (500 / 502 / 503 / 504), `status=UNKNOWN`, `gatewayErrorCode` in {PROCESSOR_UNAVAILABLE, PROCESSOR_TIMEOUT, PROCESSOR_UNCERTAIN, GATEWAY_INTERNAL_ERROR}, `retryable=true`.
- `getPaymentReturnsExisting`
  - 200, returns the stored `PaymentResponse`.
- `getPaymentReturns404`
  - 404, ProblemDetails contains no PCI fields.

**Error paths**:

- `postPaymentReturns400InvalidRequest`
  - trigger: business validation fails.
  - assert: 400, `type=urn:gateway:error:invalid-request`, `title=Bad Request`, `gatewayErrorCode=INVALID_REQUEST`, `retryable=false`.
  - assert the JSON does **not contain** `cardNumber`, `cvv`, `error_message`, `stackTrace`, `detail` or `instance`.
  - Content-Type is `application/problem+json`.

- `postPaymentReturns409IdempotencyInProgress`
  - trigger: PENDING.
  - assert: 409, `type=urn:gateway:error:idempotency-in-progress`, `title=Conflict`, `gatewayErrorCode=IDEMPOTENCY_IN_PROGRESS`, `retryable=true`.
  - forbidden fields as above.

- `postPaymentReturns422IdempotencyKeyReused`
  - trigger: fingerprint mismatch.
  - assert: 422, `type=urn:gateway:error:idempotency-key-reused`, `title=Unprocessable Entity`, `gatewayErrorCode=IDEMPOTENCY_KEY_REUSED`, `retryable=false`.
  - forbidden fields as above.

- `postPaymentReturns503ProcessorUnavailable`
  - trigger: connection refused → `PROCESSOR_UNAVAILABLE`.
  - assert: 503, `type=urn:gateway:error:processor-unavailable`, `title=Service Unavailable`, `gatewayErrorCode=PROCESSOR_UNAVAILABLE`, `retryable=true`.
  - forbidden fields as above.

**Key boundaries**:
- The four error tests above are independent of each other.
- Success responses also contain no `cardNumber` / `cvv`.
- `authorizationCode` is present only for `AUTHORIZED`, and is non-null.

### VERIFICATION

- `mvn test -Dtest=PaymentControllerTest`

### INVERSED INVARIANTS

- **INV-1**, **INV-3**.

---

## Slice 11 in detail

### SCOPE

**Files to CREATE**
- `src/main/java/com/example/gateway/observability/PaymentLogView.java`
- `src/main/java/com/example/gateway/observability/ApiObservabilityAspect.java`
- `src/main/java/com/example/gateway/observability/PaymentMetrics.java`
- `src/main/resources/application.yml`
- `src/test/java/com/example/gateway/observability/PaymentLogViewTest.java`
- `src/test/java/com/example/gateway/observability/PaymentMetricsTest.java`
- `src/test/java/com/example/gateway/observability/ActuatorConfigTest.java`

**Files to MODIFY**
- None

**DO NOT TOUCH**
- `src/main/java/com/checkout/payment/gateway/**`
- `src/main/java/com/example/gateway/domain/**`
- `src/main/java/com/example/gateway/repository/**`
- `src/main/java/com/example/gateway/routing/**`
- `src/main/java/com/example/gateway/processor/**`
- `src/main/java/com/example/gateway/service/**`
- `src/main/java/com/example/gateway/controller/**`
- `pom.xml`
- `Makefile`

### TESTS

- `paymentLogViewConstructorDoesNotAcceptPaymentRequest`
- `paymentLogViewSerializesWithoutCardNumberOrCvv`
- `logOutputContainsNoCardNumberOrCvv`
- `recordsPaymentOutcomeWithStatusTag`
- `recordsIdempotencyEventsWithResultTag`
- `authorizationCodeNeverUsedAsMetricTag`
  - inspect every meter in the `MeterRegistry` and assert no tag key is `authorizationCode` or `cardNumberLastFour`.

### VERIFICATION

- `mvn test -Dtest=PaymentLogViewTest,PaymentMetricsTest,ActuatorConfigTest`

### INVERSED INVARIANTS

- **INV-1**.

---

## Slice 12 in detail

> **Post-project Note**: The AsciiDoc/PlantUML documentation infrastructure planned in this slice was later removed. The project ultimately adopted a "Run Lean" approach and consolidated all architectural diagrams into a single `README.md`. This slice is preserved here as evidence of the original Spec-Driven Development (SDD) plan.

### SCOPE

**Files to CREATE**
- `src/docs/asciidoc/index.adoc`
- `src/docs/asciidoc/diagrams/component-overview.puml`
- `src/docs/asciidoc/diagrams/sequence-authorize-success.puml`
- `src/docs/asciidoc/diagrams/sequence-authorize-declined.puml`
- `src/docs/asciidoc/diagrams/sequence-idempotency-replay.puml`
- `src/docs/asciidoc/diagrams/sequence-unknown-terminal.puml`
- `src/docs/asciidoc/diagrams/state-payment-status.puml`
- `src/docs/asciidoc/diagrams/component-error-mapping.puml`
- `src/docs/asciidoc/diagrams/component-pci-lifecycle.puml`
- `src/docs/asciidoc/diagrams/component-observability.puml`
- `README.md`

**Files to MODIFY**
- `README.md` (rewrite as a decision record if it already exists)
- Promote all nested exceptions (`IdempotencyService.IdempotencyConflictException`, `IdempotencyService.IdempotencyKeyReusedException`, `PaymentQueryService.PaymentNotFoundException`, and any base classes) to top-level `com.example.gateway.exception.*` classes. Update all throws and catches. This removes the exception->service package inversion documented in README's Phase 3 polish items.
- Update PROJECT_CHARTER.md §8.4 with the REJECTED-not-persisted sentence (from Slice 7 follow-up).
- Update PROJECT_CHARTER.md §5.3 to verify PROCESSOR_UNAVAILABLE maps to UNKNOWN (not REJECTED).
- Wire PaymentMetrics into PaymentCommandService: call `paymentMetrics.recordOutcome(status)` after each payment outcome is finalized (before markCompleted), and `paymentMetrics.recordIdempotencyEvent(result)` after each idempotency decision. Add one integration test in PaymentCommandServiceTest asserting the counter moves after a full AUTHORIZED flow.
- Add `@AutoConfigureObservability` to PaymentControllerTest if any future test asserts on the `/actuator/prometheus` scrape path. Test-only annotation needed because Spring Boot 3.3 disables observability export in `@SpringBootTest` by default.

**DO NOT TOUCH**
- Any file under `src/main/java` (exception: moving nested exceptions into `exception/`, with no logic change)
- Any file under `src/test/java` (exception: updating references to the moved exception types)
- `pom.xml`
- `Makefile`
- `docker-compose.yml`
- `imposters/**`

### TESTS

- **No unit test applies; verification is artifact presence plus structural check.**
- Justification per Charter 4.2: documentation has no executable behavior.
- Verify `grep -rn "com.example.gateway.service.*Exception" src/main/java/com/example/gateway/exception/` is empty after the promotion.
- Verify `mvn test` is green after promotion (do not hardcode a count — it changes with each slice).

### VERIFICATION

- `mvn -B prepare-package`
- `test -s target/docs/design.html`
- `test -s target/docs/api.html`
- `! grep -ER '<(img src|link href)="http|url\(http' target/docs/design.html`

### INVERSED INVARIANTS

- None.
```

---