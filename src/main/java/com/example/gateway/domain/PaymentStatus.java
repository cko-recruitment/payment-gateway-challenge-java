package com.example.gateway.domain;

/**
 * Terminal payment outcome of a single authorization attempt.
 *
 * <p>Every value is terminal: this challenge never moves a payment out of its status.
 * {@code UNKNOWN} is terminal from the API point of view (INV-5) — a client that wants to
 * retry must use a brand new {@code Idempotency-Key}.
 *
 * <p>INV-1: this enum carries no card data.
 */
public enum PaymentStatus{
    /** Downstream gave a positive business conclusion. */
    AUTHORIZED,
    /** Downstream gave an explicit negative business conclusion. */
    DECLINED,
    /** The gateway itself refused the request; the request must be corrected. */
    REJECTED,
    /** The gateway could not reach a business conclusion; retry with a new key. */
    UNKNOWN
}
