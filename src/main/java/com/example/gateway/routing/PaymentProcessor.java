package com.example.gateway.routing;

import com.example.gateway.domain.PaymentStatus;

/**
 * Outbound abstraction over a downstream processor.
 *
 * <p>INV-4: adding a processor means adding an implementation of this interface plus a routing
 * key — {@code PaymentCommandService} never changes.
 *
 * <p>INV-1: implementations are the only place where raw PAN/CVV may exist. Implementations must
 * never throw checked exceptions; an unexpected {@link RuntimeException} is translated by
 * {@code ProcessorInvoker} into {@link com.example.gateway.domain.GatewayErrorCode#GATEWAY_INTERNAL_ERROR}
 * with {@link PaymentStatus#UNKNOWN}.
 */
public interface PaymentProcessor {

    /**
     * Performs an authorization attempt.
     *
     * @param request processor-facing request, carrying the PCI payload
     * @return the processor conclusion; never {@code REJECTED} (that status is gateway-owned)
     */
    ProcessorResult authorize(ProcessorRequest request);
}
