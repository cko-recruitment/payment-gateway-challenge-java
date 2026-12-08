package com.example.gateway.exception;

import com.example.gateway.domain.GatewayErrorCode;

/** 422 / {@code IDEMPOTENCY_KEY_REUSED}: the key now carries a different request (SPEC 2.4). */
public final class IdempotencyKeyReusedException extends IdempotencyException {

    private static final long serialVersionUID = 1L;

    public IdempotencyKeyReusedException() {
        super(GatewayErrorCode.IDEMPOTENCY_KEY_REUSED,
                "idempotency key reused with a different fingerprint");
    }
}
