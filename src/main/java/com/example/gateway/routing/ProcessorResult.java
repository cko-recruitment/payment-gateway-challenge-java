package com.example.gateway.routing;

import com.example.gateway.domain.GatewayErrorCode;
import com.example.gateway.domain.PaymentStatus;

/**
 * Processor conclusion, already translated into gateway vocabulary.
 *
 * <p>INV-3: the raw downstream error code never survives past the adapter that produced this
 * value.
 *
 * <p>INV-1: structurally PCI-free — this record must never gain {@code cardNumber} or
 * {@code cvv} components.
 *
 * @param status            AUTHORIZED, DECLINED or UNKNOWN; never REJECTED
 * @param gatewayErrorCode  gateway-level code, null for AUTHORIZED and plain DECLINED
 * @param retryable         whether a retry with a new idempotency key may help
 * @param authorizationCode acquirer reference, present only for AUTHORIZED
 */
public record ProcessorResult(
        PaymentStatus status,
        GatewayErrorCode gatewayErrorCode,
        boolean retryable,
        String authorizationCode
) {
}
