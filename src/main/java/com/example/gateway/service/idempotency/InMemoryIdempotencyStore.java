package com.example.gateway.service.idempotency;

import com.example.gateway.domain.IdempotencyRecord;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.stereotype.Component;

/**
 * Single-instance in-memory {@link IdempotencyStore}.
 *
 * <p>INV-2: atomicity comes from {@link ConcurrentHashMap#putIfAbsent}; this class deliberately
 * adds no locking of its own, so the claim path stays a single atomic step and the service above
 * it cannot accidentally open a read-then-write window.
 *
 * <p>Not production-grade persistence by design (Charter section 2): a real deployment swaps this
 * for an idempotency table with a unique constraint, and nothing outside this class changes (INV-4).
 */
@Component
public class InMemoryIdempotencyStore implements IdempotencyStore {

    private final ConcurrentMap<String, IdempotencyRecord> slots = new ConcurrentHashMap<>();

    @Override
    public Optional<IdempotencyRecord> putIfAbsent(String key, IdempotencyRecord slot) {
        // Returns the existing slot when another caller already claimed the key - that caller is
        // the only one allowed to continue, and this one replays or conflicts.
        return Optional.ofNullable(slots.putIfAbsent(key, slot));
    }

    @Override
    public Optional<IdempotencyRecord> find(String key) {
        return Optional.ofNullable(slots.get(key));
    }

    @Override
    public boolean replaceIfPresent(IdempotencyRecord slot) {
        return slots.replace(slot.key(), slot) != null;
    }

    @Override
    public boolean removeIfSame(String key, IdempotencyRecord expected) {
        return slots.remove(key, expected);
    }

    @Override
    public Collection<IdempotencyRecord> findAll() {
        return List.copyOf(slots.values());
    }
}
