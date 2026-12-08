package com.example.gateway.exception;

import com.example.gateway.domain.GatewayErrorCode;

/** 409 / {@code IDEMPOTENCY_IN_PROGRESS}: the same key is still being processed (SPEC 2.4). */
public final class IdempotencyConflictException extends IdempotencyException {

    private static final long serialVersionUID = 1L;

    public IdempotencyConflictException() {
        super(GatewayErrorCode.IDEMPOTENCY_IN_PROGRESS,
                "an idempotent request with this key is in progress");
    }
}
