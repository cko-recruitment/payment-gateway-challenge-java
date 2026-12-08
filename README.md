# Payment Gateway — Decision Record

Spring Boot 3.3 / Java 21 payment gateway for the Checkout.com payment-gateway challenge.
Contract-first: `src/main/resources/openapi/payment-gateway.yaml` is the single source of truth, and
`PaymentController` implements the generated `com.example.gateway.api.DefaultApi`.

- Design document: `target/docs/design.html` (AsciiDoc + PlantUML, self-contained).
- API reference: `target/docs/api.html` (Redoc, rendered straight from the YAML).
- Spec / plan / constitution: `SPEC.md`, `SLICES.md`, `PROJECT_CHARTER.md`.

## How to run

```bash
make build      # compile + generate contract
make test       # unit + web-slice + full-context tests (no simulator)
make verify     # full build: tests, jar, api.html, design.html
make e2e        # starts the bank simulator, then runs the @Tag("e2e") tests
make docker-up  # gateway + simulator
```

`mvn verify -Pcoverage-gate` is the Phase 3 DoD gate (bundle line coverage ≥ 80%); it is expected to
fail today because the generated `api.model` classes contain no logic to cover.

## Decisions worth arguing about

| # | Decision | Why |
|---|---|---|
| D1 | `PaymentCommandService` converts `PaymentRequest` → `ProcessorRequest` itself (`processorRequestOf`), not `ProcessorRequest.from` | `routing/` must not know a service-layer DTO; keeping the conversion at the service boundary preserves DIP and keeps `routing/` free of PCI-bearing inbound DTOs |
| D2 | `process()` returns the domain `Payment`, not `PaymentResponse` | `IdempotencyService` stores `Payment`; the transport mapping belongs to the controller. Otherwise the service depends on the wire format |
| D3 | REJECTED payments are **not** persisted; only the idempotency record holds them | REJECTED means the gateway refused before any processor call — it is not a "payment happened" event. `GET /payments/{id}` therefore returns 404 (SPEC §3.5) |
| D4 | UNKNOWN is terminal from the API point of view; no reconciliation | Documented exclusion (Charter §2). A retry needs a **new** idempotency key |
| D5 | No key in the request header ⇒ the controller generates a random one | The full write path (and the store's non-null contract) runs, without giving the caller idempotent protection (SPEC §2.1) |
| D6 | `processor` is the single package that may hold PAN/CVV; `domain`, `repository`, `observability` and metrics structurally cannot | INV-1 is enforced by types plus ArchUnit, not by regex redaction |
| D7 | ArchUnit rules are plain `@Test` methods against one shared `ClassFileImporter`, not `@ArchTest` fields | Keeps `ArchitectureTest` independent of ArchUnit's JUnit engine class caching |
| D8 | `@ControllerAdvice` is scoped to `com.example.gateway.controller` | A global `Exception` catch-all turned every unmapped path (and closed actuator endpoint) into 503; scoping restores Spring's own 404/405 semantics |
| D9 | Metrics are wired in `PaymentCommandService`, not in the controller | The service is the only place that knows the terminal outcome and the idempotency decision |

## Test strategy

`mvn test` runs everything except the simulator: unit tests (no Spring), `@WebMvcTest` for the whole
HTTP surface, one `@SpringBootTest` that proves the bean graph starts and the actuator surface is
exactly `health` + `prometheus` (with `@AutoConfigureObservability`, because Boot 3.3 disables
metrics export in tests by default), and ArchUnit rules for the PCI and read-path invariants.
`make e2e` is the only entry point that talks to the bank simulator.

## Phase 3 polish items (accepted tech debt, not blockers)

- **OpenAPI tags**：payment-gateway.yaml 的 operations 没有 `tags:`，导致生成的接口名是 `DefaultApi` 而不是 `PaymentsApi`。Phase 3 补 `tags: [Payments]` 后重命名。
- **ProblemDetails.type 404 URN**：枚举只有 4 个值，404 复用 `urn:gateway:error:invalid-request`。Phase 3 加第 5 个 URN `urn:gateway:error:payment-not-found`。
- **嵌套异常**：**Phase 3 (Slice 12)** 已全部提升为 `com.example.gateway.exception.*` 顶层（`IdempotencyException`、`IdempotencyConflictException`、`IdempotencyKeyReusedException`、`PaymentNotFoundException`），`exception/` 不再依赖 `service/`。**DONE。**
- **Spring Boot 骨架残留**：**DONE (Phase 3)** — Slice 10 删除了 `com.checkout.payment.gateway.**` 全部源码；本轮又移除了仓库根目录残留的 `.aider.chat.history.md`，并把 `application.properties` 合并进 `application.yml`（仅保留 `server.port`，删除两个冗余的 springdoc 默认开关）。`grep -rn 'com.checkout'` 在源码/配置/文档中已无命中。
- **GlobalExceptionHandler 兜底日志**：`@ExceptionHandler(Exception.class)` 兜底已收窄到 controller 包（D8），但它把任何意外异常映射为 503 `GATEWAY_INTERNAL_ERROR` 且**不记录**原始异常（避免意外记录 PCI 数据）。Phase 3 加一个专门的 gateway-side logging 路径（带 correlationId）。
- **@AutoConfigureObservability**：**DONE (Slice 11)** — `ActuatorConfigTest` 使用该 test-only 注解，因为 Spring Boot 3.3 默认在 `@SpringBootTest` 中关闭 metrics export；否则 Prometheus registry 不会被创建，`/actuator/prometheus` 永远是 404。
- **PaymentMetrics 接线**：**DONE (Slice 12)** — `PaymentCommandService` 在 `checkAndMarkPending` 之后记录 `payment.idempotency.events`（ABSENT / PENDING / COMPLETED / MISMATCH），在 `markCompleted` 之前记录 `payment.outcome`；由 `metricsCountersMoveOnAuthorizedFlow` 覆盖。
- **OWASP 扫描的本地执行策略**：`make verify-gate` 默认跳过 OWASP（`-Ddependency-check.skip=true`），因为无 `NVD_API_KEY` 时首次 NVD 数据同步会被限流 10-30 分钟。OWASP 通过 `make security` 独立触发，CI 环境应设置 `NVD_API_KEY` 后运行。`failBuildOnCVSS=7` 的配置未变。

