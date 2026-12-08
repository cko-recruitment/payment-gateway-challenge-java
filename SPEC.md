# Phase 0 Spec — Payment Gateway

## 0. Build & Context

### 0.1 构建工具迁移

原始骨架使用 Gradle（`build.gradle`、`gradlew`）。本项目**有意迁移到 Maven**，理由：

- PROJECT_CHARTER 第 4 节明确 Maven 是唯一构建与打包工具。
- 所需插件链（openapi-generator、jacoco、OWASP dependency-check、asciidoctor）在 Maven 上的配置更直接、文档更充分。
- 团队工具偏好 Maven。

Gradle 文件在 Phase 2 Slice 1 中删除。任何在 git history 中看到 `build.gradle` 被删除的 reviewer，应将其视为**有意决策**，不是意外。

### 0.2 关键类型约定

**amount 类型**：Java `long`，OpenAPI `integer / format: int64 / minimum: 1 / maximum: 1_000_000_000`。

- 语义：`currency` 的最小货币单位整数（USD cents、JPY yen、KWD fils）。
- 业界主流网关（Stripe、Adyen、Checkout.com、Hyperswitch）一致使用整数表示，禁止浮点与字符串。
- 不用 `String` 的理由：amount 本质是整数；字符串需要手写校验、解析、归一化，为"避免溢出"引入更多错误分支。
- 不用 `BigDecimal` / `double` 的理由：JSON 序列化歧义；浮点舍入误差。
- 业务上限 `1_000_000_000`（10 亿最小单位）远低于 `Integer.MAX_VALUE`，也远低于 JS `2^53` 安全整数范围。
- `BankSimulatorAdapter` 在构造下游请求时用 `Math.toIntExact(amount)`——业务上限保证永不触发，但该转换让溢出成为显式、可测试的失败点。

**currency 类型**：`String`，3 位大写 ISO 4217，OpenAPI `pattern: '^[A-Z]{3}$'`。

**PaymentStatus 终态语义**：
- `AUTHORIZED` / `DECLINED`：下游已给出明确业务结论。
- `REJECTED`：gateway 拒绝了请求本身（业务校验失败、无可用路由）。**request 有问题**，不可通过换 key 修复，需商户修正请求。
- `UNKNOWN`：gateway 无法给出确定业务结论（下游超时、5xx、连接失败、内部异常）。**request 没问题**，可换新 key 重试。

---

## 1. 状态机

```text
                 ┌─────────────┐
                 │  CREATED    │
                 └──────┬──────┘
       ┌────────────────┼────────────────┬────────────────┐
       ▼                ▼                ▼                ▼
┌────────────┐   ┌────────────┐   ┌────────────┐   ┌────────────┐
│ AUTHORIZED │   │  DECLINED  │   │  REJECTED  │   │  UNKNOWN   │
└────────────┘   └────────────┘   └────────────┘   └────────────┘
   (终态)            (终态)            (终态)        (API 视角终态)
```

- `PaymentStatus` 枚举：`AUTHORIZED`、`DECLINED`、`REJECTED`、`UNKNOWN`。
- 四态均为终态，本挑战不做自动推进。
- `UNKNOWN` 被写入幂等记录，API 视角是终态；同一 `Idempotency-Key` 重试只返回已存储的 `UNKNOWN`，不重新调用 processor。
- 客户端如需重新发起，必须使用**新的 `Idempotency-Key`**，并自行承担重复扣款风险。

`IdempotencyRecord` 状态：
- `PENDING`：幂等已占位，正在处理中。
- `COMPLETED`：幂等已产生最终 API 响应（包含 `AUTHORIZED` / `DECLINED` / `REJECTED` / `UNKNOWN`）。

---

## 2. 幂等契约

### 2.1 Header 语义

- `Idempotency-Key`：可选。
- 未提供时：不启用幂等写路径保护，支付仍正常处理。
- 提供时：启用完整幂等语义。

### 2.2 指纹定义

参与字段固定顺序：

| 顺序 | 字段 | 归一化 |
|---|---|---|
| 1 | `referenceId` | trim，缺失用空字符串 |
| 2 | `merchantAccount` | trim |
| 3 | `amount` | `Long.toString(amount)` |
| 4 | `currency` | trim 后转大写 |
| 5 | `source.type` | trim |
| 6 | `source.cardNumberLastFour` | trim |
| 7 | `source.expiryMonth` | `Integer.toString` |
| 8 | `source.expiryYear` | `Integer.toString` |

**不参与**：完整 `cardNumber`、`cvv`、`idempotencyKey`、时间戳、请求 ID。

算法：`SHA-256(canonicalString)`，字段用 `|` 分隔。

**为什么不用 PAN 哈希区分"last4 相同但卡不同"**：两笔不同卡但 last4 + expiry 相同的请求理论上可碰撞。正确做法是**明确商户责任**：不同订单必须提供不同 `referenceId`。`referenceId` 是业务唯一标识，有它在碰撞在实践中不可达。引入 PAN HMAC 摘要需要额外密钥管理，且把 PAN 派生值引入持久化路径，违反 INV-1。

### 2.3 记录结构

```text
IdempotencyRecord:
  - key: Idempotency-Key
  - fingerprint: SHA-256 hex string
  - state: PENDING | COMPLETED
  - storedResponse: 首次最终响应（COMPLETED 时有值）
  - createdAt: Instant
  - updatedAt: Instant
  - expiresAt: Instant | null   // UNKNOWN 永久存储时为 null
```

### 2.4 响应语义

| 场景 | HTTP | gatewayErrorCode | retryable | 行为 |
|---|---|---|---|---|
| ABSENT | 继续处理 | — | — | 原子 `putIfAbsent` 标记 `PENDING` |
| PENDING | 409 | `IDEMPOTENCY_IN_PROGRESS` | true | 不调用下游 |
| COMPLETED + 指纹匹配 | 返回首次结果 | 按首次结果 | 按首次结果 | 不重新执行 |
| COMPLETED + 指纹不匹配 | 422 | `IDEMPOTENCY_KEY_REUSED` | false | 不静默返回首次结果 |
| COMPLETED + UNKNOWN（含 `PROCESSOR_UNAVAILABLE` / `PROCESSOR_TIMEOUT` / `PROCESSOR_UNCERTAIN` / `GATEWAY_INTERNAL_ERROR`） | 5xx by code | 按首次结果 | true | 返回首次 UNKNOWN，不调用下游；客户端需**新 key** 重试 |

**关键规则**：所有 `UNKNOWN` 场景（包括确定未接触下游的 `PROCESSOR_UNAVAILABLE`）都走 `markCompleted(UNKNOWN)`，不允许同 key 重试。INV-5 的统一语义优先于"确定未接触则可安全重试"的优化——保证 domain 状态机的简单性。

### 2.5 TTL 与清扫

- `PENDING`：5 分钟。
- `COMPLETED` 且 `PaymentStatus != UNKNOWN`：24 小时。
- `COMPLETED` 且 `PaymentStatus == UNKNOWN`：永久保留，`expiresAt = null`。
- 后台 `@Scheduled` 每分钟执行一次清扫。

---

## 3. 错误映射表

### 3.1 Bank Simulator 映射

| Bank simulator 原始结果 | 原始信号 | Domain status | GatewayErrorCode | retryable | HTTP | type URN | title | 幂等处理 |
|---|---|---|---|---|---|---|---|---|
| `200 { authorized: true, authorization_code: <uuid> }` | 成功 | `AUTHORIZED` | null | false | 201 | — | — | `markCompleted` |
| `200 { authorized: false, authorization_code: "" }` | 明确拒绝 | `DECLINED` | null（`PaymentResponse.gatewayErrorCode = null`） | false | 201 | — | — | `markCompleted` |
| `200 { authorized: false, decline_code: insufficient_funds }` | 资金不足 | `DECLINED` | null（`PaymentResponse.gatewayErrorCode = null`；`INSUFFICIENT_FUNDS` 仅存在于 `ProcessorResult` 内部） | false | 201 | — | — | `markCompleted` |
| `503 {}`（卡号尾数 0） | 不确定 | `UNKNOWN` | `PROCESSOR_UNCERTAIN` | true | 502 | `urn:gateway:error:processor-uncertain` | `Bad Gateway` | `markCompleted(UNKNOWN)` |
| `400 { error_message }`（bank returned 4xx — means gateway's outbound request was malformed; downstream contract issue） | 下游契约问题 | `UNKNOWN` | `PROCESSOR_UNCERTAIN` | true | 502 | `urn:gateway:error:processor-uncertain` | `Bad Gateway` | `markCompleted(UNKNOWN)` |
| 连接拒绝 / DNS 失败 | 确定未接触 | `UNKNOWN` | `PROCESSOR_UNAVAILABLE` | true | 503 | `urn:gateway:error:processor-unavailable` | `Service Unavailable` | `markCompleted(UNKNOWN)` |
| 请求超时 | 不确定 | `UNKNOWN` | `PROCESSOR_TIMEOUT` | true | 504 | `urn:gateway:error:processor-timeout` | `Gateway Timeout` | `markCompleted(UNKNOWN)` |
| 其他 5xx / 网关错误 | 不确定 | `UNKNOWN` | `PROCESSOR_UNCERTAIN` | true | 502 | `urn:gateway:error:processor-uncertain` | `Bad Gateway` | `markCompleted(UNKNOWN)` |
| Gateway 内部异常 | 不确定 | `UNKNOWN` | `GATEWAY_INTERNAL_ERROR` | true | 500 | `urn:gateway:error:internal-error` | `Internal Server Error` | `markCompleted(UNKNOWN)` |
| 无可用 processor 路由 | 业务拒绝 | `REJECTED` | `INVALID_REQUEST` | false | 400 | `urn:gateway:error:invalid-request` | `Bad Request` | `markCompleted(REJECTED)` |
| OpenAPI `@Valid` 失败 | 请求格式错误 | — | `INVALID_REQUEST` | false | 400 | `urn:gateway:error:invalid-request` | `Bad Request` | 不进入 command service，不产生幂等记录 |
| 业务校验失败（Luhn / 币种 / 过期） | 请求无效 | `REJECTED` | `INVALID_REQUEST` | false | 400 | `urn:gateway:error:invalid-request` | `Bad Request` | `markCompleted(REJECTED)` |

### 3.2 type 与 gatewayErrorCode 关系（1:N）

| HTTP | type URN | 可能的 gatewayErrorCode |
|---|---|---|
| 400 | `urn:gateway:error:invalid-request` | `INVALID_REQUEST` |
| 409 | `urn:gateway:error:idempotency-in-progress` | `IDEMPOTENCY_IN_PROGRESS` |
| 422 | `urn:gateway:error:idempotency-key-reused` | `IDEMPOTENCY_KEY_REUSED` |
| 500 | `urn:gateway:error:internal-error` | `GATEWAY_INTERNAL_ERROR` |
| 502 | `urn:gateway:error:processor-uncertain` | `PROCESSOR_UNCERTAIN` |
| 503 | `urn:gateway:error:processor-unavailable` | `PROCESSOR_UNAVAILABLE` |
| 504 | `urn:gateway:error:processor-timeout` | `PROCESSOR_TIMEOUT` |

- **type**：HTTP 级别错误分类，与状态码一一对应，固定 7 个值（400/404 共用 invalid-request）。
- **gatewayErrorCode**：业务级别错误代码，每个 type 下可有多个（1:N）。

### 3.3 REJECTED 与 UNKNOWN 的 HTTP 映射

| Domain status | 触发场景 | HTTP | type URN | gatewayErrorCode |
|---|---|---|---|---|
| `REJECTED` | 本地/业务校验失败 | 400 | `urn:gateway:error:invalid-request` | `INVALID_REQUEST` |
| `REJECTED` | 无可用 processor 路由 | 400 | `urn:gateway:error:invalid-request` | `INVALID_REQUEST` |
| `UNKNOWN` | `PROCESSOR_UNAVAILABLE`（连接拒绝） | 503 | `urn:gateway:error:processor-unavailable` | `PROCESSOR_UNAVAILABLE` |
| `UNKNOWN` | `PROCESSOR_TIMEOUT` | 504 | `urn:gateway:error:processor-timeout` | `PROCESSOR_TIMEOUT` |
| `UNKNOWN` | `PROCESSOR_UNCERTAIN` | 502 | `urn:gateway:error:processor-uncertain` | `PROCESSOR_UNCERTAIN` |
| `UNKNOWN` | `GATEWAY_INTERNAL_ERROR` | 500 | `urn:gateway:error:internal-error` | `GATEWAY_INTERNAL_ERROR` |

### 3.4 错误响应安全硬约束

- `ProblemDetails` 中：
  - `type` 只使用固定 URN（invalid-request / idempotency-in-progress / idempotency-key-reused / internal-error / processor-uncertain / processor-unavailable / processor-timeout）。
  - `title` 只使用固定短语：400 → `Bad Request`，404 → `Not Found`，409 → `Conflict`，422 → `Unprocessable Entity`，500 → `Internal Server Error`，502 → `Bad Gateway`，503 → `Service Unavailable`，504 → `Gateway Timeout`。
  - **禁止** `detail` 字段。
  - **禁止** `instance` 字段（防止任意 URI 成为自由文本通道）。
  - **禁止**返回 `exception.getMessage()`、堆栈、下游 `error_message`。
  - **禁止**包含 `cardNumber`、`cvv` 或任何 PCI 字段。
- bank simulator 返回 4xx 不得映射为 INVALID_REQUEST。INVALID_REQUEST 是 gateway 自身校验失败的结果，不是下游返回的错误。
- **已知限制**：`ProblemDetails.type` 枚举无 404 专用值。404（PAYMENT_NOT_FOUND）复用 `urn:gateway:error:invalid-request` 作为 type，但 `gatewayErrorCode=PAYMENT_NOT_FOUND` 精确标识。客户端应通过 `gatewayErrorCode` 而非 `type` 区分 404。Phase 3 补充 `urn:gateway:error:payment-not-found` 到 YAML 并移除该复用。

### 3.5 REJECTED 的持久化语义

REJECTED 表示 gateway 在调用 processor 之前就拒绝了请求（业务校验失败、无可用路由）。它不是一个"支付已发生"的事件。

- **不持久化**：REJECTED 路径不调用 PaymentRepository.save。
- **仅幂等记录持有首次响应**：商户通过同一 Idempotency-Key 重放获取首次 REJECTED 响应。
- **GET 返回 404**：GET /payments/{id} 对 REJECTED 支付返回 404，因为该 payment 从未持久化。
- **测试点**（Slice 10 覆盖）：
  * POST 无效请求 → 400，body 为 ProblemDetails（type=urn:gateway:error:invalid-request, gatewayErrorCode=INVALID_REQUEST），**不含 payment id**（REJECTED 从未持久化，无 id 可返回）
  * GET /payments/{任意 UUID} → 404，因为该 payment 从未持久化
  * 同一 Idempotency-Key 重放 POST → 返回首次 REJECTED 响应（幂等 replay，不重新校验；这是商户获取首次 REJECTED 结果的唯一途径）

对比：AUTHORIZED / DECLINED / UNKNOWN 都经过 processor 调用，属于"支付已发生"或"支付结果不确定"，均持久化。只有 REJECTED 例外。

---

## 4. PCI 生命周期表

| 层 / 对象 | 完整 cardNumber | cvv | cardNumberLastFour 明文 | 说明 |
|---|---|---|---|---|
| OpenAPI `PaymentRequest.source` | ✅ 入站请求 | ✅ 入站请求 | ❌ 商户不直接提交 | PCI-BOUNDARY 仅存在于请求 DTO |
| `PaymentCommandService` | 透传，不持久化、不日志 | 透传，不持久化、不日志 | ✅ 仅用于指纹派生 | 将 request 中的 PCI 字段透传给 `ProcessorRequest`，不缓存、不日志、异常消息不拼接 |
| `PaymentProcessor` 接口 / `RoutingEngine` | ❌ | ❌ | ❌ | 只依赖抽象接口 |
| `processor` 包入站 `ProcessorRequest` | ✅ 独占使用 | ✅ 独占使用 | ❌ | PCI-BOUNDARY |
| `processor` 包出站 bank request | ✅ | ✅ | ❌ | 唯一物理存在位置 |
| `domain.Payment` | ❌ | ❌ | ✅ | PCI-FORBIDDEN |
| `repository.PaymentRepository` | ❌ | ❌ | ✅ | 不存储原始 PAN/CVV |
| `IdempotencyRecord.fingerprint` | ❌ | ❌ | ❌ 不存明文 | 指纹是 `SHA-256(canonical(low4\|expiry\|...))` 的 hex；明文 last4 仅作为哈希输入的瞬时变量 |
| `PaymentLogView` | ❌ | ❌ | ✅ | 日志白名单 |
| `PaymentResponse` API 响应 | ❌ | ❌ | ✅ | 不含 `cardNumber` / `cvv` |
| Metrics 标签 | ❌ | ❌ | ❌ | 不得包含任何卡片字段 |

---

## 5. 完整 OpenAPI YAML

```yaml
openapi: 3.0.3
info:
  title: Payment Gateway API
  version: 1.0.0
servers:
  - url: http://localhost:8090

paths:
  /payments:
    post:
      operationId: postPayment
      summary: Authorize a payment
      parameters:
        - name: Idempotency-Key
          in: header
          required: false
          description: Optional idempotency key. When present, full idempotency semantics apply.
          schema:
            type: string
            maxLength: 255
      requestBody:
        required: true
        content:
          application/json:
            schema:
              $ref: '#/components/schemas/PaymentRequest'
      responses:
        '201':
          description: Payment processed with a terminal payment status (AUTHORIZED or DECLINED).
          content:
            application/json:
              schema:
                $ref: '#/components/schemas/PaymentResponse'
        '400':
          description: Invalid request (REJECTED, retryable=false).
          content:
            application/problem+json:
              schema:
                $ref: '#/components/schemas/ProblemDetails'
        '409':
          description: Idempotency conflict, payment is pending.
          content:
            application/problem+json:
              schema:
                $ref: '#/components/schemas/ProblemDetails'
        '422':
          description: Idempotency key reused with different request fingerprint.
          content:
            application/problem+json:
              schema:
                $ref: '#/components/schemas/ProblemDetails'
        '503':
          description: >
            Processor unavailable or downstream uncertain (UNKNOWN, retryable=true).
            Covers PROCESSOR_UNAVAILABLE, PROCESSOR_TIMEOUT, PROCESSOR_UNCERTAIN, GATEWAY_INTERNAL_ERROR.
          content:
            application/problem+json:
              schema:
                $ref: '#/components/schemas/ProblemDetails'

  /payments/{id}:
    get:
      operationId: getPayment
      summary: Retrieve a payment by id
      parameters:
        - name: id
          in: path
          required: true
          schema:
            type: string
            format: uuid
      responses:
        '200':
          description: Payment found.
          content:
            application/json:
              schema:
                $ref: '#/components/schemas/PaymentResponse'
        '404':
          description: Payment not found.
          content:
            application/problem+json:
              schema:
                $ref: '#/components/schemas/ProblemDetails'

components:
  schemas:
    PaymentRequest:
      type: object
      required: [merchantAccount, amount, currency, source]
      properties:
        referenceId:
          type: string
          maxLength: 64
          description: Merchant-side business reference. Required for dedup clarity.
        merchantAccount:
          type: string
          description: Acquiring account identifier used for routing.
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
          $ref: '#/components/schemas/PaymentSource'

    PaymentSource:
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
            This is the acquirer's authorization reference, not PCI data.
            It must not be used as a metric tag or log correlation key.
        createdAt:
          type: string
          format: date-time

    ProblemDetails:
      type: object
      required: [type, title, status, gatewayErrorCode, retryable]
      properties:
        type:
          type: string
          enum:
            - urn:gateway:error:invalid-request
            - urn:gateway:error:idempotency-in-progress
            - urn:gateway:error:idempotency-key-reused
            - urn:gateway:error:processor-unavailable
          description: >
            Fixed URN representing the HTTP-level error category.
            One-to-one with HTTP status code.
        title:
          type: string
          description: >
            Fixed human-readable title corresponding to the status code.
            Must be one of: Bad Request, Conflict, Unprocessable Entity, Service Unavailable.
        status:
          type: integer
        gatewayErrorCode:
          type: string
          description: >
            Business-level error code. Multiple gatewayErrorCode values may map to the same type URN (1:N).
        retryable:
          type: boolean
```

> 注意：本节 OpenAPI YAML 不写入 `payment-gateway.yaml` 文件，该文件将在 Phase 2 Slice 1 中生成。

---

## 6. PaymentProcessor 接口签名

```java
public interface PaymentProcessor {
    ProcessorResult authorize(ProcessorRequest request);
}
```

输入输出 DTO：

```java
// PCI-BOUNDARY: raw PAN/CVV may exist only within processor package.
public record ProcessorRequest(
        String cardNumber,
        String cvv,
        int expiryMonth,
        int expiryYear,
        String currency,
        long amount,
        String merchantAccount,
        String referenceId
) {}

public record ProcessorResult(
        PaymentStatus status,       // AUTHORIZED / DECLINED / UNKNOWN（REJECTED 不出现在 ProcessorResult）
        GatewayErrorCode gatewayErrorCode,
        boolean retryable,
        String authorizationCode
) {}
```

**约束**：
- `ProcessorResult.status` 只会是 `AUTHORIZED`、`DECLINED`、`UNKNOWN`——`REJECTED` 是 gateway 层拒绝，不来自 processor。
- **5xx → `PROCESSOR_UNCERTAIN` 的映射属于 `BankSimulatorAdapter`，不属于 `ProcessorInvoker`。** `ProcessorInvoker` 只处理异常（Connection、Timeout、RuntimeException）。
- `ProcessorResult` 不含 `cardNumber` / `cvv` 字段（结构性保证，不得添加）。

允许异常：实现方不应抛出受检异常。若抛出任何 `RuntimeException`，`ProcessorInvoker` 捕获并映射为 `GATEWAY_INTERNAL_ERROR` / `UNKNOWN` / `retryable=true`。

---

## 7. Service 依赖图与写路径编排顺序

依赖图：

```text
PaymentController
├── PaymentCommandService
│   ├── IdempotencyService ──→ IdempotencyStore
│   ├── PaymentRequestValidator
│   ├── RoutingEngine ──→ Map<String, PaymentProcessor>
│   ├── ProcessorInvoker ──→ PaymentProcessor
│   └── PaymentRepository
└── PaymentQueryService
    └── PaymentRepository
```

写路径编排顺序：

```text
1. Controller @Valid → 失败 400 INVALID_REQUEST（不进入 command service）
2. fingerprint = IdempotencyService.compute(request)   // 显式跳过 cvv 和完整 PAN
3. idemResult = IdempotencyService.checkAndMarkPending(key, fingerprint)   // 原子
     PENDING    → throw ConflictException(IDEMPOTENCY_IN_PROGRESS)
     MISMATCH   → throw UnprocessableException(IDEMPOTENCY_KEY_REUSED)
     COMPLETED  → return idemResult.storedResponse          // UNKNOWN 也在此返回
     ABSENT     → 已原子 markPending，继续
4. PaymentRequestValidator.validate(request)
     失败 → markCompleted(REJECTED, INVALID_REQUEST) → return 400
     Note: REJECTED is NOT persisted via PaymentRepository.save. Only the idempotency record
     holds the REJECTED response. Semantics: gateway rejected the request before the processor
     was involved; this is not a "payment happened" event. Merchant retrieves the first REJECTED
     response by replaying the same Idempotency-Key. GET /payments/{id} for a REJECTED payment
     returns 404 (see SPEC 3.5).
5. processor = RoutingEngine.select(merchantAccount)
     Optional.empty() → markCompleted(REJECTED, INVALID_REQUEST) → return 400
     Note: same as step 4 — REJECTED is not persisted to PaymentRepository.
6. processorRequest = processorRequestOf(request)   // PaymentCommandService 的私有方法；PAN/CVV 的唯一传递路径
   processorResult = ProcessorInvoker.invoke(processor, processorRequest)
     AUTHORIZED / DECLINED → 对应终态
     PROCESSOR_UNAVAILABLE / PROCESSOR_TIMEOUT / PROCESSOR_UNCERTAIN / GATEWAY_INTERNAL_ERROR → UNKNOWN
   Note: the PaymentRequest -> ProcessorRequest conversion lives inside PaymentCommandService as
   processorRequestOf(PaymentRequest), NOT as ProcessorRequest.from(PaymentRequest). Reason:
   routing/ProcessorRequest must not know PaymentRequest (a service-layer DTO). Keeping the
   conversion at the service boundary preserves DIP and keeps routing/ free of PCI-bearing inbound DTOs.
7. payment = toPayment(processorResult, request)       // 丢弃 PAN / CVV
8. PaymentRepository.save(payment)
9. response = toResponse(payment)
10. IdempotencyService.markCompleted(key, fingerprint, response)   // UNKNOWN 也存储
11. return response（201 或 503，按 PaymentStatus 与 GatewayErrorCode 映射）

PaymentCommandService.process() returns Payment (domain), not PaymentResponse. The
Payment -> PaymentResponse mapping belongs to the Controller layer (Slice 10). Reason:
IdempotencyService stores Payment; the service does not know the transport DTO. Reversing
this would force service to depend on the transport representation.
```

---

## 8. 校验边界表

| 校验类型 | 归属 | 示例 | 失败响应 |
|---|---|---|---|
| 字段存在性 | OpenAPI `required` | `amount`、`currency`、`source` 必填 | 400 `INVALID_REQUEST` |
| 类型与格式 | OpenAPI `type` / `pattern` | 币种 3 位大写，卡号 14–19 位 | 400 `INVALID_REQUEST` |
| 枚举值 | OpenAPI `enum` | `source.type = card` | 400 `INVALID_REQUEST` |
| 粗粒度数值边界 | OpenAPI `minimum` / `maximum` | `amount ≥ 1`、`≤ 1_000_000_000` | 400 `INVALID_REQUEST` |
| Luhn | `PaymentRequestValidator` | 卡号 Luhn 算法 | 400 `INVALID_REQUEST` |
| 币种白名单 | `PaymentRequestValidator` | `USD`、`EUR`、`GBP` | 400 `INVALID_REQUEST` |
| 过期日期 | `PaymentRequestValidator` | 未过期 | 400 `INVALID_REQUEST` |
| 路由可用性 | `RoutingEngine` | `merchantAccount` 有 processor | 400 `INVALID_REQUEST` |

**约束**：
- OpenAPI 注解校验在 Controller 入口执行，失败直接 400，**不进入 `PaymentCommandService`**。
- 业务 Validator 在 `markPending` 之后、调用 processor 之前执行；失败 `markCompleted(REJECTED)`。
- 校验错误响应不暴露具体违规字段值（尤其卡号），只返回 `gatewayErrorCode`。

---

## 9. 测试策略

### 9.1 总体分层

| 层 | 覆盖要求 | 禁止 |
|---|---|---|
| **UT** | 核心 service ≥ 90%，bundle ≥ 80%；每个 public 方法至少 1 正 + 1 反 | 不连 simulator，不启 Spring |
| **IT** | `@WebMvcTest` 覆盖所有 HTTP 状态码；`@SpringBootTest` 写路径编排 | 不连 simulator，mock processor |
| **E2E** | 每条主路径 + 幂等重试 | 允许连 simulator，`@Tag("e2e")` |

### 9.2 UT 边界清单

- 状态映射：AUTHORIZED / DECLINED / REJECTED / UNKNOWN 各至少 1 正向。
- 幂等：ABSENT / PENDING / COMPLETED 同指纹 / COMPLETED 不同指纹。
- 指纹：不同 cvv → 相同；不同 last4 / amount / referenceId / currency → 不同。
- 金额：0 / -1 / 超上限 → 400；恰上限 / 1 → 通过。
- Validator：Luhn、币种白名单、过期日期各正反。
- ProcessorInvoker：正常 / Connection / Timeout / RuntimeException，断言 `GatewayErrorCode` 与状态（5xx 映射由 adapter 覆盖，不属于此处）。
- Controller（见 9.3）。

### 9.3 Controller 测试补充断言

- 400 / 404 / 409 / 422 / 500 / 502 / 503 / 504 每条错误响应：
  - 断言 JSON 不包含 `cardNumber`、`cvv`。
  - 断言不包含 `error_message`、`stackTrace`、`detail`、`instance`。
  - 断言包含正确的 `gatewayErrorCode` 与 `retryable`。
  - 断言 `type` 为对应固定 URN：
    - 400 → `urn:gateway:error:invalid-request`
    - 404 → `urn:gateway:error:invalid-request`（复用，`gatewayErrorCode=PAYMENT_NOT_FOUND`）
    - 409 → `urn:gateway:error:idempotency-in-progress`
    - 422 → `urn:gateway:error:idempotency-key-reused`
    - 500 → `urn:gateway:error:internal-error`
    - 502 → `urn:gateway:error:processor-uncertain`
    - 503 → `urn:gateway:error:processor-unavailable`
    - 504 → `urn:gateway:error:processor-timeout`
  - 断言 `title` 为固定短语：
    - 400 → `Bad Request`
    - 404 → `Not Found`
    - 409 → `Conflict`
    - 422 → `Unprocessable Entity`
    - 500 → `Internal Server Error`
    - 502 → `Bad Gateway`
    - 503 → `Service Unavailable`
    - 504 → `Gateway Timeout`

### 9.4 IT 场景

- 201：AUTHORIZED / DECLINED。
- 400 / 404 / 409 / 422 / 500 / 502 / 503 / 504。

### 9.5 E2E 场景

- 尾数 1 → AUTHORIZED，2 → DECLINED，0 → `UNKNOWN`（`PROCESSOR_UNCERTAIN`）→ **502**。
- 缺字段 → 400。
- 连接关闭 → 503 `PROCESSOR_UNAVAILABLE`，domain status 为 `UNKNOWN`。
- 幂等重试：AUTHORIZED 返回首次；UNKNOWN（含 `PROCESSOR_UNAVAILABLE`）返回首次，不重入。

### 9.6 INV-4 扩展性测试

新增 mock processor，路由可用，断言 `PaymentCommandService` 零改动。

### 9.7 反向验证

- 注释幂等 check → 测试变红。
- 注释 UNKNOWN 存储 → 测试变红。
- 反射检查 `Payment` 无 PCI 字段。
- ArchUnit 检查 `..domain..` / `..service..` 不引用 PCI 类型；`PaymentQueryService` 不调用 `save()`。

---

## 10. 可观测性清单

**技术指标**：
- `payment.api.requests`（Counter，labels：`method`、`http_status`）。
- `payment.api.duration`（Timer，labels：`method`、`http_status`）。

**业务指标**：
- `payment.outcome`（Counter，label：`status` ∈ {AUTHORIZED, DECLINED, REJECTED, UNKNOWN}）。
- `payment.idempotency.events`（Counter，label：`result` ∈ {ABSENT, PENDING, COMPLETED, MISMATCH}）。

**日志**：
- 结构化 JSON，MDC 含 `correlationId`、`paymentId`、`merchantAccount`。
- `PaymentLogView` 白名单：`paymentId`、`status`、`gatewayErrorCode`、`amount`、`currency`、`cardNumberLastFour`、`merchantAccount`、`correlationId`、`durationMs`。
- **禁止日志**：`cardNumber`、`cvv`、原始 DTO。
- **`authorizationCode`**：可以进日志（业务凭证），但**不得放入 MDC 作为检索主键**，**不得作为指标标签**。

**健康与端点**：
- Actuator 只暴露 `health` 与 `prometheus`；`env` 与 `heapdump` 关闭。
- 指标标签**不得包含** `cardNumberLastFour`、`authorizationCode`、任何高基数 ID（如 `paymentId`）。

**刻意不做**（写入 Charter 第 2 节 Assumptions）：分布式 tracing；按 processor 维度细粒度延迟；业务健康 SLO 告警。
