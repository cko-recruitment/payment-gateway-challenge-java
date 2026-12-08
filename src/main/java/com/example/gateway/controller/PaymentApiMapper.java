package com.example.gateway.controller;

import com.example.gateway.api.model.PaymentResponse;
import com.example.gateway.domain.GatewayErrorCode;
import com.example.gateway.domain.Payment;
import com.example.gateway.exception.InvalidRequestException;
import com.example.gateway.exception.UncertainOutcomeException;
import java.time.ZoneOffset;
import java.util.Objects;
import org.openapitools.jackson.nullable.JsonNullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

/**
 * The single place where the domain aggregate meets the HTTP contract.
 *
 * <p>Two responsibilities deliberately live together (Run Lean - no extra class for one switch):
 * {@link #toDto(Payment)} is pure data mapping, {@link #toHttpResponse(Payment)} is the status
 * decision table. Extracting the switch into a third class was tried and reverted: it added a
 * collaborator to the controller without removing any complexity.
 *
 * <p>REJECTED and UNKNOWN are <em>thrown</em> rather than rendered, so {@code GlobalExceptionHandler}
 * stays the only producer of problem responses.
 *
 * <p>INV-1: the only accepted input is the PCI-free aggregate - a {@code PaymentRequest} cannot be
 * substituted, so card data cannot be copied into a response.
 */
@Component
public class PaymentApiMapper {

    /**
     * Pure domain-to-DTO mapping; nullable fields are wrapped explicitly.
     *
     * @param payment terminal payment aggregate
     * @return the API representation
     */
    public PaymentResponse toDto(Payment payment) {
        PaymentResponse response = new PaymentResponse();
        response.setId(payment.id());
        response.setStatus(PaymentResponse.StatusEnum.valueOf(payment.status().name()));
        response.setGatewayErrorCode(JsonNullable.of(
                payment.gatewayErrorCode() == null ? null : payment.gatewayErrorCode().name()));
        response.setRetryable(payment.retryable());
        response.setCardNumberLastFour(payment.cardNumberLastFour());
        response.setExpiryMonth(payment.expiryMonth());
        response.setExpiryYear(payment.expiryYear());
        response.setCurrency(payment.currency());
        response.setAmount(payment.amount());
        response.setReferenceId(JsonNullable.of(payment.referenceId()));
        response.setMerchantAccount(payment.merchantAccount());
        response.setAuthorizationCode(JsonNullable.of(payment.authorizationCode()));
        response.setCreatedAt(payment.createdAt().atOffset(ZoneOffset.UTC));
        return response;
    }

    /**
     * Status decision table: 201 with a body for the two definite outcomes, and a gateway exception
     * for the two gateway-owned ones. The exception handler resolves an UNKNOWN outcome to
     * 500 / 502 / 503 / 504 from its {@link GatewayErrorCode} (internal error, uncertain,
     * unavailable, timeout), so this method never decides a 5xx status itself.
     *
     * @param payment terminal payment aggregate
     * @return 201 carrying the representation for AUTHORIZED and DECLINED
     * @throws InvalidRequestException   when the gateway rejected the request (400)
     * @throws UncertainOutcomeException when the outcome is unknown (500 / 502 / 503 / 504)
     */
    public ResponseEntity<PaymentResponse> toHttpResponse(Payment payment) {
        return switch (payment.status()) {
            case AUTHORIZED, DECLINED -> ResponseEntity.status(HttpStatus.CREATED)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(toDto(payment));
            case REJECTED -> throw new InvalidRequestException();
            case UNKNOWN -> throw new UncertainOutcomeException(
                    Objects.requireNonNullElse(payment.gatewayErrorCode(),
                            GatewayErrorCode.GATEWAY_INTERNAL_ERROR));
        };
    }
}
