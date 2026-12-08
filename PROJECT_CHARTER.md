```markdown
# PROJECT CHARTER — Payment Gateway Challenge

> 本文件是项目的“宪法”。任何新会话、任何 Agent 的第一个动作是读完本文件。
> 本文件不包含实现代码。实现由后续 Spec 与 TDD 切片产出。
> 需求来源：REQUIREMENTS.md（外部约束与原始链接）。

---

## 1. Context & Scope

构建 Spring Boot 支付网关，对接本地 bank simulator（`http://localhost:8080/payments`）。

**范围内**：发起支付（AUTHORIZED / DECLINED / REJECTED / UNKNOWN 四态）、查询、幂等、多 processor 路由、统一错误语义、可观测性、三层测试、构建期文档。

**不在范围内**：capture、refund、void、partial authorization、真实 vault tokenization、数据库、K8s、自动对账、熔断、商家级限额校验。

---

## 2. Assumptions & Deliberate Exclusions

以下事项是**有意识不做**的，不是遗漏。面试时应主动说明“我知道它存在，我判断在这个规模下不值得做，生产环境会这样补”。

| 未做事项 | 原因 | 生产化路径 |
|---|---|---|
| **自动对账（Reconciliation）** | 挑战无对账数据源，实现假 recon 是 over engineering。UNKNOWN 作为终态暴露给商户已足够表达“不确定”语义。 | 接入真实对账文件 / 下游查询 API，异步推进 UNKNOWN → 终态。 |
| **Circuit Breaker** | 单实例 + 本地 simulator，熔断收益远小于引入的配置复杂度。异常捕获与错误映射已足够。 | 引入 resilience4j，按 processor 维度配置阈值；熔断打开时返回 `PROCESSOR_UNAVAILABLE`。 |
| **持久化数据库** | 挑战规模不需要。`ConcurrentHashMap` 足以证明领域逻辑正确性。 | Postgres + 幂等表唯一约束 + 状态机乐观锁。 |
| **真实 Tokenization Vault** | Simulator 要求直传 PAN。 | 前置 vault：Gateway 只收 token，出站时由 vault 换 PAN。 |
| **`char[]` 清零 CVV** | 会让 DTO / 序列化逻辑复杂化，稀释核心逻辑可读性。 | 用 `char[]` 接收 CVV，调用后清零；或依赖 vault 从根本上避免。 |
| **多币种转换 / FX** | 挑战只要求单一 amount + currency。 | 独立 FX 服务；Gateway 只负责授权。 |
| **分布式幂等存储** | 单实例内存足够。 | Redis / Postgres 幂等表；键与支付记录同事务写入。 |
| **商家级限额校验** | 需要额外配置实体与运维接口，超出授权语义本身。 | 独立 limit service 前置在 Gateway 之前。 |
| **多操作框架（refund / capture / void）预建** | 只有一种操作时抽 `OperationHandler` 是 over engineering（详见 8.8）。 | 新增操作时新增独立 CommandService，共享底层基础设施。 |
| **Kubernetes / Helm** | 挑战规模不需要。 | EKS + HPA + PDB；健康端点已就绪。 |

---

## 3. Non-Negotiable Invariants

以下五条是不可协商的正确性边界。每条必须有代码结构或测试的显式保护，不允许靠“记得”。

### INV-1 — PCI 数据的最小暴露面
- `Payment`、`PaymentResponse`、日志行、指标标签中**物理上不存在** `cardNumber` 和 `cvv` 字段。
- 完整 PAN 与 CVV 允许出现的**唯一位置**：`processor` 包内调用 bank simulator 的授权请求。
- 完整 PAN 还允许用于派生 `cardNumberLastFour`；派生后 PAN 不得流向其他路径。
- 幂等指纹不得包含 `cvv`，也不得包含完整 `cardNumber`。
- 约束通过类型结构（`Payment` 无 PAN 字段、`PaymentLogView` 白名单、`fingerprint()` 签名无 `cvv`）保证，不通过正则脱敏。

### INV-2 — 幂等的原子性与状态可见性
- 同一 `Idempotency-Key` + 同一业务指纹，**有且仅有一次**下游扣款。
- `PENDING` 必须返回 `409 Conflict`，**绝不透传**到下游 processor。
- `COMPLETED` + 指纹匹配 → 返回首次结果，不重新执行。
- `COMPLETED` + 指纹不匹配 → 返回 `422`，不静默返回首次结果。
- `PENDING` 记录必须有 TTL 与清扫机制。

### INV-3 — 错误语义的隔离
- processor / bank 的原始错误码**不得**出现在 API 响应中。
- 客户端只看到 Gateway 的 `gatewayErrorCode` 与 `retryable`。
- 错误映射发生在 **processor adapter 内部**；核心 service 不感知下游错误码。
- 核心 service 中**不得出现**具体 processor 名称的字符串比较或 switch。

### INV-4 — 可扩展性的零核心改动
- 新增 processor / bank 只允许：① 新增 `PaymentProcessor` 实现；② 在 adapter 内提供错误码映射表；③ 在配置中注册 routing key。
- `PaymentCommandService`、`PaymentQueryService`、Controller、幂等逻辑、持久化模型、错误响应结构在变更中**零改动**。
- 新增支付操作（refund / capture / void）的扩展路径见 8.8：**同样要求 `PaymentCommandService` 与 `PaymentQueryService` 零改动**，通过新增独立 CommandService 实现。

### INV-5 — UNKNOWN 的不可重入性
- 当 processor 调用出现**不确定下游是否处理**的故障（超时、5xx、网关错误、Gateway 内部异常）时，状态设为 `UNKNOWN`，并作为幂等记录的一部分**永久存储**。
- `UNKNOWN` 是**从 API 视角的终态**。本挑战不实现自动对账推进。
- `UNKNOWN` 期间，同一幂等键重试**只返回存储的 UNKNOWN**，不调用下游。客户端若需重新发起，必须使用**新的幂等键**并自行承担重复风险。
- 只有**确定下游未接触**的失败（连接拒绝、明确的 4xx 业务错误）才允许幂等键重试并重新调用。

---

## 4. Technology & Build Constraints

- Java 21，Spring Boot 3.x，**Maven 是唯一的项目构建与打包工具**。
- Contract-First：`src/main/resources/openapi/payment-gateway.yaml` 是唯一真相源；`openapi-generator-maven-plugin` 绑定 `generate-sources`，`interfaceOnly=true`；Controller 实现生成接口，**生成代码永不手改**。
- 依赖白名单：`spring-boot-starter-web`、`spring-boot-starter-actuator`、`micrometer-registry-prometheus`、`springdoc-openapi`、`spring-boot-starter-validation`、`spring-boot-starter-aop`（Slice 11 的 controller 计时切面，经人工批准加入）、`httpclient5`（Added for connection pooling in RestTemplate, approved during P1）、测试栈。
- **不引入** JPA、H2、Postgres、Redis、K8s 客户端、resilience4j。
- 不给 getter / DTO 写无意义测试。

### 4.1 Coding Standards（可读性与注释）

- **每个 public 类必须有 Javadoc**：说明职责、边界、以及与哪条 INV 相关（尤其是 service 与 adapter）。
- **复杂逻辑必须写“为什么”的注释**，而不是“做什么”的注释。重点注释：
  - 幂等 check + markPending 的原子性窗口；
  - 业务校验为什么在幂等之后（指纹完整性与并发语义）；
  - 哪些异常映射为 UNKNOWN 而非 REJECTED（下游可能已处理）；
  - 指纹字段为何排除 cvv 与完整 PAN。
- **PCI 相关代码必须有安全标记注释**：在 PAN / CVV 唯一允许出现的位置标注 `// PCI-BOUNDARY: the only place where raw PAN/CVV may exist`；在禁止出现的位置（domain、repository、log、response）标注 `// PCI-FORBIDDEN: must not reference cardNumber or cvv`。
- **命名表达意图**：`PaymentCommandService` 优于 `PaymentServiceImpl`；`ProcessorInvoker` 优于 `Helper`。方法名描述结果而非实现。
- **禁止无意义注释**：getter/setter、字段声明、显而易见的赋值不需要注释。注释的价值在于**解释判断**，不在于复述代码。
- **构造器/方法参数不超过 4 个**：超过时引入参数对象（如 `ProcessorRequest`），避免位置参数错误与可读性下降。

### 4.2 Test Standards（覆盖率与分支要求）

| 层 | 覆盖要求 | 明确禁止 |
|---|---|---|
| **UT** | 核心 service（`PaymentCommandService`、`IdempotencyService`、`PaymentRequestValidator`、`ProcessorInvoker`）**line coverage ≥ 90%**；bundle ≥ 80%；每个 public 方法至少有 1 正向 + 1 反向 | **不连接 bank simulator**，不启 Spring 上下文；全部依赖通过 mock 注入 |
| **IT** | `@WebMvcTest` 覆盖所有 HTTP 状态码路径（200 / 201 / 400 / 404 / 409 / 422 / 500 / 502 / 503 / 504）；`@SpringBootTest` 覆盖写路径编排（mock processor） | **不连接 bank simulator**；用 `@MockBean` 或 `@TestConfiguration` 替换 `PaymentProcessor` |
| **E2E** | 每条主路径一条（奇数 / 偶数 / 0 / 缺字段 / 连接失败）+ 幂等重试一条 | **只有这一层允许连 simulator**；通过 `@Tag("e2e")` 隔离；默认 `mvn verify` 不执行 |

**UT 必须覆盖的边界与 error 分支清单**（切片的测试点从这里取）：

- **状态映射**：AUTHORIZED / DECLINED / REJECTED / UNKNOWN 四条路径各至少 1 正向。
- **幂等**：ABSENT（新建） / PENDING（409） / COMPLETED 同指纹（返回首次） / COMPLETED 不同指纹（422）四种情况。
- **指纹**：不同 cvv → 相同指纹；不同 last4 → 不同指纹；不同 amount → 不同指纹；不同 referenceId → 不同指纹；不同 currency → 不同指纹。
- **金额边界**：`amount = 0` → 400 INVALID_REQUEST；`amount = -1` → 400；`amount = 1_000_000_001`（超业务上限）→ 400；`amount = 1_000_000_000`（恰上限）→ 通过；`amount = 1`（最小合法值）→ 通过。
- **Validator**：每个业务规则的正向 + 至少一个反向（Luhn 失败、币种不在白名单、过期日期）。
- **ProcessorInvoker**：正常响应 / 连接拒绝 / 超时 / 5xx / 内部异常 —— 每种都断言正确的 `GatewayErrorCode` 与映射状态。
- **Controller**：每个 HTTP 状态码路径至少 1 条；断言响应 JSON 不含 `cardNumber` 与 `cvv`。

**构建流程与 E2E 的分工**：
- `mvn verify`（即 `make verify`）：只跑 UT + IT，**不连接 simulator**，全绿即产出 jar 与两个 HTML 文档。
- `make e2e`：先 `docker compose up`，再 `mvn verify -Pe2e`，只跑 `@Tag("e2e")` 的测试。

### 4.3 Build Gate（`mvn verify` 必须依次通过）

契约生成 → UT → IT → JaCoCo（bundle LINE ≥ 80%，core service ≥ 90%）→ OWASP CVSS ≥ 7 阻断 → `target/docs/api.html` → `target/docs/design.html`。
> `mvn verify` 在 Phase 2 期间只跑 UT/IT、契约生成、api.html、asciidoctor（无源时静默）。JaCoCo 80% 和 OWASP 通过 `-Pcoverage-gate` profile 触发，是 Phase 3 的 DoD 门禁。

---

## 5. External Contracts

### 5.1 Bank Simulator（事实来源：`imposters/bank_simulator.ejs`）

| 条件 | 模拟器响应 | Gateway 映射 | 确定性 |
|---|---|---|---|
| 卡号尾数奇数 | `200 { authorized: true, authorization_code: <uuid> }` | `AUTHORIZED` | 确定 |
| 卡号尾数偶数 | `200 { authorized: false, authorization_code: "" }` | `DECLINED` | 确定 |
| 卡号尾数 0 | `503 {}` | **`UNKNOWN`**（`PROCESSOR_UNCERTAIN`, retryable=true） | 不确定 |
| bank simulator 返回 400（说明 gateway outbound 请求本身有 bug，或 simulator 端契约问题） | 下游契约问题 | `UNKNOWN`（`PROCESSOR_UNCERTAIN`, retryable=true） | 不确定 |
| 连接拒绝 / DNS 失败 | 无响应 | `UNKNOWN`（`PROCESSOR_UNAVAILABLE`, retryable=true） | 确定未接触 |
| 超时（例如 5s） | 无响应 | **`UNKNOWN`**（`PROCESSOR_TIMEOUT`, retryable=true） | 不确定 |
| 网关内部异常 | — | **`UNKNOWN`**（`GATEWAY_INTERNAL_ERROR`, retryable=true） | 不确定 |

请求体：`{ card_number, expiry_date, currency, amount, cvv }`。

### 5.2 Gateway API

**`POST /payments`**

Header：`Idempotency-Key`（可选，但实现完整语义）。

Body 使用 `source` 对象隔离 PCI：

```yaml
PaymentRequest:
  type: object
  required: [merchantAccount, amount, currency, source]
  properties:
    referenceId:
      type: string
      maxLength: 64
      description: Merchant-side business reference. Required for dedup clarity; different referenceId means a different business operation even with the same last4.
    merchantAccount:
      type: string
      description: Acquiring account identifier, used for routing.
    amount:
      type: integer
      format: int64
      minimum: 1
      maximum: 1000000000
      description: >
        Amount in the minor currency unit of `currency`
        (e.g. USD cents, JPY yen, KWD fils).
        The upper bound is a business limit, not a type limit.
    currency:
      type: string
      pattern: '^[A-Z]{3}$'
      description: ISO 4217 currency code.
    source:
      type: object
      required: [type, cardNumber, cvv, expiryMonth, expiryYear]
      properties:
        type:
          type: string
          enum: [card]
        cardNumber:
          type: string
          pattern: '^[0-9]{14,19}$'
          description: PCI-restricted. Visible only to the processor adapter.
        cvv:
          type: string
          pattern: '^[0-9]{3,4}$'
          description: PCI-restricted. Used only in the processor adapter and never persisted.
        expiryMonth:
          type: integer
          minimum: 1
          maximum: 12
        expiryYear:
          type: integer
          minimum: 2000
          maximum: 2099
```

Response `201`：

```yaml
PaymentResponse:
  type: object
  properties:
    id:
      type: string
      format: uuid
    status:
      type: string
      enum: [AUTHORIZED, DECLINED, REJECTED, UNKNOWN]
    gatewayErrorCode:
      type: string
      nullable: true
      description: Present only when status is REJECTED or UNKNOWN.
    retryable:
      type: boolean
    cardNumberLastFour:
      type: string
    expiryMonth:
      type: integer
    expiryYear:
      type: integer
    currency:
      type: string
    amount:
      type: integer
      format: int64
    referenceId:
      type: string
      nullable: true
    merchantAccount:
      type: string
    authorizationCode:
      type: string
      nullable: true
      description: >
        Present only when status is AUTHORIZED.
        This is the acquirer's authorization reference, used by the merchant for
        capture / refund / dispute handling. It is NOT PCI data (not PAN, not CVV).
        It must not be used as a metric tag or a log correlation key.
    createdAt:
      type: string
      format: date-time
```

Response `400` / `404` / `409` / `422` / `500` / `502` / `503` / `504` 全部使用 **RFC 7807 Problem Details**，包含 `gatewayErrorCode` 与 `retryable`。

**Response schema 中不存在 `cardNumber` 与 `cvv`。**

**`GET /payments/{id}`**

- `200` 返回 `PaymentResponse`；`404` 返回 Problem Details。同样不暴露 PCI 字段。

### 5.3 对外错误码

| Code | retryable | 触发条件 | 对应 status |
|---|---|---|---|
| `INVALID_REQUEST` | false | 格式或业务校验失败 / 无可用路由 | REJECTED |
| `CARD_DECLINED` | false | 银行明确拒绝 | DECLINED |
| `INSUFFICIENT_FUNDS` | false | 银行明确拒绝（资金不足） | DECLINED |
| `PROCESSOR_UNAVAILABLE` | true | 连接拒绝 / DNS 失败（确定未接触） | UNKNOWN |
| `PROCESSOR_TIMEOUT` | true | 请求超时（不确定下游是否已处理） | UNKNOWN |
| `PROCESSOR_UNCERTAIN` | true | 5xx / 网关错误（不确定下游是否已处理） | UNKNOWN |
| `GATEWAY_INTERNAL_ERROR` | true | Gateway 内部异常导致状态不确定 | UNKNOWN |
| `IDEMPOTENCY_IN_PROGRESS` | true | PENDING | 409 |
| `IDEMPOTENCY_KEY_REUSED` | false | 指纹不匹配 | 422 |
| `PAYMENT_NOT_FOUND` | false | 查询 404 | 404 |

原始 processor 错误码只存在于 adapter 内部的映射表。

---

## 6. Payment Status State Machine

```text
                 ┌─────────────┐
                 │  CREATED    │
                 └──────┬──────┘
       ┌────────────────┼────────────────┬────────────────┐
       ▼                ▼                ▼                ▼
┌────────────┐   ┌────────────┐   ┌────────────┐   ┌────────────┐
│ AUTHORIZED │   │  DECLINED  │   │  REJECTED  │   │  UNKNOWN   │
└────────────┘   └────────────┘   └────────────┘   └────────────┘
     (终态)           (终态)           (终态)       (API 视角终态)
```

**状态规则**：
- 四态均为终态，本挑战不做自动推进。
- `UNKNOWN` 表达“Gateway 无法确定下游是否处理了交易”，需要商户自行决定后续动作。
- `UNKNOWN` 被写入幂等记录；同一 key 重试返回存储的 UNKNOWN，不触发新调用（INV-5）。

---

## 7. Module Layout

```text
com.example.gateway
├── api/             # OpenAPI 生成（不手改）
├── controller/      # 实现生成接口，仅协议转换 + 委托 service
├── service/
│   ├── command/     # PaymentCommandService（写路径）
│   ├── query/       # PaymentQueryService（读路径）
│   ├── idempotency/ # IdempotencyService
│   └── validation/  # PaymentRequestValidator（业务规则）
├── domain/          # Payment, PaymentStatus, GatewayErrorCode, IdempotencyRecord
├── routing/         # RoutingEngine, PaymentProcessor 接口, ProcessorRequest/Result
├── processor/       # 各 processor adapter（PCI 字段合法存在的唯一边界）
├── repository/      # PaymentRepository（单一接口，内存实现）
├── observability/   # ApiObservabilityAspect, PaymentLogView, PaymentMetrics
└── exception/       # GlobalExceptionHandler (RFC 7807)
```

**架构约束**（用 ArchUnit 强制）：
- `domain` 与 `service` 不得依赖 `processor` 包的具体实现，只依赖 `routing.PaymentProcessor` 接口。
- `processor` 是 PAN / CVV 合法存在的唯一区域。
- `..domain..` 与 `..service..` 不得引用含 `cardNumber` / `cvv` 字段的类型。
- `PaymentQueryService` 不得调用 `PaymentRepository.save()`。

---

## 8. Service Design

### 8.1 Service 清单与职责

| Service | 层 | 单一职责 | 依赖（接口） |
|---|---|---|---|
| `PaymentController` | controller | 协议转换，委托 command / query | `PaymentCommandService`, `PaymentQueryService` |
| `PaymentCommandService` | service.command | 编排 authorize 写路径：幂等 → 校验 → 路由 → 调用 → 状态映射 → 持久化 | `IdempotencyService`, `PaymentRequestValidator`, `RoutingEngine`, `ProcessorInvoker`, `PaymentRepository` |
| `PaymentQueryService` | service.query | 按 id 查询，不存在抛 404 | `PaymentRepository` |
| `IdempotencyService` | service.idempotency | 指纹计算、check / markPending / markCompleted、TTL 清扫 | `IdempotencyStore` |
| `PaymentRequestValidator` | service.validation | OpenAPI 之外的业务规则校验 | 无（纯函数） |
| `RoutingEngine` | routing | 按 `merchantAccount` 选择 processor | `Map<String, PaymentProcessor>`（Spring 注入） |
| `ProcessorInvoker` | service.command（封装） | 调用 processor，捕获异常，映射为 `ProcessorResult` | `PaymentProcessor` |

### 8.2 依赖图

```text
PaymentController
├── PaymentCommandService
│   ├── IdempotencyService ──→ IdempotencyStore
│   ├── PaymentRequestValidator
│   ├── RoutingEngine ──→ PaymentProcessor (interface)
│   ├── ProcessorInvoker ──→ PaymentProcessor (interface)
│   └── PaymentRepository
│
└── PaymentQueryService
    └── PaymentRepository
```

### 8.3 Repository 设计说明

**只有一个 `PaymentRepository` 接口**，含 `save` 与 `findById`。理由：

- 读写路径的隔离价值在 **service 层**（`PaymentCommandService` vs `PaymentQueryService`），而不是 repository 层。
- 无并发写入锁需求，拆分 `PaymentWriteRepository` + `PaymentQueryRepository` 是过度设计（违反 Run Lean）。
- 防止 query service 误用 `save` 通过 **ArchUnit 静态规则** 强制。

```java
public interface PaymentRepository {
    Payment save(Payment payment);
    Optional<Payment> findById(UUID id);
}
```

### 8.4 写路径编排顺序（关键：validation vs idempotency）

**顺序结论**：**格式校验 → 指纹计算 → 幂等 check（含 markPending）→ 业务校验 → processor 调用**。

| 步骤 | 动作 | 位置 | 为什么在这个位置 |
|---|---|---|---|
| 1 | OpenAPI 格式校验（`@Valid`） | Controller 入口 | 字段缺失/格式错误时指纹无法计算，必须最先拦截 |
| 2 | 指纹计算 | `IdempotencyService` | 依赖第 1 步后的合法字段（amount、currency、lastFour、expiry） |
| 3 | 幂等 check + 原子 markPending | `IdempotencyService` | **必须在业务校验之前**，否则并发相同请求会同时通过校验、同时调下游 |
| 4 | 业务校验（Luhn、币种白名单、过期日期） | `PaymentRequestValidator` | 在 markPending 之后：① 校验失败的结果需要被幂等缓存；② 防并发已由第 3 步保证 |
| 5 | 路由 + processor 调用 | `RoutingEngine` + `ProcessorInvoker` | 业务校验通过后才允许调用下游 |
| 6 | 状态映射 + 持久化 + markCompleted | `PaymentCommandService` | 结果写入幂等记录，供后续重试返回 |

**关键点**：
- **业务校验不在幂等之前**。如果先业务校验再幂等，同一 key + 同一无效请求重试时会重复校验，且幂等表没有指纹记录，无法检测 key 被复用于不同请求。业务校验失败的结果必须被幂等缓存（`markCompleted(REJECTED)`），这是“同一 key 的语义完整性”要求。
- **幂等 check 必须原子地包含 markPending**（`putIfAbsent`），否则两个并发相同请求会同时看到 ABSENT 并同时执行。
- **业务校验失败立即 `markCompleted(REJECTED)`**，不经过 PENDING，避免无效请求卡住幂等表。
- **RoutingEngine 找不到可用 processor** 视为 `INVALID_REQUEST`，同样走 `markCompleted(REJECTED)`。

完整流程：

```text
1. Controller @Valid → 失败则 400 INVALID_REQUEST（不进入 command service）
2. fingerprint = IdempotencyService.compute(request)   // 显式跳过 cvv 和完整 PAN
3. idemResult = IdempotencyService.checkAndMarkPending(key, fingerprint)   // 原子
     PENDING    → throw ConflictException(IDEMPOTENCY_IN_PROGRESS)
     MISMATCH   → throw UnprocessableException(IDEMPOTENCY_KEY_REUSED)
     COMPLETED  → return idemResult.storedResponse          // UNKNOWN 也在此返回
     ABSENT     → 已原子 markPending，继续
4. PaymentRequestValidator.validate(request)
     失败 → IdempotencyService.markCompleted(key, fingerprint, REJECTED response)
          → return REJECTED response
5. processor = RoutingEngine.select(request.merchantAccount)
     无可用 processor → markCompleted(REJECTED, INVALID_REQUEST) → return
     Note（步骤 4、5 共同适用）：REJECTED 路径不持久化 Payment：只写入幂等记录，不调用 PaymentRepository.save。详见 SPEC §3.5。
6. processorResult = ProcessorInvoker.invoke(processor, request)
     成功 / 明确拒绝  → AUTHORIZED / DECLINED
     连接拒绝        → UNKNOWN (PROCESSOR_UNAVAILABLE)
     超时 / 5xx      → UNKNOWN (PROCESSOR_TIMEOUT / PROCESSOR_UNCERTAIN)
     内部异常        → UNKNOWN (GATEWAY_INTERNAL_ERROR)
7. payment = toPayment(processorResult, request)          // 丢弃 PAN / CVV
8. PaymentRepository.save(payment)
9. response = toResponse(payment)
10. IdempotencyService.markCompleted(key, fingerprint, response)   // UNKNOWN 也存储
11. return response
```

PaymentCommandService.process() 返回 `Payment`（domain），不是 `PaymentResponse`：`Payment -> PaymentResponse` 的映射属于 Controller 层（SPEC §7，决策 D2）。幂等记录保存的是 `Payment`，service 不感知传输 DTO。

### 8.5 读路径

`PaymentQueryService.findById(id)` → `PaymentRepository.findById(id)` → 命中返回 `PaymentResponse`，未命中抛 `PaymentNotFoundException`。读路径**不依赖** processor、幂等、validator。

### 8.6 幂等指纹定义

指纹是幂等语义的**校验维度**，用于检测同一 `Idempotency-Key` 是否被复用于不同业务请求。它在 `markPending` 之前计算，与 `Idempotency-Key` 一起写入幂等记录。

**字段清单**：

| 字段 | 参与 | 理由 |
|---|---|---|
| `referenceId` | ✓ | 商户业务标识；变了就是不同请求 |
| `merchantAccount` | ✓ | 路由身份；变了就是不同收单方 |
| `amount` | ✓ | 交易金额（与 currency 成对，构成完整业务含义） |
| `currency` | ✓ | 交易币种 |
| `source.type` | ✓ | 支付方式类型（未来可能是 card / bank_account / wallet） |
| `source.cardNumberLastFour` | ✓ | 卡身份的部分标识 |
| `source.expiryMonth` | ✓ | 卡有效期 |
| `source.expiryYear` | ✓ | 卡有效期 |
| `source.cardNumber`（完整） | ✗ | PCI 禁止；last4 + expiry 足够 |
| `source.cvv` | ✗ | PCI SAD，零参与 |
| `idempotencyKey` | ✗ | 指纹的意义就是验证 key 是否被复用；包含 key 会让指纹永远匹配 |
| 时间戳 / 请求 ID | ✗ | 每次不同，破坏重试时的指纹一致性 |

**计算规范**：
- 算法：`SHA-256` over canonical string。
- 字段顺序固定（按上表从上到下）。
- 分隔符固定为 `|`。
- 每个字段值做 `trim`；`currency` 统一转大写；`amount` 用 `Long.toString(amount)`（不补零、不加分隔符）。
- 缺失的可选字段（如 `referenceId`）用空字符串占位，保持位置稳定。

**为什么不引入 PAN 哈希来区分「last4 相同但卡不同」的极端情况**：
- 两笔不同卡但 last4 + expiry 相同的请求理论上可能碰撞。正确做法是**明确商户责任**：不同订单必须提供不同 `referenceId`。`referenceId` 是业务唯一标识，有它在，碰撞在实践中不可达。
- 引入 PAN 的 HMAC 摘要需要额外的密钥管理，且把 PAN 的派生值引入了持久化路径，违反 INV-1 的精神。
- 在文档中写明这一判断，比引入 HMAC 更符合 Run Lean。

**测试点**（对应 4.2 UT 清单）：不同 cvv → 相同指纹；不同 last4 / amount / referenceId / currency → 不同指纹。

### 8.7 金额与领域模型类型约定

**`amount` 是「currency 的最小货币单位」的整数**，与 `currency` 成对构成业务语义。业界主流网关（Stripe、Adyen、Checkout.com、Hyperswitch）一致使用整数表示，禁止浮点与字符串。

| 层 | 类型 | 说明 |
|---|---|---|
| OpenAPI | `integer, format: int64, minimum: 1, maximum: 1000000000` | `int64` 是类型宽度；`maximum` 是业务上限 |
| Java DTO（生成） | `Long` | OpenAPI Generator 从 `int64` 映射 |
| 领域模型 `Payment.amount` | `long` | 与 DTO 对齐，避免拆箱问题 |
| 指纹 | `Long.toString(amount)` | 规范化后的十进制字符串 |
| Adapter 到 simulator | `Math.toIntExact(amount)` | 显式边界转换，超 `Integer.MAX_VALUE` 抛 `ArithmeticException` |

**为什么不用 `String`**：
- `amount` 本质是整数；用字符串表示需要手写格式校验、解析、归一化，为“避免溢出”引入更多错误分支。
- 业界无主流网关用字符串表示 API 层金额。
- JSON `number` + `int64` 在业务上限 ≤ 10 亿的前提下远低于 JS `2^53` 安全整数范围，无精度风险。

**为什么不用 `BigDecimal` / `double`**：
- `BigDecimal` 在 JSON 序列化时会产生 `100` vs `100.00` 的格式歧义，且金额本身不需要小数精度。
- `double` 会引入浮点舍入误差，金融场景禁止。

**溢出防护**：
- `maximum: 1000000000`（10 亿最小单位）由 OpenAPI schema 层拦截，`PaymentRequestValidator` 不重复校验。
- `BankSimulatorAdapter` 在构造下游请求时用 `Math.toIntExact(amount)`。业务上限保证永不触发，但该转换让“溢出”成为一个显式、可测试的失败点，而不是静默截断。

### 8.8 扩展性说明（refund / capture / void）

**当前刻意不预建多操作框架**（Run Lean）。只有 authorize 一种操作时抽 `OperationHandler` 接口是 over engineering。

**扩展路径**：

- **每种操作一个独立 CommandService**。未来新增 `RefundCommandService`、`CaptureCommandService`、`VoidCommandService`，各自拥有独立的编排逻辑与指纹定义。理由是：refund / capture / void 的编排显著不同（都需要“引用原交易 → 校验原状态 → 校验可操作金额”），且指纹字段不同（refund 的指纹必须包含 `originalPaymentId`）。硬塞进 `PaymentCommandService` 会让它退化为按操作类型分派的巨型 if/else，违反 SRP。
- **共享的底层基础设施**：
  - `PaymentProcessor` 接口：未来加 `refund()` / `capture()` / `void()` 方法，用 `default` 方法抛 `UnsupportedOperationException`，避免已有 processor 被迫实现。
  - `IdempotencyService`：与操作无关，可复用；但指纹由各 CommandService 自己构造。
  - `PaymentRepository`：模型可扩展（refund 记录引用 `originalPaymentId`）。
  - `RoutingEngine`：与操作无关。
  - `PaymentStatus` 枚举：可加 `REFUNDED` / `PARTIALLY_REFUNDED` / `CAPTURED`，属于 OCP 意义上的“加值”。
- **硬约束**：新增操作时 **`PaymentCommandService` 与 `PaymentQueryService` 零改动**。这是 INV-4 在“新增支付操作”维度上的语义延伸。

---

## 9. Validation Strategy（OpenAPI + 业务 Validator 的边界）

**原则**：OpenAPI schema 只表达“结构正确性”，业务规则放在 `PaymentRequestValidator`。两者不重复。

| 校验类型 | 归属 | 示例 |
|---|---|---|
| 字段存在性 | OpenAPI (`required`) | `amount`, `currency`, `source` 必填 |
| 类型与格式 | OpenAPI (`type`, `pattern`, `minLength`) | `currency` 3 位大写字母；`cardNumber` 14–19 位数字；`cvv` 3–4 位数字 |
| 枚举值 | OpenAPI (`enum`) | `source.type = "card"` |
| **数值边界（粗粒度 + 业务上限）** | **OpenAPI (`minimum`, `maximum`)** | `amount ≥ 1`；`amount ≤ 1_000_000_000` |
| **Luhn 校验** | **业务 Validator** | 卡号通过 Luhn 算法 |
| **币种白名单** | **业务 Validator** | 仅支持 `USD`, `EUR`, `GBP` |
| **过期日期** | **业务 Validator** | `expiryMonth/Year` 未过期 |
| **merchantAccount 路由可用性** | **RoutingEngine** | 无可用 processor 时映射为 `INVALID_REQUEST` |

**约束**：
- OpenAPI 注解校验（`@Valid`）在 Controller 入口执行，失败直接 400（`INVALID_REQUEST`），不进入 `PaymentCommandService`。`amount` 的业务上限（`maximum: 1_000_000_000`）在此层拦截，`PaymentRequestValidator` 不重复校验。
- 业务 Validator 在幂等 markPending 之后、调用 processor 之前执行；失败时 `markCompleted(REJECTED)`，避免同一 key 反复触发。
- 校验错误响应**不暴露**具体违规字段值（尤其卡号），只返回字段名与错误码。

---

## 10. Workflow Rules（Agent 必须遵守）

### 10.1 阶段顺序

```text
Phase 0  Spec        → 只输出 Markdown，不写 Java/YAML
Phase 1  Slice Plan  → 只输出切片计划与测试清单，不写代码
Phase 2  TDD 执行    → 逐切片 Red → Green → Refactor → 停顿等审查
Phase 3  集成与文档  → mvn verify 全绿 + 反向验证 + design.html / api.html
```

**每个 Phase 结束必须停下来等待人工批准。**

### 10.2 Phase 0 — Spec 必须包含

1. 状态机（含 UNKNOWN 终态语义与重入规则）
2. 幂等契约（**完整指纹字段清单见 8.6**；PENDING / COMPLETED / MISMATCH / UNKNOWN 的响应语义；TTL 与清扫）
3. 错误映射表（每个 processor 的原始错误 → `GatewayErrorCode`，标注 `retryable`）
4. PCI 生命周期表（`cardNumber` / `cvv` / `cardNumberLastFour` 在 DTO→service→processor→repository→log→response→fingerprint 的存在性）
5. 完整 OpenAPI YAML（含 `source`、`Idempotency-Key`、Problem Details schema、`amount: int64` 与业务上限、`authorizationCode` 的语义注释）
6. `PaymentProcessor` 接口签名（含输入/输出 DTO、可抛出的异常类型）
7. Service 依赖图与写路径编排顺序
8. 校验边界表（OpenAPI vs 业务 Validator vs RoutingEngine）
9. 测试策略（UT / IT / E2E 覆盖要求与边界清单，含金额边界与指纹用例）
10. 可观测性清单（见第 11.1 节）

### 10.3 Phase 1 — 垂直切片（建议顺序）

| # | 切片 | 关键测试 | 覆盖 INV |
|---|---|---|---|
| 1 | OpenAPI + Maven 插件链 + Makefile + 编译 | 契约生成成功；`make build` 通过 | — |
| 2 | domain 模型 + `PaymentRepository` + ArchUnit | domain 不含 PCI 字段；query service 不调用 save | INV-1 |
| 3 | `PaymentProcessor` 接口 + `BankSimulatorAdapter`（含映射表与 `Math.toIntExact`） | 奇数→AUTHORIZED、偶数→DECLINED、0→UNKNOWN、连接拒绝→UNKNOWN | INV-3, INV-5 |
| 4 | `RoutingEngine` + 多 processor 路由 | 按 merchantAccount 选择；无可用 processor → INVALID_REQUEST | INV-4 |
| 5 | `PaymentRequestValidator` + 业务规则测试 | Luhn、币种白名单、过期日期 | — |
| 6 | `IdempotencyService` + 指纹（按 8.6）+ TTL 清扫 | PENDING→409、COMPLETED→返回首次、MISMATCH→422、指纹不含 cvv、不同 referenceId→不同指纹 | INV-2 |
| 7 | `PaymentCommandService` 核心编排 | 四态映射、幂等 check 先于业务校验、UNKNOWN 存储、金额边界 | INV-2, INV-3, INV-5 |
| 8 | `ProcessorInvoker` + 异常映射 + UNKNOWN 处理 | 超时→UNKNOWN、内部异常→UNKNOWN、连接拒绝→UNKNOWN | INV-3, INV-5 |
| 9 | `PaymentQueryService` + 读路径隔离测试 | 读路径不依赖 processor / idempotency | — |
| 10 | Controller + `@WebMvcTest` | 状态码、Problem Details、响应无 PAN/CVV、UNKNOWN 语义、`authorizationCode` 仅 AUTHORIZED 时有值 | INV-1 |
| 11 | AOP + `PaymentLogView` + `PaymentMetrics` + Actuator 收敛 | 日志不含 PAN/CVV、指标标签无 PAN 与 authorizationCode、指标名称与标签符合 11.1 | INV-1 |
| 12 | AsciiDoc + PlantUML + README 决策记录 | 九张图渲染、`design.html` 自包含 | — |

每个切片必须列出：范围（碰哪些文件、不碰哪些）、测试清单（方法名 + 断言要点）、验证命令、对应 INV。

### 10.4 Phase 2 — TDD 循环硬性要求

每个切片内严格按序，每步后贴**实际终端输出**：

1. **RED**：写测试 → 运行 → 展示预期失败（不是编译错误）。
2. **GREEN**：写最小实现 → 运行 → 展示通过。禁止添加测试未覆盖的功能。
3. **REFACTOR**：行为不变清理 → 重跑确认仍绿。
4. **GATE**：运行切片验证命令 → 通过后**停止**，等待人工审查 diff。

违反（跳过 RED、未贴输出、擅自扩大范围、未停顿）视为流程失败，回退重做。

### 10.5 Phase 3 — 反向验证（必做）

- 注释幂等 check → 确认相关测试变红 → 恢复。
- 注释 UNKNOWN 存储 → 确认 INV-5 测试变红 → 恢复。
- 用反射 / 序列化断言 `Payment` 无 PCI 字段。
- ArchUnit 断言 `..domain..` 与 `..service..` 不引用 PCI 类型；`PaymentQueryService` 不调用 `save()`。
- 确认 `design.html` 单文件自包含、九张 PlantUML 图渲染（仅 sequence / state / component）。

---

## 11. Observability, Testing, Docs, Packaging

### 11.1 Observability（核心清单，只保留必要项）

**技术指标**：

| 指标 | 类型 | 标签 | 用途 |
|---|---|---|---|
| `payment.api.requests` | Counter | `method`, `http_status` | 请求总量与状态码分布 |
| `payment.api.duration` | Timer | `method`, `http_status` | P50/P95/P99 延迟；SLO 观测 |

**业务指标**：

| 指标 | 类型 | 标签 | 用途 |
|---|---|---|---|
| `payment.outcome` | Counter | `status`（AUTHORIZED/DECLINED/REJECTED/UNKNOWN） | 授权成功率（auth rate）的分子分母；各终态占比 |
| `payment.idempotency.events` | Counter | `result`（ABSENT/PENDING/COMPLETED/MISMATCH） | 幂等命中与键复用率；PENDING 堆积预警 |

**日志**：
- 结构化 JSON，MDC 带 `correlationId`、`paymentId`、`merchantAccount`。
- **白名单字段**（`PaymentLogView`）：`paymentId`、`status`、`gatewayErrorCode`、`amount`、`currency`、`cardNumberLastFour`、`merchantAccount`、`correlationId`、`durationMs`。
- **禁止**：原始请求/响应 DTO、`cardNumber`、`cvv`、`authorizationCode` 之外的下游原始字段。
- **`authorizationCode` 的处理**：可在日志中出现（它是业务凭证，不是 PCI 数据），但**不得作为检索主键**（不放入 MDC），且**不得作为指标标签**。

**健康与端点**：
- Actuator 只暴露 `health` 与 `prometheus`；`env` 与 `heapdump` 关闭。
- 指标标签**不得包含** `cardNumberLastFour`、`authorizationCode`、任何高基数 ID（如 `paymentId`）。

**刻意不做**（写入第 2 节 Assumptions）：分布式 tracing（无外部依赖，收益低）；按 processor 维度的细粒度延迟（单 adapter，无对比价值）；业务健康 SLO 告警（挑战无运行时）。

### 11.2 Testing

见第 4.2 节 Test Standards。此处只补充分层职责：

- **UT**：核心逻辑与全部 error 分支；mock 一切外部依赖；不启 Spring。
- **IT**：Controller 契约（`@WebMvcTest`）与写路径编排（`@SpringBootTest` + mock processor）；不连 simulator。
- **E2E**：唯一连接 simulator 的层；通过 `@Tag("e2e")` 与 `make e2e` 隔离。

### 11.3 Documentation

- `target/docs/api.html`（Redoc）：字段级 API 参考。
- `target/docs/design.html`（AsciiDoc + PlantUML）：架构图、时序图、状态机、接口依赖图、PAN 生命周期、安全边界、幂等指纹与金额类型说明、可观测性清单、测试策略。九张图，仅 sequence / state / component（无 class diagram）。
- `README.md`：决策记录，末尾引用第 2 节 Assumptions & Deliberate Exclusions。

### 11.4 Packaging & Hosting（Maven + Makefile + Docker）

**构建与打包**：
- **Maven 是唯一的项目构建、测试与打包工具**。`pom.xml` 负责所有构建阶段：契约生成、测试、覆盖率、OWASP、HTML 文档、可执行 jar。
- **Docker 镜像由 Maven 构建产物驱动**：多阶段 Dockerfile，第一阶段用 `maven:3.9-eclipse-temurin-21` 执行 `mvn -B verify`（若外部 CI 已构建可跳过），第二阶段用 `eclipse-temurin:21-jre-slim` 拷贝 `target/*.jar`。
- `docker-compose.yml` 包含 `gateway` 与 `bank-simulator` 两个 service；`gateway` 通过环境变量 `BANK_URL` 指向 simulator。

**Makefile 作为唯一命令入口**（提供必要脚本，不重复 Maven 已做的事）：

```makefile
.PHONY: build test verify run e2e docker-build docker-up docker-down docs clean

build:        ## 编译（含契约生成）
	mvn -B clean compile

test:         ## UT + IT（不连 simulator）
	mvn -B test

verify:       ## 完整构建门禁：UT + IT + 覆盖率 + OWASP + 两个 HTML 文档（不连 simulator）
	mvn -B verify

run:          ## 本地启动 gateway（需先 make docker-up 起 simulator）
	BANK_URL=http://localhost:8080 mvn -B spring-boot:run

e2e:          ## 起 simulator 后跑 E2E（唯一连接 simulator 的入口）
	docker compose up -d bank-simulator
	mvn -B verify -Pe2e
	docker compose down

docker-build: ## 构建镜像
	docker compose build

docker-up:    ## 起 gateway + simulator
	docker compose up -d

docker-down:  ## 停掉所有服务
	docker compose down

docs:         ## 只生成 design.html 与 api.html
	mvn -B prepare-package

clean:        ## 清理构建产物
	mvn -B clean
```

**约定**：
- 所有开发者与 CI 都通过 `make <target>` 操作，不直接调用 `mvn`，避免参数漂移。
- `make verify` 是**唯一信任的完整门禁**；`make test` 只做快速反馈。
- `make e2e` 是**唯一连接 simulator 的入口**；`make verify` 与 `make test` 都不得触碰 simulator。

---

## 12. Definition of Done

- `make verify` 全绿（契约生成、UT、IT、覆盖率门槛、OWASP、两个 HTML 文档）。
- `make e2e` 在本地通过（起 simulator 后跑 E2E）。
- `make docker-up` 后 curl 五条路径正确：尾数 1 → AUTHORIZED、2 → DECLINED、0 → UNKNOWN、缺字段 → REJECTED、连接关闭 → REJECTED（`PROCESSOR_UNAVAILABLE`）。
- 同一 `Idempotency-Key` 重复 POST 返回首次结果（含 UNKNOWN 场景，不触发新调用）；指纹不同返回 422；PENDING 返回 409。
- `PaymentResponse` 中 `authorizationCode` 仅在 `AUTHORIZED` 时有值；其余状态为 `null`；响应 JSON 不含 `cardNumber` / `cvv`。
- 新增一个 mock processor 的演示测试通过，`PaymentCommandService` 零改动（证明 INV-4）。
- 反向验证全绿（幂等 check、UNKNOWN 存储、ArchUnit、`Payment` 反射检查）。
- 核心 service line coverage ≥ 90%，bundle ≥ 80%。
- `design.html` 与 `api.html` 可离线打开；`design.html` 九张图全部渲染。

---

## 13. 第一个动作

读完本文件后**不要写任何 Java 或 YAML**。直接进入 Phase 0，输出 Spec 十部分，等待人工批准。
```

**本轮合并的四处改动**：

1. **`authorizationCode` 语义**：5.2 节 OpenAPI 加详细 description（仅 AUTHORIZED 时有值、非 PCI 数据、不得作为指标标签或日志检索主键）；11.1 节日志与指标规则中明确其边界；12 节 DoD 增加一条；10.3 切片 10 与 11 的测试点补充。
2. **扩展性**：INV-4 末尾增加一句指向 8.8；新增 8.8 节，说明 refund / capture / void 的扩展路径与“`PaymentCommandService` 零改动”的硬约束；第 2 节 Assumptions 新增“多操作框架预建”条目。
3. **幂等指纹清单**：新增 8.6 节，完整字段表 + 计算规范（SHA-256、固定顺序、分隔符、trim、currency 归一化）+ 为什么不引入 PAN 哈希的理由；10.2 Phase 0 第 2 项指向 8.6；4.2 UT 清单指纹条目补 `referenceId` 与 `currency` 用例；10.3 切片 6 关键测试补充。
4. **金额类型**：5.2 节 OpenAPI `amount: { type: integer, format: int64, minimum: 1, maximum: 1000000000 }` 与 description；新增 8.7 节，说明各层类型、为什么不用 String / BigDecimal / double、溢出防护（`Math.toIntExact`）；4.2 UT 清单新增“金额边界”条目；9 节校验表金额行的归属与说明；10.3 切片 3 与 7 补充；11.3 文档说明新增“幂等指纹与金额类型说明”。