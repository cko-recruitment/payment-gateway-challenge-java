package com.example.gateway.service.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.gateway.domain.GatewayErrorCode;
import com.example.gateway.domain.IdempotencyRecord;
import com.example.gateway.domain.Payment;
import com.example.gateway.domain.PaymentStatus;
import com.example.gateway.exception.IdempotencyConflictException;
import com.example.gateway.exception.IdempotencyException;
import com.example.gateway.exception.IdempotencyKeyReusedException;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link IdempotencyService} and {@link InMemoryIdempotencyStore}.
 *
 * <p>No Spring context and no processor: the store is a plain in-memory map and time is a fixed
 * {@link Clock}, so the TTL boundaries are asserted without sleeping (SPEC 2.5).
 */
class IdempotencyServiceTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final String KEY = "idem-key-1";
    private static final String REFERENCE_ID = "ref-1";
    private static final String MERCHANT_ACCOUNT = "merchant-a";
    private static final long AMOUNT = 1000L;
    private static final String CURRENCY = "USD";
    private static final String TYPE = "card";
    private static final String LAST_FOUR = "4242";
    private static final int EXPIRY_MONTH = 12;
    private static final int EXPIRY_YEAR = 2030;

    private final InMemoryIdempotencyStore store = new InMemoryIdempotencyStore();
    private final IdempotencyService service =
            IdempotencyService.withClock(store, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void absentKeyIsAtomicallyMarkedPending() {
        String fingerprint = fingerprint(REFERENCE_ID, CURRENCY);

        Optional<Payment> replay = service.checkAndMarkPending(KEY, fingerprint);

        assertThat(replay).isEmpty();
        IdempotencyRecord claimed = store.find(KEY).orElseThrow();
        assertThat(claimed.state()).isEqualTo(IdempotencyRecord.State.PENDING);
        assertThat(claimed.fingerprint()).isEqualTo(fingerprint);
        assertThat(claimed.storedResponse()).isNull();
        assertThat(claimed.createdAt()).isEqualTo(NOW);
        assertThat(claimed.expiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(5)));
    }

    @Test
    void pendingKeyThrowsConflict() {
        String fingerprint = fingerprint(REFERENCE_ID, CURRENCY);
        service.checkAndMarkPending(KEY, fingerprint);

        assertThatThrownBy(() -> service.checkAndMarkPending(KEY, fingerprint))
                .isInstanceOf(IdempotencyConflictException.class)
                .satisfies(thrown -> assertThat(
                        ((IdempotencyException) thrown).gatewayErrorCode())
                        .isEqualTo(GatewayErrorCode.IDEMPOTENCY_IN_PROGRESS));
        assertThat(GatewayErrorCode.IDEMPOTENCY_IN_PROGRESS.isRetryable()).isTrue();
        assertThat(store.find(KEY).orElseThrow().state()).isEqualTo(IdempotencyRecord.State.PENDING);
    }

    @Test
    void completedSameFingerprintReturnsStoredResponse() {
        String fingerprint = fingerprint(REFERENCE_ID, CURRENCY);
        Payment authorized = payment(PaymentStatus.AUTHORIZED, null);
        service.checkAndMarkPending(KEY, fingerprint);
        service.markCompleted(KEY, fingerprint, authorized);

        Optional<Payment> replay = service.checkAndMarkPending(KEY, fingerprint);

        assertThat(replay).contains(authorized);
        IdempotencyRecord completed = store.find(KEY).orElseThrow();
        assertThat(completed.state()).isEqualTo(IdempotencyRecord.State.COMPLETED);
        assertThat(completed.storedResponse()).isEqualTo(authorized);
        assertThat(completed.createdAt()).isEqualTo(NOW);
        assertThat(completed.expiresAt()).isEqualTo(NOW.plus(Duration.ofHours(24)));
    }

    @Test
    void completedDifferentFingerprintThrowsUnprocessable() {
        String fingerprint = fingerprint(REFERENCE_ID, CURRENCY);
        service.checkAndMarkPending(KEY, fingerprint);
        service.markCompleted(KEY, fingerprint, payment(PaymentStatus.AUTHORIZED, null));

        String otherFingerprint = fingerprint("ref-2", CURRENCY);

        assertThatThrownBy(() -> service.checkAndMarkPending(KEY, otherFingerprint))
                .isInstanceOf(IdempotencyKeyReusedException.class)
                .satisfies(thrown -> assertThat(
                        ((IdempotencyException) thrown).gatewayErrorCode())
                        .isEqualTo(GatewayErrorCode.IDEMPOTENCY_KEY_REUSED));
        assertThat(GatewayErrorCode.IDEMPOTENCY_KEY_REUSED.isRetryable()).isFalse();
        // The first result is never silently replaced by the conflicting one.
        assertThat(store.find(KEY).orElseThrow().fingerprint()).isEqualTo(fingerprint);
    }

    @Test
    void fingerprintIgnoresCvv() {
        // SPEC 2.2: the digest is a function of exactly these eight fields, in this order, joined
        // by '|'. The CVV has no slot in the canonical string and no parameter that could carry
        // it, so it cannot influence the persisted fingerprint (INV-1).
        String expected = sha256Hex("ref-1|merchant-a|1000|USD|card|4242|12|2030");

        assertThat(fingerprint(REFERENCE_ID, CURRENCY)).isEqualTo(expected);
    }

    @Test
    void fingerprintChangesWithReferenceId() {
        assertThat(fingerprint("ref-1", CURRENCY)).isNotEqualTo(fingerprint("ref-2", CURRENCY));
    }

    @Test
    void fingerprintChangesWithCurrency() {
        // Normalisation per SPEC 2.2: trim then upper-case, so casing/spacing cannot fork a key.
        assertThat(fingerprint(REFERENCE_ID, " usd ")).isEqualTo(fingerprint(REFERENCE_ID, "USD"));
        // A different currency is a different business request.
        assertThat(fingerprint(REFERENCE_ID, "USD")).isNotEqualTo(fingerprint(REFERENCE_ID, "EUR"));
    }

    @Test
    void cleanupRemovesExpiredPendingRecord() {
        String fingerprint = fingerprint(REFERENCE_ID, CURRENCY);
        service.checkAndMarkPending("expired-pending", fingerprint);
        service.checkAndMarkPending("completed-definite", fingerprint);
        service.markCompleted("completed-definite", fingerprint, payment(PaymentStatus.AUTHORIZED, null));
        service.checkAndMarkPending("completed-unknown", fingerprint);
        service.markCompleted("completed-unknown", fingerprint,
                payment(PaymentStatus.UNKNOWN, GatewayErrorCode.PROCESSOR_UNCERTAIN));

        // SPEC 2.5: 5 minutes for PENDING, 24 hours for a definite COMPLETED, forever for UNKNOWN.
        assertThat(store.find("expired-pending").orElseThrow().expiresAt())
                .isEqualTo(NOW.plus(Duration.ofMinutes(5)));
        assertThat(store.find("completed-definite").orElseThrow().expiresAt())
                .isEqualTo(NOW.plus(Duration.ofHours(24)));
        assertThat(store.find("completed-unknown").orElseThrow().expiresAt()).isNull();

        IdempotencyService sixMinutesLater = IdempotencyService.withClock(
                store, Clock.fixed(NOW.plus(Duration.ofMinutes(6)), ZoneOffset.UTC));

        assertThat(sixMinutesLater.cleanupExpired()).isEqualTo(1);
        assertThat(store.find("expired-pending")).isEmpty();
        assertThat(store.find("completed-definite")).isPresent();
        assertThat(store.find("completed-unknown")).isPresent();

        IdempotencyService nextDay = IdempotencyService.withClock(
                store, Clock.fixed(NOW.plus(Duration.ofHours(25)), ZoneOffset.UTC));

        assertThat(nextDay.cleanupExpired()).isEqualTo(1);
        assertThat(store.find("completed-definite")).isEmpty();
        // INV-5: the UNKNOWN slot is permanent, so a same-key retry keeps replaying it.
        assertThat(store.find("completed-unknown").orElseThrow().state())
                .isEqualTo(IdempotencyRecord.State.COMPLETED);
    }

    @Test
    void fingerprintSignatureDoesNotAcceptCvv() {
        List<Method> candidates = Arrays.stream(IdempotencyService.class.getDeclaredMethods())
                .filter(method -> "fingerprint".equals(method.getName()))
                .toList();

        assertThat(candidates).hasSize(1);
        Parameter[] parameters = candidates.get(0).getParameters();

        // INV-1: neither the CVV nor the full PAN can be expressed as an argument.
        assertThat(Arrays.stream(parameters).map(Parameter::getName).toList())
                .doesNotContain("cvv", "cardNumber");
        // The signature is pinned: reordering or widening it would break the fingerprint contract.
        assertThat(Arrays.stream(parameters).map(Parameter::getType).toList())
                .containsExactly(String.class, String.class, long.class, String.class,
                        String.class, String.class, int.class, int.class);
    }

    @Test
    void concurrentClaimsAllowExactlyOneWinner() throws Exception {
        String fingerprint = fingerprint(REFERENCE_ID, CURRENCY);
        CountDownLatch startTogether = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(2);
        AtomicInteger winners = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();
        List<Throwable> unexpected = Collections.synchronizedList(new ArrayList<>());

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            for (int i = 0; i < 2; i++) {
                pool.submit(() -> {
                    try {
                        startTogether.await();
                        if (service.checkAndMarkPending(KEY, fingerprint).isEmpty()) {
                            winners.incrementAndGet();
                        }
                    } catch (IdempotencyConflictException conflict) {
                        conflicts.incrementAndGet();
                    } catch (Throwable other) {
                        unexpected.add(other);
                    } finally {
                        finished.countDown();
                    }
                });
            }
            startTogether.countDown();
            assertThat(finished.await(5, TimeUnit.SECONDS)).isTrue();
        }

        assertThat(unexpected).isEmpty();
        // INV-2: the putIfAbsent claim admits exactly one caller downstream.
        assertThat(winners.get()).isEqualTo(1);
        assertThat(conflicts.get()).isEqualTo(1);
        assertThat(store.find(KEY).orElseThrow().state()).isEqualTo(IdempotencyRecord.State.PENDING);
    }

    private String fingerprint(String referenceId, String currency) {
        return service.fingerprint(referenceId, MERCHANT_ACCOUNT, AMOUNT, currency, TYPE, LAST_FOUR,
                EXPIRY_MONTH, EXPIRY_YEAR);
    }

    private Payment payment(PaymentStatus status, GatewayErrorCode gatewayErrorCode) {
        return new Payment(
                UUID.randomUUID(),
                status,
                gatewayErrorCode,
                gatewayErrorCode != null && gatewayErrorCode.isRetryable(),
                LAST_FOUR,
                EXPIRY_MONTH,
                EXPIRY_YEAR,
                CURRENCY,
                AMOUNT,
                REFERENCE_ID,
                MERCHANT_ACCOUNT,
                status == PaymentStatus.AUTHORIZED ? "auth-1" : null,
                NOW);
    }

    private static String sha256Hex(String canonical) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 must be available", impossible);
        }
    }
}
