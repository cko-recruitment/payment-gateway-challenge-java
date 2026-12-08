package com.example.gateway.service.idempotency;

import com.example.gateway.domain.IdempotencyRecord;
import com.example.gateway.domain.Payment;
import com.example.gateway.domain.PaymentStatus;
import com.example.gateway.exception.IdempotencyConflictException;
import com.example.gateway.exception.IdempotencyKeyReusedException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Fingerprinting, slot claiming and TTL bookkeeping for {@code Idempotency-Key} requests.
 *
 * <p>INV-2: {@link #checkAndMarkPending(String, String)} claims the slot atomically, so a
 * {@code PENDING} key can never reach the processor a second time, and a {@code COMPLETED} key
 * replays the first response instead of re-executing.
 *
 * <p>INV-5: {@code UNKNOWN} completions are stored with {@code expiresAt == null} and therefore
 * survive the sweep forever - the client must present a new key to retry.
 *
 * <p>INV-1: {@link #fingerprint} takes no CVV and no full PAN, so the digest that is persisted
 * cannot contain card holder data.
 */
@Service
public class IdempotencyService {

    /** PENDING slots are swept after this window. */
    private static final Duration PENDING_TTL = Duration.ofMinutes(5);

    /** COMPLETED slots carrying a definite status are kept for a day. */
    private static final Duration COMPLETED_TTL = Duration.ofHours(24);

    private static final Logger LOG = LoggerFactory.getLogger(IdempotencyService.class);

    private static final String FIELD_SEPARATOR = "|";

    private final IdempotencyStore store;
    private final Clock clock;

    @Autowired
    public IdempotencyService(IdempotencyStore store) {
        this(store, Clock.systemUTC());
    }

    private IdempotencyService(IdempotencyStore store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    /** Test seam: a deterministic clock keeps the TTL boundaries assertable without sleeping. */
    static IdempotencyService withClock(IdempotencyStore store, Clock clock) {
        return new IdempotencyService(store, clock);
    }

    /**
     * SHA-256 hex over the canonical request string: the eight fields below, trimmed and joined.
     *
     * <p>INV-1: there is intentionally no {@code cvv} and no full {@code cardNumber} parameter -
     * CVV is SAD and must never enter a persisted value, and last-four plus expiry already identify
     * the card for key-reuse detection (a different order carries a different {@code referenceId}).
     */
    public String fingerprint(String referenceId, String merchantAccount, long amount, String currency,
                              String type, String cardNumberLastFour, int expiryMonth, int expiryYear) {
        // Field order is part of the contract: reordering it would silently invalidate every
        // fingerprint already stored under a live key, turning replays into spurious 422s.
        String canonical = String.join(FIELD_SEPARATOR,
                normalise(referenceId),
                normalise(merchantAccount),
                Long.toString(amount),
                normalise(currency).toUpperCase(Locale.ROOT),
                normalise(type),
                normalise(cardNumberLastFour),
                Integer.toString(expiryMonth),
                Integer.toString(expiryYear));

        return sha256Hex(canonical);
    }

    /**
     * Claims the slot for {@code key} and reports whether a previous response must be replayed.
     *
     * @return empty when the caller won the claim and must process the payment (ABSENT);
     *         the stored payment when this key already completed (COMPLETED)
     * @throws IdempotencyConflictException  when the same key is still in flight (PENDING, 409)
     * @throws IdempotencyKeyReusedException when the key carries a different fingerprint (422)
     */
    public Optional<Payment> checkAndMarkPending(String key, String fingerprint) {
        Instant now = clock.instant();
        IdempotencyRecord claim = new IdempotencyRecord(
                key, fingerprint, IdempotencyRecord.State.PENDING, null,
                now, now, now.plus(PENDING_TTL));

        // INV-2: claim and inspect are one atomic step, so two concurrent requests under the same
        // key can never both observe ABSENT and both reach the processor.
        Optional<IdempotencyRecord> existing = store.putIfAbsent(key, claim);
        if (existing.isEmpty()) {
            return Optional.empty();
        }

        IdempotencyRecord slot = existing.get();
        if (slot.state() == IdempotencyRecord.State.PENDING) {
            // State is checked before the fingerprint: an in-flight request has no final result to
            // compare against, and a PENDING slot is always a 409 regardless of the payload.
            throw new IdempotencyConflictException();
        }
        if (!slot.fingerprint().equals(fingerprint)) {
            throw new IdempotencyKeyReusedException();
        }
        // COMPLETED slots always hold their first response; replaying it - including a stored
        // UNKNOWN - is the point of the slot (INV-5).
        return Optional.of(slot.storedResponse());
    }

    /**
     * Stores the terminal result so later retries replay it instead of re-executing.
     *
     * <p>INV-5: a {@code UNKNOWN} payment is stored permanently ({@code expiresAt == null}).
     */
    public void markCompleted(String key, String fingerprint, Payment payment) {
        Objects.requireNonNull(payment, "payment must not be null");
        IdempotencyRecord pending = store.find(key).orElseThrow(
                () -> new IllegalStateException("no idempotency slot claimed for key " + key));

        Instant now = clock.instant();
        // INV-5: UNKNOWN has no expiry - keeping it out of the sweep is what stops a same-key retry
        // from reaching the processor again after an uncertain outcome.
        Instant expiresAt = payment.status() == PaymentStatus.UNKNOWN
                ? null
                : now.plus(COMPLETED_TTL);

        IdempotencyRecord completed = new IdempotencyRecord(
                key, fingerprint, IdempotencyRecord.State.COMPLETED, payment,
                pending.createdAt(), now, expiresAt);

        if (!store.replaceIfPresent(completed)) {
            // The slot was swept between claim and completion; writing it back would resurrect a
            // record the TTL contract already retired.
            throw new IllegalStateException("idempotency slot vanished before completion for key " + key);
        }
    }

    /**
     * Sweeps slots whose deadline has passed; permanent ({@code expiresAt == null}) slots stay.
     *
     * @return the number of slots removed
     */
    @Scheduled(fixedDelay = 60_000)
    public int cleanupExpired() {
        Instant now = clock.instant();
        int removed = 0;
        for (IdempotencyRecord slot : store.findAll()) {
            Instant expiresAt = slot.expiresAt();
            if (expiresAt != null && expiresAt.isBefore(now) && store.removeIfSame(slot.key(), slot)) {
                removed++;
            }
        }
        if (removed > 0) {
            LOG.debug("Swept {} expired idempotency slots", removed);
        }
        return removed;
    }

    private static String normalise(String value) {
        // Missing optional fields become empty strings so the separator positions stay stable.
        return value == null ? "" : value.trim();
    }

    private static String sha256Hex(String canonical) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 must be available in every JVM", impossible);
        }
    }
}
