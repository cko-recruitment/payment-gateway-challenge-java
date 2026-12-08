package com.example.gateway.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.gateway.api.model.PaymentResponse;
import com.example.gateway.domain.GatewayErrorCode;
import com.example.gateway.domain.Payment;
import com.example.gateway.domain.PaymentStatus;
import com.example.gateway.exception.InvalidRequestException;
import com.example.gateway.exception.UncertainOutcomeException;
import java.lang.reflect.Field;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * Unit tests for the one class where domain meets the transport contract: pure JUnit, no Spring,
 * no MockMvc.
 */
class PaymentApiMapperTest {

    private static final UUID PAYMENT_ID = UUID.fromString("8b2f1a34-5c6d-4e7f-9a0b-1c2d3e4f5a6b");
    private static final Instant CREATED_AT = Instant.parse("2026-01-01T10:15:30Z");
    private static final String LAST_FOUR = "4291";

    private final PaymentApiMapper mapper = new PaymentApiMapper();

    // ---------------------------------------------------------------- toDto: pure data mapping

    @Test
    void toDtoMapsAuthorizedPaymentWithAuthorizationCode() {
        PaymentResponse response = mapper.toDto(
                payment(PaymentStatus.AUTHORIZED, null, false, "auth-9"));

        assertThat(response.getId()).isEqualTo(PAYMENT_ID);
        assertThat(response.getStatus()).isEqualTo(PaymentResponse.StatusEnum.AUTHORIZED);
        assertThat(response.getAuthorizationCode().get()).isEqualTo("auth-9");
        assertThat(response.getRetryable()).isFalse();
        assertThat(response.getGatewayErrorCode().isPresent()).isTrue();
        assertThat(response.getGatewayErrorCode().get()).isNull();
        assertThat(response.getCreatedAt()).isEqualTo(CREATED_AT.atOffset(ZoneOffset.UTC));
    }

    @Test
    void toDtoMapsDeclinedPaymentWithoutAuthorizationCode() {
        PaymentResponse response = mapper.toDto(payment(PaymentStatus.DECLINED, null, false, null));

        assertThat(response.getStatus()).isEqualTo(PaymentResponse.StatusEnum.DECLINED);
        assertThat(response.getAuthorizationCode().get()).isNull();
    }

    @Test
    void toDtoMapsRejectedPaymentWithInvalidRequestCode() {
        PaymentResponse response = mapper.toDto(
                payment(PaymentStatus.REJECTED, GatewayErrorCode.INVALID_REQUEST, false, null));

        assertThat(response.getStatus()).isEqualTo(PaymentResponse.StatusEnum.REJECTED);
        assertThat(response.getGatewayErrorCode().get()).isEqualTo("INVALID_REQUEST");
        assertThat(response.getAuthorizationCode().get()).isNull();
    }

    @Test
    void dtoCannotCarryCardData() {
        List<String> fieldNames = Arrays.stream(PaymentResponse.class.getDeclaredFields())
                .map(Field::getName)
                .toList();

        // INV-1: the DTO physically cannot express a PAN or a CVV; only the fragment survives.
        assertThat(fieldNames).doesNotContain("cardNumber", "cvv");
        assertThat(fieldNames).contains("cardNumberLastFour");
        assertThat(mapper.toDto(payment(PaymentStatus.AUTHORIZED, null, false, "auth-9"))
                .getCardNumberLastFour()).isEqualTo(LAST_FOUR);
    }

    // ------------------------------------------------- toHttpResponse: the status decision table

    @Test
    void toHttpResponseReturnsCreatedForAuthorizedPayment() {
        ResponseEntity<PaymentResponse> response = mapper.toHttpResponse(
                payment(PaymentStatus.AUTHORIZED, null, false, "auth-9"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getHeaders().getContentType()).hasToString("application/json");
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getStatus()).isEqualTo(PaymentResponse.StatusEnum.AUTHORIZED);
        assertThat(response.getBody().getAuthorizationCode().get()).isEqualTo("auth-9");
    }

    @Test
    void toHttpResponseReturnsCreatedForDeclinedPayment() {
        ResponseEntity<PaymentResponse> response = mapper.toHttpResponse(
                payment(PaymentStatus.DECLINED, null, false, null));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getStatus()).isEqualTo(PaymentResponse.StatusEnum.DECLINED);
    }

    @Test
    void toHttpResponseThrowsInvalidRequestForRejectedPayment() {
        Payment rejected = payment(PaymentStatus.REJECTED, GatewayErrorCode.INVALID_REQUEST, false, null);

        assertThatThrownBy(() -> mapper.toHttpResponse(rejected))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void toHttpResponseThrowsUncertainOutcomeForUnknownPayment() {
        Payment unknown = payment(PaymentStatus.UNKNOWN, GatewayErrorCode.PROCESSOR_TIMEOUT, true, null);

        assertThatThrownBy(() -> mapper.toHttpResponse(unknown))
                .isInstanceOf(UncertainOutcomeException.class)
                .satisfies(thrown -> assertThat(((UncertainOutcomeException) thrown).gatewayErrorCode())
                        .isEqualTo(GatewayErrorCode.PROCESSOR_TIMEOUT));
    }

    @Test
    void toHttpResponseFallsBackToInternalErrorWhenUnknownHasNoCode() {
        Payment unknown = payment(PaymentStatus.UNKNOWN, null, true, null);

        assertThatThrownBy(() -> mapper.toHttpResponse(unknown))
                .isInstanceOf(UncertainOutcomeException.class)
                .satisfies(thrown -> assertThat(((UncertainOutcomeException) thrown).gatewayErrorCode())
                        .isEqualTo(GatewayErrorCode.GATEWAY_INTERNAL_ERROR));
    }

    private static Payment payment(PaymentStatus status, GatewayErrorCode gatewayErrorCode,
                                   boolean retryable, String authorizationCode) {
        return new Payment(PAYMENT_ID, status, gatewayErrorCode, retryable, LAST_FOUR,
                12, 2030, "USD", 1000L, "ref-1", "merchant-a", authorizationCode, CREATED_AT);
    }
}
