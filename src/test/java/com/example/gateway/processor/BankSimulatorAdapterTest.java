package com.example.gateway.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.example.gateway.domain.GatewayErrorCode;
import com.example.gateway.domain.PaymentStatus;
import com.example.gateway.routing.ProcessorRequest;
import com.example.gateway.routing.ProcessorResult;
import java.lang.reflect.Field;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

/**
 * Unit tests for the bank simulator mapping table (SPEC section 3.1).
 *
 * <p>No Spring context and no live simulator: all traffic is served by
 * {@link MockRestServiceServer}.
 */
class BankSimulatorAdapterTest {

    private static final String BANK_URL = "http://localhost:8080";
    private static final String PAYMENTS_URL = BANK_URL + "/payments";

    private MockRestServiceServer server;
    private BankSimulatorAdapter adapter;

    @BeforeEach
    void setUp() {
        RestTemplate restTemplate = new RestTemplate();
        server = MockRestServiceServer.bindTo(restTemplate).build();
        adapter = new BankSimulatorAdapter(restTemplate, BANK_URL);
    }

    @Test
    void authorizesWhenCardNumberEndsWithOddSuffix() {
        server.expect(requestTo(PAYMENTS_URL))
                .andRespond(withSuccess("{\"authorized\":true,\"authorization_code\":\"auth-123\"}",
                        MediaType.APPLICATION_JSON));

        ProcessorResult result = adapter.authorize(request("4242424242424241"));

        assertThat(result.status()).isEqualTo(PaymentStatus.AUTHORIZED);
        assertThat(result.gatewayErrorCode()).isNull();
        assertThat(result.retryable()).isFalse();
        assertThat(result.authorizationCode()).isEqualTo("auth-123");
    }

    @Test
    void declinesWhenCardNumberEndsWithEvenSuffix() {
        server.expect(requestTo(PAYMENTS_URL))
                .andRespond(withSuccess("{\"authorized\":false,\"authorization_code\":\"\"}",
                        MediaType.APPLICATION_JSON));

        ProcessorResult result = adapter.authorize(request("4242424242424242"));

        assertThat(result.status()).isEqualTo(PaymentStatus.DECLINED);
        assertThat(result.gatewayErrorCode()).isNull();
        assertThat(result.retryable()).isFalse();
        assertThat(result.authorizationCode()).isNull();
    }

    @Test
    void unknownUncertainWhenBankReturns503ForZeroSuffix() {
        server.expect(requestTo(PAYMENTS_URL))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        ProcessorResult result = adapter.authorize(request("4242424242424240"));

        assertThat(result.status()).isEqualTo(PaymentStatus.UNKNOWN);
        assertThat(result.gatewayErrorCode()).isEqualTo(GatewayErrorCode.PROCESSOR_UNCERTAIN);
        assertThat(result.retryable()).isTrue();
    }

    @Test
    void unknownUnavailableWhenConnectionRefused() {
        server.expect(requestTo(PAYMENTS_URL))
                .andRespond(request -> {
                    throw new ConnectException("Connection refused");
                });

        ProcessorResult result = adapter.authorize(request("4242424242424241"));

        assertThat(result.status()).isEqualTo(PaymentStatus.UNKNOWN);
        assertThat(result.gatewayErrorCode()).isEqualTo(GatewayErrorCode.PROCESSOR_UNAVAILABLE);
        assertThat(result.retryable()).isTrue();
    }

    @Test
    void unknownTimeoutWhenReadTimeout() {
        server.expect(requestTo(PAYMENTS_URL))
                .andRespond(request -> {
                    throw new SocketTimeoutException("Read timed out");
                });

        ProcessorResult result = adapter.authorize(request("4242424242424241"));

        assertThat(result.status()).isEqualTo(PaymentStatus.UNKNOWN);
        assertThat(result.gatewayErrorCode()).isEqualTo(GatewayErrorCode.PROCESSOR_TIMEOUT);
        assertThat(result.retryable()).isTrue();
    }

    @Test
    void unknownUncertainWhenBankReturnsOther5xx() {
        server.expect(requestTo(PAYMENTS_URL))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        ProcessorResult result = adapter.authorize(request("4242424242424241"));

        assertThat(result.status()).isEqualTo(PaymentStatus.UNKNOWN);
        assertThat(result.gatewayErrorCode()).isEqualTo(GatewayErrorCode.PROCESSOR_UNCERTAIN);
        assertThat(result.retryable()).isTrue();
    }

    @Test
    void unknownUncertainWhenBankReturns4xx() {
        // A bank 4xx means the *gateway's* outbound request was malformed - a downstream contract
        // issue, not a merchant request error - so the merchant must see a service problem (503),
        // never INVALID_REQUEST (SPEC 3.1, SPEC 3.4 and SPEC 6).
        server.expect(requestTo(PAYMENTS_URL))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error_message\":\"invalid expiry_date\"}"));

        ProcessorResult result = adapter.authorize(request("4242424242424241"));

        assertThat(result.status()).isEqualTo(PaymentStatus.UNKNOWN);
        assertThat(result.gatewayErrorCode()).isEqualTo(GatewayErrorCode.PROCESSOR_UNCERTAIN);
        assertThat(result.retryable()).isTrue();

        List<String> fieldNames = Arrays.stream(ProcessorResult.class.getDeclaredFields())
                .map(Field::getName)
                .toList();
        assertThat(fieldNames).doesNotContain("cardNumber", "cvv");
    }

    @Test
    void processorResultDoesNotExposePciFields() {
        List<String> fieldNames = Arrays.stream(ProcessorResult.class.getDeclaredFields())
                .map(Field::getName)
                .toList();

        assertThat(fieldNames).doesNotContain("cardNumber", "cvv");
    }

    private ProcessorRequest request(String cardNumber) {
        return new ProcessorRequest(cardNumber, "123", 12, 2030, "USD", 1000L, "merchant-a", "ref-1");
    }
}
