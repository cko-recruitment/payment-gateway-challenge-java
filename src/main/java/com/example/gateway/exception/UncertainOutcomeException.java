package com.example.gateway.exception;

import com.example.gateway.domain.GatewayErrorCode;
import java.util.Objects;

/**
 * The gateway could not establish a business conclusion about the payment.
 *
 * <p>Maps to {@code UNKNOWN} plus the carried {@link GatewayErrorCode}; the exception handler turns
 * that code into the matching 5xx - 500 (internal error), 502 (uncertain), 503 (unavailable) or 504
 * (timeout). Which of the four codes applies is decided where the failure is detected
 * (adapter / invoker), never in the web layer (INV-3).
 */
public class UncertainOutcomeException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final GatewayErrorCode gatewayErrorCode;

    public UncertainOutcomeException(GatewayErrorCode gatewayErrorCode) {
        super("the payment outcome is uncertain: " + gatewayErrorCode);
        this.gatewayErrorCode = Objects.requireNonNull(gatewayErrorCode, "gatewayErrorCode");
    }

    public GatewayErrorCode gatewayErrorCode() {
        return gatewayErrorCode;
    }
}
