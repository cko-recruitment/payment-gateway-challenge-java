package com.example.gateway.service.command;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.example.gateway.api.model.PaymentRequest;
import com.example.gateway.api.model.PaymentSource;
import com.example.gateway.domain.GatewayErrorCode;
import com.example.gateway.domain.Payment;
import com.example.gateway.domain.PaymentStatus;
import com.example.gateway.observability.PaymentMetrics;
import com.example.gateway.repository.PaymentRepository;
import com.example.gateway.routing.PaymentProcessor;
import com.example.gateway.routing.ProcessorRequest;
import com.example.gateway.routing.ProcessorResult;
import com.example.gateway.routing.RoutingEngine;
import com.example.gateway.service.idempotency.IdempotencyService;
import com.example.gateway.service.validation.PaymentRequestValidator;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * Unit tests for the write-path orchestration order (Charter 8.4).
 *
 * <p>Every collaborator is mocked: no Spring context, no simulator, no real store. The assertions
 * are about <em>ordering</em> and about which terminal response reaches
 * {@link IdempotencyService#markCompleted}, i.e. the INV-2 / INV-3 / INV-5 guarantees.
 */
@ExtendWith(MockitoExtension.class)
class PaymentCommandServiceTest {

    private static final String KEY = "idem-key-1";
    private static final String FINGERPRINT = "fingerprint-abc";
    private static final String MERCHANT_ACCOUNT = "merchant-a";
    private static final String REFERENCE_ID = "ref-1";
    private static final String PAN = "4242424242424242";
    private static final String LAST_FOUR = "4242";
    private static final long AMOUNT = 1000L;
    private static final String CURRENCY = "USD";
    private static final int EXPIRY_MONTH = 12;
    private static final int EXPIRY_YEAR = 2030;

    @Mock
    private IdempotencyService idempotencyService;

    @Mock
    private PaymentRequestValidator validator;

    @Mock
    private RoutingEngine routingEngine;

    @Mock
    private ProcessorInvoker processorInvoker;

    @Mock
    private PaymentRepository paymentRepository;

    @Mock
    private PaymentProcessor processor;

    private final PaymentRequest request = paymentRequest();

    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();

    private PaymentCommandService service() {
        return new PaymentCommandService(new PaymentCommandDependencies(
                idempotencyService, validator, routingEngine, processorInvoker,
                paymentRepository, new PaymentMetrics(meterRegistry)));
    }

    @Test
    void authorizesWhenProcessorReturnsAuthorized() {
        givenClaimedSlot(Optional.empty());
        givenRoutableProcessor(new ProcessorResult(PaymentStatus.AUTHORIZED, null, false, "auth-9"));

        Payment payment = service().process(request, KEY);

        assertThat(payment.status()).isEqualTo(PaymentStatus.AUTHORIZED);
        assertThat(payment.authorizationCode()).isEqualTo("auth-9");
        assertThat(payment.gatewayErrorCode()).isNull();
        assertThat(payment.retryable()).isFalse();
        // INV-1: the persisted aggregate carries the last four only, never the PAN.
        assertThat(payment.cardNumberLastFour()).isEqualTo(LAST_FOUR);
        assertThat(payment.amount()).isEqualTo(AMOUNT);
        assertThat(payment.currency()).isEqualTo(CURRENCY);
        assertThat(payment.referenceId()).isEqualTo(REFERENCE_ID);
        assertThat(payment.merchantAccount()).isEqualTo(MERCHANT_ACCOUNT);
        assertThat(payment.expiryMonth()).isEqualTo(EXPIRY_MONTH);
        assertThat(payment.expiryYear()).isEqualTo(EXPIRY_YEAR);

        verify(paymentRepository).save(argThat(saved -> LAST_FOUR.equals(saved.cardNumberLastFour())));
        verify(idempotencyService).markCompleted(KEY, FINGERPRINT, payment);
    }

    @Test
    void declinesWhenProcessorReturnsDeclined() {
        givenClaimedSlot(Optional.empty());
        givenRoutableProcessor(new ProcessorResult(PaymentStatus.DECLINED, null, false, null));

        Payment payment = service().process(request, KEY);

        assertThat(payment.status()).isEqualTo(PaymentStatus.DECLINED);
        assertThat(payment.gatewayErrorCode()).isNull();
        assertThat(payment.authorizationCode()).isNull();
        assertThat(payment.retryable()).isFalse();
        verify(idempotencyService).markCompleted(KEY, FINGERPRINT, payment);
    }

    @Test
    void validationFailureMarksCompletedRejectedAndDoesNotLeavePending() {
        givenClaimedSlot(Optional.empty());
        given(validator.validate(request)).willReturn(Optional.of(GatewayErrorCode.INVALID_REQUEST));

        Payment payment = service().process(request, KEY);

        assertThat(payment.status()).isEqualTo(PaymentStatus.REJECTED);
        assertThat(payment.gatewayErrorCode()).isEqualTo(GatewayErrorCode.INVALID_REQUEST);
        assertThat(payment.retryable()).isFalse();
        assertRejectedStored();
        // Nothing downstream may run for an invalid request, and the slot is never left PENDING.
        verifyNoInteractions(routingEngine, processorInvoker, paymentRepository);
    }

    @Test
    void noRouteMarksCompletedRejected() {
        givenClaimedSlot(Optional.empty());
        given(validator.validate(request)).willReturn(Optional.empty());
        given(routingEngine.select(MERCHANT_ACCOUNT)).willReturn(Optional.empty());

        Payment payment = service().process(request, KEY);

        assertThat(payment.status()).isEqualTo(PaymentStatus.REJECTED);
        assertThat(payment.gatewayErrorCode()).isEqualTo(GatewayErrorCode.INVALID_REQUEST);
        assertThat(payment.retryable()).isFalse();
        assertRejectedStored();
        verifyNoInteractions(processorInvoker, paymentRepository);
    }

    @Test
    void processorUnavailableMapsToUnknown() {
        assertUnknownOutcomeIsStored(GatewayErrorCode.PROCESSOR_UNAVAILABLE);
    }

    @Test
    void processorTimeoutMapsToUnknownAndStoresResponse() {
        assertUnknownOutcomeIsStored(GatewayErrorCode.PROCESSOR_TIMEOUT);
    }

    @Test
    void processorUncertainMapsToUnknownAndStoresResponse() {
        assertUnknownOutcomeIsStored(GatewayErrorCode.PROCESSOR_UNCERTAIN);
    }

    @Test
    void gatewayInternalErrorMapsToUnknownAndStoresResponse() {
        assertUnknownOutcomeIsStored(GatewayErrorCode.GATEWAY_INTERNAL_ERROR);
    }

    @Test
    void idempotencyCheckRunsBeforeValidation() {
        givenClaimedSlot(Optional.empty());
        givenRoutableProcessor(new ProcessorResult(PaymentStatus.AUTHORIZED, null, false, "auth-9"));

        service().process(request, KEY);

        // INV-2: the atomic claim must precede business validation, otherwise two concurrent
        // identical requests could both validate and both reach the processor.
        InOrder inOrder = inOrder(idempotencyService, validator);
        inOrder.verify(idempotencyService).checkAndMarkPending(any(), any());
        inOrder.verify(validator).validate(any());
    }

    @Test
    void validationSkippedWhenIdempotencyCompleted() {
        Payment stored = storedPayment();
        givenClaimedSlot(Optional.of(stored));

        Payment payment = service().process(request, KEY);

        assertThat(payment).isEqualTo(stored);
        // A COMPLETED slot is a replay: no validation, no routing, no processor call, no re-save.
        verifyNoInteractions(validator);
        verifyNoInteractions(routingEngine, processorInvoker, paymentRepository);
    }

    @Test
    void metricsCountersMoveOnAuthorizedFlow() {
        givenClaimedSlot(Optional.empty());
        givenRoutableProcessor(new ProcessorResult(PaymentStatus.AUTHORIZED, null, false, "auth-9"));

        service().process(request, KEY);

        // SPEC 11.1: the outcome counter and the idempotency counter must both move on a normal
        // authorized request - this is the wiring that PaymentMetricsTest (isolated) cannot prove.
        assertThat(meterRegistry.get("payment.outcome").tag("status", "AUTHORIZED").counter().count())
                .isEqualTo(1.0);
        assertThat(meterRegistry.get("payment.idempotency.events").tag("result", "ABSENT")
                .counter().count()).isEqualTo(1.0);
    }

    private void givenClaimedSlot(Optional<Payment> replay) {
        given(idempotencyService.fingerprint(
                any(), any(), anyLong(), any(), any(), any(), anyInt(), anyInt()))
                .willReturn(FINGERPRINT);
        given(idempotencyService.checkAndMarkPending(KEY, FINGERPRINT)).willReturn(replay);
    }

    private void givenRoutableProcessor(ProcessorResult result) {
        given(validator.validate(request)).willReturn(Optional.empty());
        given(routingEngine.select(MERCHANT_ACCOUNT)).willReturn(Optional.of(processor));
        given(processorInvoker.invoke(eq(processor), any(ProcessorRequest.class))).willReturn(result);
        given(paymentRepository.save(any(Payment.class)))
                .willAnswer(invocation -> invocation.getArgument(0));
    }

    private void assertRejectedStored() {
        verify(idempotencyService).markCompleted(eq(KEY), eq(FINGERPRINT), argThat(stored ->
                stored.status() == PaymentStatus.REJECTED
                        && stored.gatewayErrorCode() == GatewayErrorCode.INVALID_REQUEST
                        && !stored.retryable()));
    }

    private void assertUnknownOutcomeIsStored(GatewayErrorCode expectedCode) {
        givenClaimedSlot(Optional.empty());
        givenRoutableProcessor(new ProcessorResult(PaymentStatus.UNKNOWN, expectedCode, true, null));

        Payment payment = service().process(request, KEY);

        assertThat(payment.status()).isEqualTo(PaymentStatus.UNKNOWN);
        assertThat(payment.gatewayErrorCode()).isEqualTo(expectedCode);
        assertThat(payment.retryable()).isTrue();
        // INV-5: an uncertain outcome is stored as a COMPLETED slot, never left PENDING, so a
        // same-key retry replays it instead of hitting the processor again.
        verify(idempotencyService).markCompleted(eq(KEY), eq(FINGERPRINT), argThat(stored ->
                stored.status() == PaymentStatus.UNKNOWN
                        && stored.gatewayErrorCode() == expectedCode));
    }

    private static Payment storedPayment() {
        return new Payment(UUID.randomUUID(), PaymentStatus.AUTHORIZED, null, false, LAST_FOUR,
                EXPIRY_MONTH, EXPIRY_YEAR, CURRENCY, AMOUNT, REFERENCE_ID, MERCHANT_ACCOUNT,
                "auth-7", Instant.parse("2026-01-01T00:00:00Z"));
    }

    private static PaymentRequest paymentRequest() {
        PaymentSource source = new PaymentSource();
        source.setType(PaymentSource.TypeEnum.CARD);
        source.setCardNumber(PAN);
        source.setCvv("123");
        source.setExpiryMonth(EXPIRY_MONTH);
        source.setExpiryYear(EXPIRY_YEAR);

        PaymentRequest paymentRequest = new PaymentRequest();
        paymentRequest.setMerchantAccount(MERCHANT_ACCOUNT);
        paymentRequest.setReferenceId(REFERENCE_ID);
        paymentRequest.setAmount(AMOUNT);
        paymentRequest.setCurrency(CURRENCY);
        paymentRequest.setSource(source);
        return paymentRequest;
    }
}
