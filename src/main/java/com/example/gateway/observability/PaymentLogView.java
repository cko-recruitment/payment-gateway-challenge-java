package com.example.gateway.observability;

import com.example.gateway.domain.GatewayErrorCode;
import com.example.gateway.domain.Payment;
import com.example.gateway.domain.PaymentStatus;
import java.util.UUID;

/**
 * Whitelisted, PCI-free projection of a payment for structured logging (SPEC 11.1).
 *
 * <p>INV-1: this type is the allowlist. It cannot hold a PAN or a CVV because it has no such
 * component, and it deliberately cannot accept a {@code PaymentRequest} or {@code PaymentResponse}
 * - accepting a transport DTO would let an unlisted field reach the log by accident.
 *
 * <p>Metrics are a separate concern: no field of this record may be used as a meter tag
 * ({@code cardNumberLastFour} is high-cardinality, {@code authorizationCode} is a business secret).
 */
public record PaymentLogView(
        UUID paymentId,
        PaymentStatus status,
        GatewayErrorCode gatewayErrorCode,
        long amount,
        String currency,
        String cardNumberLastFour,
        String merchantAccount,
        String correlationId,
        long durationMs) {

    /**
     * Projects a domain payment for structured logging.
     *
     * <p>INV-1: this is the only factory production code uses, and it takes the PCI-free aggregate -
     * a {@code PaymentRequest} cannot be substituted, so the allowlist cannot be bypassed.
     *
     * @param payment       the terminal payment aggregate
     * @param correlationId request correlation id, may be null outside a web request
     * @param durationMs    time spent inside the command service
     * @return the log projection
     */
    public static PaymentLogView of(Payment payment, String correlationId, long durationMs) {
        return new PaymentLogView(
                payment.id(),
                payment.status(),
                payment.gatewayErrorCode(),
                payment.amount(),
                payment.currency(),
                payment.cardNumberLastFour(),
                payment.merchantAccount(),
                correlationId,
                durationMs);
    }
}
