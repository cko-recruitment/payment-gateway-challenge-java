# Slices Plan (Phase 1)

> Package root is `com.example.gateway`, per PROJECT_CHARTER section 7.
> **Per-slice GATE**：每个 slice 的 GATE 是 `mvn test -Dtest=XxxTest`（或 `mvn test`），不是 `mvn verify`。`mvn verify -Pcoverage-gate` 是 Slice 12 完成后的最终 DoD 门禁。

## Cross-slice contract

- `BankSimulatorAdapter` returns `ProcessorResult` only. It never creates `Payment`, never touches `PaymentRepository`, never touches `IdempotencyService`.
- `RoutingEngine` returns `Optional<PaymentProcessor>`. Mapping empty to `INVALID_REQUEST` is `PaymentCommandService`'s responsibility.
- **`PROCESSOR_UNAVAILABLE` → `Payment.status=UNKNOWN` → HTTP `503` → `retryable=true` → `markCompleted(UNKNOWN)`.** 客户端需新 key 重试，同 key 返回首次 UNKNOWN。
- `PROCESSOR_TIMEOUT` / `PROCESSOR_UNCERTAIN` / `GATEWAY_INTERNAL_ERROR` → `Payment.status=UNKNOWN` → HTTP `503` → 同上。
- `INVALID_REQUEST` → `Payment.status=REJECTED` → HTTP `400` → `retryable=false` → `markCompleted(REJECTED)`。request 本身有问题，需商户修正。
- Both `REJECTED` and `UNKNOWN` are terminal domain statuses; the HTTP code split (`400` vs `503`) happens in `GlobalExceptionHandler`, not in domain.
- These mappings are asserted in Slice 7 (domain status) and Slice 10 (HTTP code). Any change to one must be reflected in the other.

---

## 切片总览

| # | 切片 | 关键测试 | 覆盖 INV |
|---|---|---|---|
| 1 | OpenAPI + Maven 插件链 + Makefile + 编译 | 契约生成成功；`make build` 通过 | — |
| 2 | domain 模型 + PaymentRepository + ArchUnit | domain 不含 PCI 字段；query service 不调用 save | INV-1 |
| 3 | PaymentProcessor 接口 + BankSimulatorAdapter（含映射表与 Math.toIntExact） | 奇数→AUTHORIZED、偶数→DECLINED、0→UNKNOWN/UNCERTAIN、连接拒绝→UNKNOWN/UNAVAILABLE | INV-3, INV-5 |
| 4 | RoutingEngine + 多 processor 路由 | 按 merchantAccount 选择；无可用 processor → Optional.empty() | INV-4 |
| 5 | PaymentRequestValidator + 业务规则测试 | Luhn、币种白名单、过期日期 | — |
| 6 | IdempotencyService + 指纹 + TTL 清扫 | PENDING→409、COMPLETED→返回首次、MISMATCH→422、指纹不含 cvv、不同 referenceId→不同指纹 | INV-2 |
| 7 | PaymentCommandService 核心编排 | 四态映射、幂等 check 先于业务校验、UNKNOWN 存储 | INV-2, INV-3, INV-5 |
| 8 | ProcessorInvoker + 异常映射 | 超时→UNKNOWN/TIMEOUT、内部异常→UNKNOWN/INTERNAL_ERROR、连接拒绝→UNKNOWN/UNAVAILABLE | INV-3, INV-5 |
| 9 | PaymentQueryService + 读路径隔离测试 | 读路径不依赖 processor / idempotency | — |
| 10 | Controller + @WebMvcTest | 状态码、Problem Details、响应无 PAN/CVV、UNKNOWN 语义、authorizationCode 仅 AUTHORIZED | INV-1 |
| 11 | AOP + PaymentLogView + PaymentMetrics + Actuator 收敛 | 日志不含 PAN/CVV、指标标签无 PAN 与 authorizationCode | INV-1 |
| 12 | AsciiDoc + PlantUML + README 决策记录 | 九张图渲染、design.html 自包含 | — |

---

## Slice 1 详细测试点

### SCOPE

**Files to CREATE**
- `src/main/resources/openapi/payment-gateway.yaml`
- `Makefile`

**Files to MODIFY**
- `pom.xml`
- `.gitignore`（新增 `target/` 条目）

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

## Slice 2 详细测试点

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
  - 反射断言 `Payment.class` 无字段名为 `cardNumber` 或 `cvv`。
- `domainAndServiceDoNotReferencePciTypes`
  - Rule A: classes under `..domain..` must NOT declare a field named `cardNumber` or `cvv`.
  - Rule B: classes under `..service..` must NOT declare a field named `cardNumber` or `cvv`.
  - Rule C: classes under `..domain..` must NOT reference `PaymentRequest`, `PaymentSource`, or any class declaring a `cardNumber` / `cvv` field.
  - Rule D (NOT a rule, explicitly documented as excluded): `..service..` MAY reference `PaymentRequest` — this is necessary to pass PAN/CVV through to `ProcessorRequest`. This is a deliberate design choice, not an oversight.
- `queryServiceMustNotCallPaymentRepositorySave`
  - ArchUnit 规则：`..service.query..` 中的类不得调用 `PaymentRepository.save`。
  - **规则在此声明；`PaymentQueryService` 在 Slice 9 才出现，因此本切片规则通过是因为候选集为空。Slice 9 新增该类后，此规则才真正生效。**

### VERIFICATION

- `mvn test -Dtest=ArchitectureTest,DomainModelTest`

### INVERSED INVARIANTS

- **INV-1**。

---

## Slice 3 详细测试点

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
  - `ProcessorResult.status=AUTHORIZED`，`gatewayErrorCode=null`，`retryable=false`，`authorizationCode` 非空。
- `declinesWhenCardNumberEndsWithEvenSuffix`
  - `ProcessorResult.status=DECLINED`，`gatewayErrorCode=null`，`retryable=false`。
- `unknownUncertainWhenBankReturns503ForZeroSuffix`
  - `ProcessorResult.status=UNKNOWN`，`gatewayErrorCode=PROCESSOR_UNCERTAIN`，`retryable=true`。
- `unknownUnavailableWhenConnectionRefused`
  - 模拟连接拒绝。
  - `ProcessorResult.status=UNKNOWN`，`gatewayErrorCode=PROCESSOR_UNAVAILABLE`，`retryable=true`。
- `unknownTimeoutWhenReadTimeout`
  - 模拟读超时。
  - `ProcessorResult.status=UNKNOWN`，`gatewayErrorCode=PROCESSOR_TIMEOUT`，`retryable=true`。
- `unknownUncertainWhenBankReturnsOther5xx`
  - 模拟非超时 5xx。
  - `ProcessorResult.status=UNKNOWN`，`gatewayErrorCode=PROCESSOR_UNCERTAIN`，`retryable=true`。
- `unknownUncertainWhenBankReturns4xx`
  - Simulate bank simulator returns HTTP 400 with body `{ "error_message": "..." }`
  - Assert `ProcessorResult.status = UNKNOWN`
  - Assert `gatewayErrorCode = PROCESSOR_UNCERTAIN`
  - Assert `retryable = true`
  - Assert `ProcessorResult` contains no `cardNumber` or `cvv`
- `processorResultDoesNotExposePciFields`
  - 反射断言 `ProcessorResult.class` 无 `cardNumber` / `cvv` 字段。

**注意**：`BankSimulatorAdapter` 内部使用 `Math.toIntExact(amount)` 转换，业务上限保证永不溢出。

### VERIFICATION

- `mvn test -Dtest=BankSimulatorAdapterTest`

### INVERSED INVARIANTS

- **INV-3**：bank 原始错误不泄露为 domain 错误码。
- **INV-5**：所有不确定/未接触下游的失败映射到 `UNKNOWN` + 具体 `gatewayErrorCode`。

---

## Slice 4 详细测试点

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
  - 注册一个 `merchantAccount="merchant-a"` 的 `PaymentProcessor`。
  - 断言 `RoutingEngine.select("merchant-a")` 返回 `Optional` 含该实例。
- `returnsEmptyOptionalForUnknownMerchantAccount`
  - 断言返回 `Optional.empty()`，不抛异常。
  - **不在此断言 `INVALID_REQUEST`**——那属于 `PaymentCommandService`。
- `routingEngineDoesNotReferenceGatewayErrorCodeOrPaymentStatus`
  - ArchUnit 或类路径检查：`RoutingEngine` 不依赖 `GatewayErrorCode` / `PaymentStatus`。

### VERIFICATION

- `mvn test -Dtest=RoutingEngineTest`

### INVERSED INVARIANTS

- **INV-4**。

---

## Slice 5 详细测试点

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
- `whitelistedCurrencyPassesValidation`（USD / EUR / GBP 各一条或参数化）
- `nonWhitelistedCurrencyFailsValidation`（JPY）
- `futureExpiryPassesValidation`
- `pastExpiryFailsValidation`

**金额边界不在此测试**：`amount >= 1` 和 `<= 1_000_000_000` 由 OpenAPI schema 层拦截，不属于 `PaymentRequestValidator`。

### VERIFICATION

- `mvn test -Dtest=PaymentRequestValidatorTest`

### INVERSED INVARIANTS

- None directly。

---

## Slice 6 详细测试点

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
  - 断言 `gatewayErrorCode=IDEMPOTENCY_IN_PROGRESS`。
- `completedSameFingerprintReturnsStoredResponse`
- `completedDifferentFingerprintThrowsUnprocessable`
  - 断言 `gatewayErrorCode=IDEMPOTENCY_KEY_REUSED`。
- `fingerprintIgnoresCvv`
- `fingerprintChangesWithReferenceId`
- `fingerprintChangesWithCurrency`
- `cleanupRemovesExpiredPendingRecord`
- `fingerprintSignatureDoesNotAcceptCvv`
  - 反射断言 `IdempotencyService.fingerprint` 签名不含 `cvv` 参数。

### VERIFICATION

- `mvn test -Dtest=IdempotencyServiceTest`

### INVERSED INVARIANTS

- **INV-2**、**INV-1**（指纹不含 cvv）。

---

## Slice 7 详细测试点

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
  - `Payment.status=AUTHORIZED`，response 含 `authorizationCode`。
- `declinesWhenProcessorReturnsDeclined`
  - `Payment.status=DECLINED`，`gatewayErrorCode=null`，response 无 `authorizationCode`。
- `validationFailureMarksCompletedRejectedAndDoesNotLeavePending`
  - mock validator 失败。
  - `Payment.status=REJECTED`，`gatewayErrorCode=INVALID_REQUEST`。
  - 验证 `IdempotencyService.markCompleted(REJECTED)` 被调用，无 PENDING 遗留。
- `noRouteMarksCompletedRejected`
  - mock `RoutingEngine.select` 返回 `Optional.empty()`。
  - `Payment.status=REJECTED`，`gatewayErrorCode=INVALID_REQUEST`。
  - 验证 `markCompleted(REJECTED)` 被调用。
- `processorUnavailableMapsToUnknown`
  - mock `ProcessorInvoker` 返回 `ProcessorResult(status=UNKNOWN, gatewayErrorCode=PROCESSOR_UNAVAILABLE)`。
  - `Payment.status=UNKNOWN`，`gatewayErrorCode=PROCESSOR_UNAVAILABLE`。
  - 验证 `markCompleted(UNKNOWN response)` 被调用。
- `processorTimeoutMapsToUnknownAndStoresResponse`
  - `Payment.status=UNKNOWN`，`gatewayErrorCode=PROCESSOR_TIMEOUT`。
  - 验证 UNKNOWN 被存储。
- `processorUncertainMapsToUnknownAndStoresResponse`
  - `Payment.status=UNKNOWN`，`gatewayErrorCode=PROCESSOR_UNCERTAIN`。
- `gatewayInternalErrorMapsToUnknownAndStoresResponse`
  - `Payment.status=UNKNOWN`，`gatewayErrorCode=GATEWAY_INTERNAL_ERROR`。
- `idempotencyCheckRunsBeforeValidation`
  - 使用 Mockito `InOrder`，断言 `IdempotencyService.checkAndMarkPending` 先于 `PaymentRequestValidator.validate`。
- `validationSkippedWhenIdempotencyCompleted`
  - mock idempotency 返回 `COMPLETED`。
  - 断言返回存储响应；`PaymentRequestValidator.validate` 从未被调用。

### VERIFICATION

- `mvn test -Dtest=PaymentCommandServiceTest`

### INVERSED INVARIANTS

- **INV-2**、**INV-3**、**INV-5**。

---

## Slice 8 详细测试点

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
  - 断言 `ProcessorResult.status=UNKNOWN`，`gatewayErrorCode=PROCESSOR_UNAVAILABLE`，`retryable=true`。
- `timeoutExceptionMappedToProcessorTimeout`
  - 断言 `status=UNKNOWN`，`gatewayErrorCode=PROCESSOR_TIMEOUT`，`retryable=true`。
- `runtimeExceptionMappedToGatewayInternalError`
  - 断言 `status=UNKNOWN`，`gatewayErrorCode=GATEWAY_INTERNAL_ERROR`，`retryable=true`。

**注意**：5xx → `PROCESSOR_UNCERTAIN` 的映射在 Slice 3（`BankSimulatorAdapter`）已经覆盖，不属于 `ProcessorInvoker`。此切片不再单独测试 5xx。

### VERIFICATION

- `mvn test -Dtest=ProcessorInvokerTest`

### INVERSED INVARIANTS

- **INV-3**、**INV-5**。

---

## Slice 9 详细测试点

### SCOPE

**Files to CREATE**
- `src/main/java/com/example/gateway/service/query/PaymentQueryService.java`
- `src/test/java/com/example/gateway/service/query/PaymentQueryServiceTest.java`

**Files to MODIFY**
- `src/test/java/com/example/gateway/architecture/ArchitectureTest.java`（补 query 隔离规则）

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
  - ArchUnit：`PaymentQueryService` 不引用 `PaymentProcessor`、`IdempotencyService`、`RoutingEngine`。

**Slice 9 decisions (locked):**
- `findById(UUID)` returns `Payment` (domain), not `PaymentResponse`. `Payment -> PaymentResponse` is Slice 10's job (consistent with D2 from Slice 7).
- `PaymentNotFoundException` is nested inside `PaymentQueryService`. Promotion to top-level `com.example.gateway.exception.*` is deferred to Slice 10's TASK 4a.
- ArchUnit rule name: `queryServiceMustNotDependOnProcessorIdempotencyOrRouting` (declarative "must not" form).
- ArchUnit rules are declared as `@Test` methods against the shared `PROJECT_CLASSES` `ClassFileImporter` (established in Slice 2), NOT as `@ArchTest` fields. Deliberate: keeps `ArchitectureTest` independent of ArchUnit's JUnit engine class caching.
- Reverse verification (Charter 10.5): both Slice 2's `queryServiceMustNotCallPaymentRepositorySave` and Slice 9's `queryServiceMustNotDependOnProcessorIdempotencyOrRouting` were proven non-vacuous by temporarily injecting a violation (a `save()` call and a `RoutingEngine` field respectively), observing the expected `ArchitectureTest` failure, then restoring from a byte-identical backup (md5 `927b38d7...`). Suite green before and after.

**关键**：本切片新增 `PaymentQueryService` 后，Slice 2 声明的 `queryServiceMustNotCallPaymentRepositorySave` 规则**从空集变为实质验证**。

### VERIFICATION

- `mvn test -Dtest=PaymentQueryServiceTest,ArchitectureTest`

### INVERSED INVARIANTS

- None directly。

---

## Slice 10 详细测试点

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

**成功路径**：
- `postPaymentReturnsAuthorized`
  - 201，`status=AUTHORIZED`，`gatewayErrorCode=null`，`retryable=false`，`authorizationCode` 非空，JSON 不含 `cardNumber` / `cvv`。
- `postPaymentReturnsDeclined`
  - 201，`status=DECLINED`，`gatewayErrorCode=null`，`authorizationCode=null`。
- `postPaymentReturnsUnknown`
  - 503，`status=UNKNOWN`，`gatewayErrorCode` ∈ {PROCESSOR_UNAVAILABLE, PROCESSOR_TIMEOUT, PROCESSOR_UNCERTAIN, GATEWAY_INTERNAL_ERROR}，`retryable=true`。
- `getPaymentReturnsExisting`
  - 200，返回已保存 `PaymentResponse`。
- `getPaymentReturns404`
  - 404，ProblemDetails 不含 PCI 字段。

**错误路径**：

- `postPaymentReturns400InvalidRequest`
  - 触发：业务校验失败。
  - 断言：400，`type=urn:gateway:error:invalid-request`，`title=Bad Request`，`gatewayErrorCode=INVALID_REQUEST`，`retryable=false`。
  - 断言 JSON **不包含** `cardNumber`、`cvv`、`error_message`、`stackTrace`、`detail`、`instance`。
  - Content-Type 为 `application/problem+json`。

- `postPaymentReturns409IdempotencyInProgress`
  - 触发：PENDING。
  - 断言：409，`type=urn:gateway:error:idempotency-in-progress`，`title=Conflict`，`gatewayErrorCode=IDEMPOTENCY_IN_PROGRESS`，`retryable=true`。
  - 禁止字段同上。

- `postPaymentReturns422IdempotencyKeyReused`
  - 触发：指纹不匹配。
  - 断言：422，`type=urn:gateway:error:idempotency-key-reused`，`title=Unprocessable Entity`，`gatewayErrorCode=IDEMPOTENCY_KEY_REUSED`，`retryable=false`。
  - 禁止字段同上。

- `postPaymentReturns503ProcessorUnavailable`
  - 触发：连接拒绝 → `PROCESSOR_UNAVAILABLE`。
  - 断言：503，`type=urn:gateway:error:processor-unavailable`，`title=Service Unavailable`，`gatewayErrorCode=PROCESSOR_UNAVAILABLE`，`retryable=true`。
  - 禁止字段同上。

**关键边界**：
- 上述四个错误测试各自独立。
- 所有成功响应也不含 `cardNumber` / `cvv`。
- `authorizationCode` 仅在 `AUTHORIZED` 且非 null。

### VERIFICATION

- `mvn test -Dtest=PaymentControllerTest`

### INVERSED INVARIANTS

- **INV-1**、**INV-3**。

---

## Slice 11 详细测试点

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
  - 检查 `MeterRegistry` 所有 meter，断言无标签 key 为 `authorizationCode` 或 `cardNumberLastFour`。

### VERIFICATION

- `mvn test -Dtest=PaymentLogViewTest,PaymentMetricsTest,ActuatorConfigTest`

### INVERSED INVARIANTS

- **INV-1**。

---

## Slice 12 详细测试点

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
- `README.md`（已存在则重写为决策记录）
- Promote all nested exceptions (`IdempotencyService.IdempotencyConflictException`, `IdempotencyService.IdempotencyKeyReusedException`, `PaymentQueryService.PaymentNotFoundException`, and any base classes) to top-level `com.example.gateway.exception.*` classes. Update all throws and catches. This removes the exception->service package inversion documented in README's Phase 3 polish items.
- Update PROJECT_CHARTER.md §8.4 with the REJECTED-not-persisted sentence (from Slice 7 follow-up).
- Update PROJECT_CHARTER.md §5.3 to verify PROCESSOR_UNAVAILABLE maps to UNKNOWN (not REJECTED).
- Wire PaymentMetrics into PaymentCommandService: call `paymentMetrics.recordOutcome(status)` after each payment outcome is finalized (before markCompleted), and `paymentMetrics.recordIdempotencyEvent(result)` after each idempotency decision. Add one integration test in PaymentCommandServiceTest asserting the counter moves after a full AUTHORIZED flow.
- Add `@AutoConfigureObservability` to PaymentControllerTest if any future test asserts on the `/actuator/prometheus` scrape path. Test-only annotation needed because Spring Boot 3.3 disables observability export in `@SpringBootTest` by default.

**DO NOT TOUCH**
- Any file under `src/main/java`（例外：仅限嵌套异常提升到 `exception/` 的移动，不改任何逻辑）
- Any file under `src/test/java`（例外：仅限更新被移动异常的引用类型）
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

- None。
```

---