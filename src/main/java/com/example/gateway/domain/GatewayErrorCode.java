package com.example.gateway.domain;

/**
 * Business-level error codes exposed to merchants.
 *
 * <p>INV-3: raw processor/bank error codes never leave the adapter; clients only ever see a
 * value of this enum plus the derived {@link #isRetryable()} flag.
 *
 * <p>The {@code type} URN and HTTP status are a separate, HTTP-level concern and are derived in
 * the controller layer (SPEC 3.2 / 3.3). This enum must stay free of HTTP knowledge.
 */
public enum GatewayErrorCode {

    /** Request is invalid (format or business rules) or no processor route is available. */
    INVALID_REQUEST(false),
    /** Bank declined because of insufficient funds. Only surfaces through ProcessorResult. */
    INSUFFICIENT_FUNDS(false),
    /** Bank declined the card. */
    CARD_DECLINED(false),

    /** Connection refused / DNS failure: the downstream was definitely not reached. */
    PROCESSOR_UNAVAILABLE(true),
    /** Read timeout: the downstream may or may not have processed the payment. */
    PROCESSOR_TIMEOUT(true),
    /** 5xx / gateway-level failure at the downstream: outcome is uncertain. */
    PROCESSOR_UNCERTAIN(true),
    /** The gateway itself failed while handling the request, outcome is uncertain. */
    GATEWAY_INTERNAL_ERROR(true),

    /** An idempotent request is still in flight under the same key. */
    IDEMPOTENCY_IN_PROGRESS(true),
    /** The idempotency key was reused with a different request fingerprint. */
    IDEMPOTENCY_KEY_REUSED(false),

    /** No payment exists for the requested id. */
    PAYMENT_NOT_FOUND(false);

    private final boolean retryable;

    GatewayErrorCode(boolean retryable) {
        this.retryable = retryable;
    }

    public boolean isRetryable() {
        return retryable;
    }
}
