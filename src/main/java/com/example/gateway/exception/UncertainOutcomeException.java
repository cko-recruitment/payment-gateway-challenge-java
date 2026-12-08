package com.example.gateway.exception;

import com.example.gateway.domain.GatewayErrorCode;
import java.util.Objects;

/**
 * The gateway could not establish a business conclusion about the payment.
 *
 * <p>Maps to {@code UNKNOWN} plus the carried {@link GatewayErrorCode} and HTTP {@code 503}
 * (SPEC 3.3). Which of the four codes applies is decided where the failure is detected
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
