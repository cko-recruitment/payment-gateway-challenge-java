package com.example.gateway.exception;

/**
 * The gateway itself refused the request before any processor was involved.
 *
 * <p>Maps to {@code REJECTED / INVALID_REQUEST / 400} (SPEC 3.3, SPEC 3.5). Carries no payload -
 * in particular no field values from the request - because a validation failure must never echo
 * the offending data (INV-3, SPEC 9).
 */
public class InvalidRequestException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public InvalidRequestException() {
        super("the request was rejected by the gateway");
    }
}
