package com.example.gateway.observability;

import com.example.gateway.domain.PaymentStatus;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * Business metrics of the gateway (SPEC 11.1).
 *
 * <p>INV-1: the only tag values are enum names ({@code status}, {@code result}), so cardinality is
 * bounded by the domain, not by traffic. High-cardinality identifiers (payment id, card fragments)
 * and business secrets (acquirer references) are never used as tag keys: a counter tagged with any
 * of those would be both a memory leak and a data-exposure path.
 */
@Component
public class PaymentMetrics {

    static final String OUTCOME_METRIC = "payment.outcome";

    static final String IDEMPOTENCY_METRIC = "payment.idempotency.events";

    private static final String STATUS_TAG = "status";

    private static final String RESULT_TAG = "result";

    /** Outcome of an idempotency check (SPEC 2.4); the {@code result} tag domain. */
    public enum IdempotencyResult {
        ABSENT,
        PENDING,
        COMPLETED,
        MISMATCH
    }

    private final MeterRegistry meterRegistry;

    public PaymentMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    /**
     * Records one terminal payment outcome.
     *
     * @param status terminal status: AUTHORIZED / DECLINED / REJECTED / UNKNOWN
     */
    public void recordOutcome(PaymentStatus status) {
        Counter.builder(OUTCOME_METRIC)
                .tag(STATUS_TAG, status.name())
                .register(meterRegistry)
                .increment();
    }

    /**
     * Records one idempotency decision.
     *
     * @param result ABSENT / PENDING / COMPLETED / MISMATCH
     */
    public void recordIdempotencyEvent(IdempotencyResult result) {
        Counter.builder(IDEMPOTENCY_METRIC)
                .tag(RESULT_TAG, result.name())
                .register(meterRegistry)
                .increment();
    }
}
