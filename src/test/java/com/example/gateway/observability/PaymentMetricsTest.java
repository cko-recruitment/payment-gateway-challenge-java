package com.example.gateway.observability;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.gateway.domain.PaymentStatus;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Metric contract tests.
 *
 * <p>Isolated by design: {@link PaymentMetrics} is exercised directly on a
 * {@link SimpleMeterRegistry}. Wiring the increment calls into {@code PaymentCommandService} is
 * covered by {@code PaymentCommandServiceTest}, so nothing here needs the service layer.
 */
class PaymentMetricsTest {

    private SimpleMeterRegistry meterRegistry;
    private PaymentMetrics paymentMetrics;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        paymentMetrics = new PaymentMetrics(meterRegistry);
    }

    @Test
    void recordsPaymentOutcomeWithStatusTag() {
        paymentMetrics.recordOutcome(PaymentStatus.AUTHORIZED);
        paymentMetrics.recordOutcome(PaymentStatus.AUTHORIZED);
        paymentMetrics.recordOutcome(PaymentStatus.UNKNOWN);

        assertThat(meterRegistry.get("payment.outcome").tag("status", "AUTHORIZED").counter().count())
                .isEqualTo(2.0);
        assertThat(meterRegistry.get("payment.outcome").tag("status", "UNKNOWN").counter().count())
                .isEqualTo(1.0);
    }

    @Test
    void recordsIdempotencyEventsWithResultTag() {
        paymentMetrics.recordIdempotencyEvent(PaymentMetrics.IdempotencyResult.ABSENT);
        paymentMetrics.recordIdempotencyEvent(PaymentMetrics.IdempotencyResult.MISMATCH);

        assertThat(meterRegistry.get("payment.idempotency.events").tag("result", "ABSENT")
                .counter().count()).isEqualTo(1.0);
        assertThat(meterRegistry.get("payment.idempotency.events").tag("result", "MISMATCH")
                .counter().count()).isEqualTo(1.0);
    }

    @Test
    void authorizationCodeNeverUsedAsMetricTag() {
        for (PaymentStatus status : PaymentStatus.values()) {
            paymentMetrics.recordOutcome(status);
        }
        for (PaymentMetrics.IdempotencyResult result : PaymentMetrics.IdempotencyResult.values()) {
            paymentMetrics.recordIdempotencyEvent(result);
        }

        assertThat(meterRegistry.getMeters()).isNotEmpty();
        for (Meter meter : meterRegistry.getMeters()) {
            List<String> tagKeys = meter.getId().getTags().stream().map(Tag::getKey).toList();
            assertThat(tagKeys)
                    .as("meter %s must not carry PCI or high-cardinality tags", meter.getId().getName())
                    .doesNotContain("authorizationCode", "cardNumberLastFour", "paymentId");
        }
    }
}
