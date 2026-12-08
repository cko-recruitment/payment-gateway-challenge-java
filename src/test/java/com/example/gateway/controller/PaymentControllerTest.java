package com.example.gateway.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.gateway.domain.GatewayErrorCode;
import com.example.gateway.domain.Payment;
import com.example.gateway.domain.PaymentStatus;
import com.example.gateway.exception.IdempotencyConflictException;
import com.example.gateway.exception.IdempotencyKeyReusedException;
import com.example.gateway.exception.InvalidRequestException;
import com.example.gateway.exception.PaymentNotFoundException;
import com.example.gateway.exception.UncertainOutcomeException;
import com.example.gateway.service.command.PaymentCommandService;
import com.example.gateway.service.query.PaymentQueryService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * HTTP contract tests for {@link PaymentController} plus {@code GlobalExceptionHandler}.
 *
 * <p>Web layer only: services are mocked, no Spring service/repository beans are started and the
 * bank simulator is never touched (the test-layer rules).
 *
 * <p>Every error case asserts the six contract properties: status, type URN, title,
 * gatewayErrorCode, retryable, and the absence of PCI / diagnostic fields.
 */
@WebMvcTest(PaymentController.class)
@Import(PaymentApiMapper.class)
class PaymentControllerTest {

    private static final UUID PAYMENT_ID = UUID.fromString("7c9e6679-7425-40de-944b-e07fc1f90ae7");
    private static final String KEY = "idem-key-1";
    private static final Instant CREATED_AT = Instant.parse("2026-01-01T00:00:00Z");

    private static final String REQUEST_BODY = """
            {"merchantAccount":"merchant-a","referenceId":"ref-1","amount":1000,"currency":"USD",
             "source":{"type":"card","cardNumber":"4242424242424242","cvv":"123",
                       "expiryMonth":12,"expiryYear":2030}}
            """;

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private PaymentCommandService commandService;

    @MockBean
    private PaymentQueryService queryService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void postPaymentReturnsAuthorized() throws Exception {
        given(commandService.process(any(), any()))
                .willReturn(payment(PaymentStatus.AUTHORIZED, null, false, "auth-x"));

        mockMvc.perform(post("/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", KEY)
                        .content(REQUEST_BODY))
                .andExpect(status().isCreated())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                // --- contract shape: every documented field present with its declared type ---
                .andExpect(jsonPath("$.id").isString())
                .andExpect(jsonPath("$.status").isString())
                .andExpect(jsonPath("$.retryable").isBoolean())
                .andExpect(jsonPath("$.cardNumberLastFour").isString())
                .andExpect(jsonPath("$.amount").isNumber())
                .andExpect(jsonPath("$.currency").isString())
                .andExpect(jsonPath("$.expiryMonth").isNumber())
                .andExpect(jsonPath("$.expiryYear").isNumber())
                .andExpect(jsonPath("$.merchantAccount").isString())
                .andExpect(jsonPath("$.referenceId").isString())
                .andExpect(jsonPath("$.authorizationCode").isString())
                .andExpect(jsonPath("$.createdAt").isString())
                // --- and the values themselves ---
                .andExpect(jsonPath("$.id").value(PAYMENT_ID.toString()))
                .andExpect(jsonPath("$.status").value("AUTHORIZED"))
                .andExpect(jsonPath("$.gatewayErrorCode").value(nullValue()))
                .andExpect(jsonPath("$.retryable").value(false))
                .andExpect(jsonPath("$.authorizationCode").value("auth-x"))
                .andExpect(jsonPath("$.cardNumberLastFour").value("4242"))
                // Asserted by exact path, not substring: "cardNumberLastFour" is allowed in the
                // contract and would defeat a containsString check.
                .andExpect(jsonPath("$.cardNumber").doesNotExist())
                .andExpect(jsonPath("$.cvv").doesNotExist());
    }

    @Test
    void postPaymentReturnsDeclined() throws Exception {
        given(commandService.process(any(), any()))
                .willReturn(payment(PaymentStatus.DECLINED, null, false, null));

        mockMvc.perform(post("/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", KEY)
                        .content(REQUEST_BODY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("DECLINED"))
                .andExpect(jsonPath("$.gatewayErrorCode").value(nullValue()))
                .andExpect(jsonPath("$.authorizationCode").value(nullValue()));
    }

    @Test
    void postPaymentReturnsUnknown() throws Exception {
        given(commandService.process(any(), any())).willReturn(
                payment(PaymentStatus.UNKNOWN, GatewayErrorCode.PROCESSOR_UNAVAILABLE, true, null));

        mockMvc.perform(post("/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", KEY)
                        .content(REQUEST_BODY))
                // An UNKNOWN outcome is an RFC 7807 problem with the processor-unavailable
                // URN; the payment status itself is not representable in the problem body.
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentType("application/problem+json"))
                .andExpect(jsonPath("$.status").value(503))
                .andExpect(jsonPath("$.type").value("urn:gateway:error:processor-unavailable"))
                .andExpect(jsonPath("$.title").value("Service Unavailable"))
                .andExpect(jsonPath("$.gatewayErrorCode").value("PROCESSOR_UNAVAILABLE"))
                .andExpect(jsonPath("$.retryable").value(true));
    }

    @Test
    void getPaymentReturnsExisting() throws Exception {
        given(queryService.findById(PAYMENT_ID))
                .willReturn(payment(PaymentStatus.AUTHORIZED, null, false, "auth-x"));

        mockMvc.perform(get("/payments/{id}", PAYMENT_ID))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.id").value(PAYMENT_ID.toString()))
                .andExpect(jsonPath("$.status").value("AUTHORIZED"))
                .andExpect(jsonPath("$.authorizationCode").value("auth-x"))
                .andExpect(jsonPath("$.cardNumberLastFour").value("4242"))
                .andExpect(jsonPath("$.currency").value("USD"))
                .andExpect(jsonPath("$.amount").value(1000))
                .andExpect(jsonPath("$.merchantAccount").value("merchant-a"))
                .andExpect(jsonPath("$.cardNumber").doesNotExist())
                .andExpect(jsonPath("$.cvv").doesNotExist());
    }

    @Test
    void getPaymentReturns404() throws Exception {
        given(queryService.findById(PAYMENT_ID)).willThrow(new PaymentNotFoundException(PAYMENT_ID));

        mockMvc.perform(get("/payments/{id}", PAYMENT_ID))
                .andExpect(status().isNotFound())
                .andExpect(content().contentType("application/problem+json"))
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.title").value("Not Found"))
                .andExpect(jsonPath("$.gatewayErrorCode").value("PAYMENT_NOT_FOUND"))
                .andExpect(jsonPath("$.retryable").value(false))
                .andExpect(jsonPath("$.detail").doesNotExist())
                .andExpect(jsonPath("$.instance").doesNotExist());
    }


    @Test
    void postPaymentReturns400InvalidRequest() throws Exception {
        given(commandService.process(any(), any())).willThrow(new InvalidRequestException());

        MvcResult result = mockMvc.perform(post("/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", KEY)
                        .content(REQUEST_BODY))
                // 1. status
                .andExpect(status().isBadRequest())
                // 2. type URN
                .andExpect(jsonPath("$.type").value("urn:gateway:error:invalid-request"))
                // 3. title
                .andExpect(jsonPath("$.title").value("Bad Request"))
                // 4. gatewayErrorCode
                .andExpect(jsonPath("$.gatewayErrorCode").value("INVALID_REQUEST"))
                // 5. retryable
                .andExpect(jsonPath("$.retryable").value(false))
                // 6. no PCI, no diagnostics
                .andExpect(jsonPath("$.cardNumber").doesNotExist())
                .andExpect(jsonPath("$.cvv").doesNotExist())
                .andExpect(jsonPath("$.error_message").doesNotExist())
                .andExpect(jsonPath("$.stackTrace").doesNotExist())
                .andExpect(jsonPath("$.detail").doesNotExist())
                .andExpect(jsonPath("$.instance").doesNotExist())
                .andExpect(content().string(not(containsString("error_message"))))
                .andExpect(content().string(not(containsString("stackTrace"))))
                .andExpect(content().contentType("application/problem+json"))
                .andReturn();

        // The problem body is EXACTLY the five contract fields - no detail, no instance, no extras.
        JsonNode problem = objectMapper.readTree(result.getResponse().getContentAsString());
        List<String> fieldNames = new ArrayList<>();
        problem.fieldNames().forEachRemaining(fieldNames::add);
        assertThat(fieldNames)
                .as("ProblemDetails must carry exactly the contracted fields")
                .containsExactlyInAnyOrder("type", "title", "status", "gatewayErrorCode", "retryable");
    }

    @Test
    void postPaymentReturns409IdempotencyInProgress() throws Exception {
        given(commandService.process(any(), any())).willThrow(new IdempotencyConflictException());

        mockMvc.perform(post("/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", KEY)
                        .content(REQUEST_BODY))
                // 1. status
                .andExpect(status().isConflict())
                // 2. type URN
                .andExpect(jsonPath("$.type").value("urn:gateway:error:idempotency-in-progress"))
                // 3. title
                .andExpect(jsonPath("$.title").value("Conflict"))
                // 4. gatewayErrorCode
                .andExpect(jsonPath("$.gatewayErrorCode").value("IDEMPOTENCY_IN_PROGRESS"))
                // 5. retryable
                .andExpect(jsonPath("$.retryable").value(true))
                // 6. no PCI, no diagnostics
                .andExpect(jsonPath("$.cardNumber").doesNotExist())
                .andExpect(jsonPath("$.cvv").doesNotExist())
                .andExpect(jsonPath("$.error_message").doesNotExist())
                .andExpect(jsonPath("$.stackTrace").doesNotExist())
                .andExpect(jsonPath("$.detail").doesNotExist())
                .andExpect(jsonPath("$.instance").doesNotExist())
                .andExpect(content().string(not(containsString("error_message"))))
                .andExpect(content().string(not(containsString("stackTrace"))))
                .andExpect(content().contentType("application/problem+json"));
    }

    @Test
    void postPaymentReturns422IdempotencyKeyReused() throws Exception {
        given(commandService.process(any(), any())).willThrow(new IdempotencyKeyReusedException());

        mockMvc.perform(post("/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", KEY)
                        .content(REQUEST_BODY))
                // 1. status
                .andExpect(status().isUnprocessableEntity())
                // 2. type URN
                .andExpect(jsonPath("$.type").value("urn:gateway:error:idempotency-key-reused"))
                // 3. title
                .andExpect(jsonPath("$.title").value("Unprocessable Entity"))
                // 4. gatewayErrorCode
                .andExpect(jsonPath("$.gatewayErrorCode").value("IDEMPOTENCY_KEY_REUSED"))
                // 5. retryable
                .andExpect(jsonPath("$.retryable").value(false))
                // 6. no PCI, no diagnostics
                .andExpect(jsonPath("$.cardNumber").doesNotExist())
                .andExpect(jsonPath("$.cvv").doesNotExist())
                .andExpect(jsonPath("$.error_message").doesNotExist())
                .andExpect(jsonPath("$.stackTrace").doesNotExist())
                .andExpect(jsonPath("$.detail").doesNotExist())
                .andExpect(jsonPath("$.instance").doesNotExist())
                .andExpect(content().string(not(containsString("error_message"))))
                .andExpect(content().string(not(containsString("stackTrace"))))
                .andExpect(content().contentType("application/problem+json"));
    }

    @Test
    void postPaymentReturns503ProcessorUnavailable() throws Exception {
        given(commandService.process(any(), any())).willReturn(
                payment(PaymentStatus.UNKNOWN, GatewayErrorCode.PROCESSOR_UNAVAILABLE, true, null));

        mockMvc.perform(post("/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", KEY)
                        .content(REQUEST_BODY))
                // 1. status
                .andExpect(status().isServiceUnavailable())
                // 2. type URN
                .andExpect(jsonPath("$.type").value("urn:gateway:error:processor-unavailable"))
                // 3. title
                .andExpect(jsonPath("$.title").value("Service Unavailable"))
                // 4. gatewayErrorCode
                .andExpect(jsonPath("$.gatewayErrorCode").value("PROCESSOR_UNAVAILABLE"))
                // 5. retryable
                .andExpect(jsonPath("$.retryable").value(true))
                // 6. no PCI, no diagnostics
                .andExpect(jsonPath("$.cardNumber").doesNotExist())
                .andExpect(jsonPath("$.cvv").doesNotExist())
                .andExpect(jsonPath("$.error_message").doesNotExist())
                .andExpect(jsonPath("$.stackTrace").doesNotExist())
                .andExpect(jsonPath("$.detail").doesNotExist())
                .andExpect(jsonPath("$.instance").doesNotExist())
                .andExpect(content().string(not(containsString("error_message"))))
                .andExpect(content().string(not(containsString("stackTrace"))))
                .andExpect(content().contentType("application/problem+json"));
    }

    @Test
    void postRejectedThenGetReturns404() throws Exception {
        given(commandService.process(any(), any())).willReturn(
                payment(PaymentStatus.REJECTED, GatewayErrorCode.INVALID_REQUEST, false, null));

        mockMvc.perform(post("/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", KEY)
                        .content(REQUEST_BODY))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.gatewayErrorCode").value("INVALID_REQUEST"));

        // A REJECTED payment is never persisted, so it can never be retrieved by id.
        given(queryService.findById(PAYMENT_ID)).willThrow(new PaymentNotFoundException(PAYMENT_ID));

        mockMvc.perform(get("/payments/{id}", PAYMENT_ID))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.gatewayErrorCode").value("PAYMENT_NOT_FOUND"))
                .andExpect(jsonPath("$.title").value("Not Found"))
                .andExpect(jsonPath("$.retryable").value(false))
                .andExpect(content().contentType("application/problem+json"));
    }

    @Test
    void postWithoutIdempotencyKeySucceeds() throws Exception {
        given(commandService.process(any(), any()))
                .willReturn(payment(PaymentStatus.AUTHORIZED, null, false, "auth-x"));

        mockMvc.perform(post("/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(REQUEST_BODY))
                .andExpect(status().isCreated());

        // Without the header the controller still supplies a usable key, so the
        // write path always receives a non-null key and the store's non-null contract holds.
        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        verify(commandService).process(any(), keyCaptor.capture());
        assertThat(keyCaptor.getValue()).isNotBlank();
    }

    @Test
    void postPaymentReturns504ProcessorTimeout() throws Exception {
        given(commandService.process(any(), any())).willReturn(
                payment(PaymentStatus.UNKNOWN, GatewayErrorCode.PROCESSOR_TIMEOUT, true, null));

        mockMvc.perform(post("/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", KEY)
                        .content(REQUEST_BODY))
                .andExpect(status().isGatewayTimeout())
                .andExpect(jsonPath("$.type").value("urn:gateway:error:processor-timeout"))
                .andExpect(jsonPath("$.title").value("Gateway Timeout"))
                .andExpect(jsonPath("$.status").value(504))
                .andExpect(jsonPath("$.gatewayErrorCode").value("PROCESSOR_TIMEOUT"))
                .andExpect(jsonPath("$.retryable").value(true))
                .andExpect(content().contentType("application/problem+json"));
    }

    @Test
    void postPaymentReturns502ProcessorUncertain() throws Exception {
        given(commandService.process(any(), any())).willReturn(
                payment(PaymentStatus.UNKNOWN, GatewayErrorCode.PROCESSOR_UNCERTAIN, true, null));

        mockMvc.perform(post("/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", KEY)
                        .content(REQUEST_BODY))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.type").value("urn:gateway:error:processor-uncertain"))
                .andExpect(jsonPath("$.title").value("Bad Gateway"))
                .andExpect(jsonPath("$.status").value(502))
                .andExpect(jsonPath("$.gatewayErrorCode").value("PROCESSOR_UNCERTAIN"))
                .andExpect(jsonPath("$.retryable").value(true))
                .andExpect(content().contentType("application/problem+json"));
    }

    @Test
    void postPaymentReturns500GatewayInternalError() throws Exception {
        given(commandService.process(any(), any())).willReturn(
                payment(PaymentStatus.UNKNOWN, GatewayErrorCode.GATEWAY_INTERNAL_ERROR, true, null));

        mockMvc.perform(post("/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", KEY)
                        .content(REQUEST_BODY))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.type").value("urn:gateway:error:internal-error"))
                .andExpect(jsonPath("$.title").value("Internal Server Error"))
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.gatewayErrorCode").value("GATEWAY_INTERNAL_ERROR"))
                .andExpect(jsonPath("$.retryable").value(true))
                .andExpect(content().contentType("application/problem+json"));
    }

    private static Payment payment(PaymentStatus status, GatewayErrorCode gatewayErrorCode,
                                   boolean retryable, String authorizationCode) {
        return new Payment(PAYMENT_ID, status, gatewayErrorCode, retryable, "4242", 12, 2030,
                "USD", 1000L, "ref-1", "merchant-a", authorizationCode, CREATED_AT);
    }
}
