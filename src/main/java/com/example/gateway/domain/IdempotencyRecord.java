package com.example.gateway.domain;

import java.time.Instant;

/**
 * One idempotency slot, keyed by the client-supplied {@code Idempotency-Key}.
 *
 * <p>INV-2: the transition {@code PENDING -> COMPLETED} happens exactly once per key and the
 * {@code COMPLETED} response is replayed verbatim, including {@link PaymentStatus#UNKNOWN}.
 *
 * <p>INV-1: the {@code fingerprint} is a SHA-256 hex digest computed from fields that exclude
 * the full PAN and the CVV, so this record is PCI-free by construction.
 *
 * @param key            the raw idempotency key supplied by the client
 * @param fingerprint    SHA-256 hex of the canonical request fields (SPEC 2.2)
 * @param state          PENDING while in flight, COMPLETED once a response exists
 * @param storedResponse first and only response for this key, null while PENDING
 * @param createdAt      creation timestamp
 * @param updatedAt      last state transition timestamp
 * @param expiresAt      cleanup deadline; null means "keep forever" (UNKNOWN records)
 */
public record IdempotencyRecord(
        String key,
        String fingerprint,
        State state,
        Payment storedResponse,
        Instant createdAt,
        Instant updatedAt,
        Instant expiresAt
) {

    /** Lifecycle of an idempotency slot. */
    public enum State {
        /** The key is claimed and the request is being processed. */
        PENDING,
        /** A final API response has been produced and is stored. */
        COMPLETED
    }
}
