package com.example.gateway.exception;

import java.util.UUID;

/**
 * Read-path 404 signal: no payment exists for the requested id.
 *
 * <p>INV-1: carries only the payment id (a UUID), never request data, so its message is safe even
 * if a log line ever renders it.
 */
public final class PaymentNotFoundException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public PaymentNotFoundException(UUID paymentId) {
        super("no payment found for id " + paymentId);
    }
}
