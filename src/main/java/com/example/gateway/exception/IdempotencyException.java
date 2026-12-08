package com.example.gateway.exception;

import com.example.gateway.domain.GatewayErrorCode;

/**
 * Root of the two idempotency outcomes that are HTTP errors (SPEC 2.4).
 *
 * <p>INV-3: carries the gateway's own {@link GatewayErrorCode} so the web layer can render it
 * without knowing anything about the idempotency implementation.
 */
public abstract class IdempotencyException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final GatewayErrorCode gatewayErrorCode;

    protected IdempotencyException(GatewayErrorCode gatewayErrorCode, String message) {
        super(message);
        this.gatewayErrorCode = gatewayErrorCode;
    }

    public GatewayErrorCode gatewayErrorCode() {
        return gatewayErrorCode;
    }
}
