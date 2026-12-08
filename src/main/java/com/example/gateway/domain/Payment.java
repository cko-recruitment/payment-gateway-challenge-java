package com.example.gateway.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * Persisted view of a single authorization attempt.
 *
 * <p>INV-1 (PCI): this type is PCI-FORBIDDEN. It physically cannot hold a raw PAN or a CVV —
 * only the last four digits survive the processor call. Adding a {@code cardNumber} or
 * {@code cvv} field here is a violation, not a refactor.
 *
 * <p>INV-5: {@link PaymentStatus#UNKNOWN} is stored like any other terminal status so that
 * retries with the same idempotency key can replay it instead of hitting the processor again.
 *
 * @param id                 gateway-side payment identifier
 * @param status             terminal payment status
 * @param gatewayErrorCode   gateway-level error code, null for AUTHORIZED / DECLINED
 * @param retryable          whether the client may retry with a new idempotency key
 * @param cardNumberLastFour non-PCI fragment kept for merchant reconciliation
 * @param expiryMonth        card expiry month
 * @param expiryYear         card expiry year
 * @param currency           ISO 4217 currency code
 * @param amount             amount in the minor unit of {@code currency}
 * @param referenceId        merchant-side business reference, may be null
 * @param merchantAccount    acquiring account used for routing
 * @param authorizationCode  acquirer reference, present only for AUTHORIZED
 * @param createdAt          creation timestamp
 */
public record Payment(
        UUID id,
        PaymentStatus status,
        GatewayErrorCode gatewayErrorCode,
        boolean retryable,
        String cardNumberLastFour,
        int expiryMonth,
        int expiryYear,
        String currency,
        long amount,
        String referenceId,
        String merchantAccount,
        String authorizationCode,
        Instant createdAt
) {
    // PCI-FORBIDDEN: must not reference cardNumber or cvv.
}
