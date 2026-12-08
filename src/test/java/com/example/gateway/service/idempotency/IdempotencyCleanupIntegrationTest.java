package com.example.gateway.service.idempotency;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.gateway.domain.GatewayErrorCode;
import com.example.gateway.domain.IdempotencyRecord;
import com.example.gateway.domain.Payment;
import com.example.gateway.domain.PaymentStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;

/**
 * Proves that the TTL sweep is actually wired, not just implemented.
 *
 * <p>INV-2 / SPEC 2.5: {@link IdempotencyService#cleanupExpired()} is annotated
 * {@code @Scheduled(fixedDelay = 60_000)}; that annotation does nothing without
 * {@code @EnableScheduling} on the application class. This test asserts two separate things:
 *
 * <ol>
 *   <li>the task is <em>registered</em> with Spring's scheduler (so it really fires in production),
 *       which is checked against the {@link ScheduledTaskHolder} beans instead of sleeping 60 s;</li>
 *   <li>when it runs, it removes expired slots and keeps permanent ({@code expiresAt == null}) ones.</li>
 * </ol>
 */
@SpringBootTest
class IdempotencyCleanupIntegrationTest {

    private static final String FINGERPRINT = "integration-fingerprint";

    @Autowired
    private IdempotencyService idempotencyService;

    @Autowired
    private IdempotencyStore idempotencyStore;

    @Autowired
    private List<ScheduledTaskHolder> scheduledTaskHolders;

    @Test
    void cleanupExpiredIsRegisteredWithTheScheduler() {
        boolean registered = scheduledTaskHolders.stream()
                .flatMap(holder -> holder.getScheduledTasks().stream())
                .map(ScheduledTask::toString)
                .anyMatch(description -> description.contains("IdempotencyService.cleanupExpired"));

        assertThat(registered)
                .as("@EnableScheduling must register IdempotencyService.cleanupExpired")
                .isTrue();
    }

    @Test
    void cleanupExpiredRemovesExpiredSlotsAndKeepsPermanentOnes() {
        Instant oneHourAgo = Instant.now().minus(Duration.ofHours(1));
        String expiredKey = "it-expired-" + UUID.randomUUID();
        String permanentKey = "it-permanent-" + UUID.randomUUID();

        // Stored directly through the store API: no reflection, and the record shape is the real one.
        idempotencyStore.putIfAbsent(expiredKey, new IdempotencyRecord(
                expiredKey, FINGERPRINT, IdempotencyRecord.State.PENDING, null,
                oneHourAgo, oneHourAgo, oneHourAgo.plus(Duration.ofMinutes(5))));
        idempotencyStore.putIfAbsent(permanentKey, new IdempotencyRecord(
                permanentKey, FINGERPRINT, IdempotencyRecord.State.COMPLETED, unknownPayment(),
                oneHourAgo, oneHourAgo, null));

        int removed = idempotencyService.cleanupExpired();

        assertThat(removed).isGreaterThanOrEqualTo(1);
        assertThat(idempotencyStore.find(expiredKey)).isEmpty();
        // INV-5: an UNKNOWN completion has expiresAt == null and must survive every sweep.
        assertThat(idempotencyStore.find(permanentKey)).isPresent();
    }

    private static Payment unknownPayment() {
        return new Payment(UUID.randomUUID(), PaymentStatus.UNKNOWN, GatewayErrorCode.PROCESSOR_UNCERTAIN,
                true, "4242", 12, 2030, "USD", 1000L, "it-ref", "merchant-a", null,
                Instant.now().minus(Duration.ofHours(1)));
    }
}
