package com.example.gateway.controller;

import com.example.gateway.api.DefaultApi;
import com.example.gateway.api.model.PaymentRequest;
import com.example.gateway.api.model.PaymentResponse;
import com.example.gateway.domain.Payment;
import com.example.gateway.service.command.PaymentCommandService;
import com.example.gateway.service.query.PaymentQueryService;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP adapter for the generated {@link DefaultApi} contract.
 *
 * <p>Charter 8.1: protocol translation only, and now literally so - each endpoint body is a single
 * delegation. Both the status decision table and the DTO mapping live in {@link PaymentApiMapper},
 * and problem responses live in {@code GlobalExceptionHandler} (SPEC 3.4).
 *
 * <p>INV-1: {@link Payment} carries no PAN or CVV, and {@link PaymentResponse} cannot express them,
 * so nothing PCI-bearing can reach the wire from here.
 */
@RestController
public class PaymentController implements DefaultApi {

    private final PaymentCommandService commandService;
    private final PaymentQueryService queryService;
    private final PaymentApiMapper apiMapper;

    public PaymentController(PaymentCommandService commandService, PaymentQueryService queryService,
                             PaymentApiMapper apiMapper) {
        this.commandService = commandService;
        this.queryService = queryService;
        this.apiMapper = apiMapper;
    }

    @Override
    public ResponseEntity<PaymentResponse> postPayment(PaymentRequest paymentRequest, String idempotencyKey) {
        // SPEC 2.1: the header is optional. Generating a key keeps the flow identical (and keeps
        // the store's non-null contract) while giving this request no idempotent protection.
        String effectiveKey = idempotencyKey == null || idempotencyKey.isBlank()
                ? UUID.randomUUID().toString()
                : idempotencyKey;

        return apiMapper.toHttpResponse(commandService.process(paymentRequest, effectiveKey));
    }

    @Override
    public ResponseEntity<PaymentResponse> getPayment(UUID id) {
        // A miss surfaces as PaymentNotFoundException -> 404 via GlobalExceptionHandler (SPEC 3.5).
        Payment payment = queryService.findById(id);
        return ResponseEntity.ok().body(apiMapper.toDto(payment));
    }
}
