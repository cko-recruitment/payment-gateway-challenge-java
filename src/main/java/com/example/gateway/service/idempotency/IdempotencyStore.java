package com.example.gateway.service.idempotency;

import com.example.gateway.domain.IdempotencyRecord;
import java.util.Collection;
import java.util.Optional;

/**
 * Storage abstraction for idempotency slots (SPEC 2.3).
 *
 * <p>INV-2: {@link #putIfAbsent(String, IdempotencyRecord)} must be atomic - it is the single
 * point that decides which of two concurrent requests with the same key is allowed downstream.
 * An implementation that splits "read then write" would let both callers see {@code ABSENT}.
 *
 * <p>INV-1: slots hold a SHA-256 fingerprint and a PCI-free {@code Payment}; no raw PAN or CVV.
 */
public interface IdempotencyStore {

    /**
     * Atomically inserts {@code slot} unless the key is already taken.
     *
     * @return the slot that was already present, or empty when this caller won the claim
     */
    Optional<IdempotencyRecord> putIfAbsent(String key, IdempotencyRecord slot);

    /** @return the current slot for {@code key}, if any */
    Optional<IdempotencyRecord> find(String key);

    /**
     * Overwrites an existing slot. Conditional on presence so a slot swept by the TTL cleaner
     * can never be resurrected by a late completion.
     *
     * @return {@code true} when the slot existed and was replaced
     */
    boolean replaceIfPresent(IdempotencyRecord slot);

    /** Removes {@code key} only if it still maps to {@code expected}. */
    boolean removeIfSame(String key, IdempotencyRecord expected);

    /** Snapshot of all slots, for the TTL sweep. */
    Collection<IdempotencyRecord> findAll();
}
