package com.example.gateway.service.command;

import com.example.gateway.api.model.PaymentRequest;
import com.example.gateway.api.model.PaymentSource;
import com.example.gateway.domain.GatewayErrorCode;
import com.example.gateway.domain.Payment;
import com.example.gateway.domain.PaymentStatus;
import com.example.gateway.exception.IdempotencyConflictException;
import com.example.gateway.exception.IdempotencyKeyReusedException;
import com.example.gateway.observability.PaymentMetrics;
import com.example.gateway.observability.PaymentMetrics.IdempotencyResult;
import com.example.gateway.repository.PaymentRepository;
import com.example.gateway.routing.PaymentProcessor;
import com.example.gateway.routing.ProcessorRequest;
import com.example.gateway.routing.ProcessorResult;
import com.example.gateway.routing.RoutingEngine;
import com.example.gateway.service.idempotency.IdempotencyService;
import com.example.gateway.service.validation.PaymentRequestValidator;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Orchestrates the authorization write path in the order fixed by Charter 8.4.
 *
 * <p>INV-2: the idempotency claim happens before business validation, so a duplicated request is
 * stopped at the slot instead of being validated (and charged) twice, and a {@code COMPLETED} slot
 * is replayed without touching the validator or the processor.
 *
 * <p>INV-3: no downstream code ever appears here - the processor result is already gateway
 * vocabulary, and {@code ProcessorInvoker} owns exception translation.
 *
 * <p>INV-5: every terminal outcome, including {@code REJECTED} and {@code UNKNOWN}, is written back
 * through {@code markCompleted}; no slot is left {@code PENDING}.
 *
 * <p>PCI: the raw PAN and CVV live only inside {@link #processorRequestOf} and the
 * {@link ProcessorRequest} it builds. The persisted aggregate keeps the last four digits only.
 */
@Service
public class PaymentCommandService {

    /** Number of trailing PAN digits that survive the processor call (INV-1). */
    private static final int LAST_FOUR_LENGTH = 4;

    private final IdempotencyService idempotencyService;
    private final PaymentRequestValidator validator;
    private final RoutingEngine routingEngine;
    private final ProcessorInvoker processorInvoker;
    private final PaymentRepository paymentRepository;
    private final PaymentMetrics paymentMetrics;

    public PaymentCommandService(PaymentCommandDependencies dependencies) {
        this.idempotencyService = dependencies.idempotencyService();
        this.validator = dependencies.validator();
        this.routingEngine = dependencies.routingEngine();
        this.processorInvoker = dependencies.processorInvoker();
        this.paymentRepository = dependencies.paymentRepository();
        this.paymentMetrics = dependencies.paymentMetrics();
    }


    /**
     * Runs the authorization write path for one request.
     *
     * @param request        schema-valid request (the controller already ran {@code @Valid})
     * @param idempotencyKey client-supplied key
     * @return the terminal payment aggregate, ready to be rendered as the API response
     */
    public Payment process(PaymentRequest request, String idempotencyKey) {
        String fingerprint = fingerprintOf(request);

        // INV-2: claim the slot before validating. A concurrent duplicate must be rejected at the
        // slot, and a COMPLETED slot must replay without running validation or the processor again.
        Optional<Payment> replay;
        try {
            replay = idempotencyService.checkAndMarkPending(idempotencyKey, fingerprint);
        } catch (IdempotencyConflictException pending) {
            // Metric first: the decision is made even though the request ends in a 409.
            paymentMetrics.recordIdempotencyEvent(IdempotencyResult.PENDING);
            throw pending;
        } catch (IdempotencyKeyReusedException mismatched) {
            paymentMetrics.recordIdempotencyEvent(IdempotencyResult.MISMATCH);
            throw mismatched;
        }
        if (replay.isPresent()) {
            paymentMetrics.recordIdempotencyEvent(IdempotencyResult.COMPLETED);
            return replay.get();
        }
        paymentMetrics.recordIdempotencyEvent(IdempotencyResult.ABSENT);

        if (validator.validate(request).isPresent()) {
            // A gateway-side refusal is cached like any other terminal result, otherwise the same
            // key could re-run validation (and hit the processor later) forever.
            return completeAsRejected(idempotencyKey, fingerprint, request);
        }

        Optional<PaymentProcessor> routed = routingEngine.select(request.getMerchantAccount());
        if (routed.isEmpty()) {
            return completeAsRejected(idempotencyKey, fingerprint, request);
        }

        ProcessorResult processorResult =
                processorInvoker.invoke(routed.get(), processorRequestOf(request));

        Payment payment = paymentRepository.save(toPayment(processorResult, request));
        paymentMetrics.recordOutcome(payment.status());
        idempotencyService.markCompleted(idempotencyKey, fingerprint, payment);
        return payment;
    }

    private String fingerprintOf(PaymentRequest request) {
        PaymentSource source = request.getSource();
        // INV-1: only the last four digits reach the fingerprint - never the full PAN, never the CVV.
        return idempotencyService.fingerprint(
                request.getReferenceId(),
                request.getMerchantAccount(),
                request.getAmount(),
                request.getCurrency(),
                source.getType().getValue(),
                lastFour(source.getCardNumber()),
                source.getExpiryMonth(),
                source.getExpiryYear());
    }

    // PCI-BOUNDARY: the only place where raw PAN/CVV cross into the processor package.
    private ProcessorRequest processorRequestOf(PaymentRequest request) {
        PaymentSource source = request.getSource();
        return new ProcessorRequest(
                source.getCardNumber(),
                source.getCvv(),
                source.getExpiryMonth(),
                source.getExpiryYear(),
                request.getCurrency(),
                request.getAmount(),
                request.getMerchantAccount(),
                request.getReferenceId());
    }

    private Payment toPayment(ProcessorResult processorResult, PaymentRequest request) {
        PaymentSource source = request.getSource();
        return new Payment(
                UUID.randomUUID(),
                processorResult.status(),
                processorResult.gatewayErrorCode(),
                processorResult.retryable(),
                lastFour(source.getCardNumber()),
                source.getExpiryMonth(),
                source.getExpiryYear(),
                request.getCurrency(),
                request.getAmount(),
                request.getReferenceId(),
                request.getMerchantAccount(),
                processorResult.authorizationCode(),
                Instant.now());
    }

    private Payment completeAsRejected(String idempotencyKey, String fingerprint, PaymentRequest request) {
        PaymentSource source = request.getSource();
        // REJECTED is a gateway decision: the merchant must fix the request, so it is never
        // retryable and deliberately not persisted (there is no authorization to reconcile).
        Payment rejected = new Payment(
                UUID.randomUUID(),
                PaymentStatus.REJECTED,
                GatewayErrorCode.INVALID_REQUEST,
                false,
                lastFour(source.getCardNumber()),
                source.getExpiryMonth(),
                source.getExpiryYear(),
                request.getCurrency(),
                request.getAmount(),
                request.getReferenceId(),
                request.getMerchantAccount(),
                null,
                Instant.now());
        idempotencyService.markCompleted(idempotencyKey, fingerprint, rejected);
        paymentMetrics.recordOutcome(PaymentStatus.REJECTED);
        return rejected;
    }

    private static String lastFour(String pan) {
        if (pan == null || pan.length() <= LAST_FOUR_LENGTH) {
            return pan;
        }
        return pan.substring(pan.length() - LAST_FOUR_LENGTH);
    }
}
