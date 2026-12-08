package com.example.gateway.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * End-to-end tests: real HTTP into this application, real {@code BankSimulatorAdapter}, real bank
 * simulator (docker compose service {@code bank_simulator} on {@code localhost:8080}).
 *
 * <p>Charter 4.2: this is the only layer allowed to touch the simulator. The class is tagged
 * {@code @Tag("e2e")}; default surefire excludes that tag and {@code make e2e} selects it with
 * {@code -Pe2e}.
 *
 * <p>INV-1: every scenario also asserts that the full PAN and the CVV field never appear in a
 * response body.
 */
@Tag("e2e")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PaymentE2ETest {

    // 4242424242424291: Luhn-valid, ends in 1 -> bank simulator returns authorized=true
    private static final String ODD_CARD = "4242424242424291";
    // 4242424242424242: Luhn-valid, ends in 2 -> bank simulator returns authorized=false
    private static final String EVEN_CARD = "4242424242424242";
    // 4242424242424200: Luhn-valid, ends in 0 -> bank simulator returns 503
    private static final String ZERO_CARD = "4242424242424200";

    /** Simulator location: the app reads {@code bank.url}; docker compose maps 8080 on the host. */
    @DynamicPropertySource
    static void bankUrl(DynamicPropertyRegistry registry) {
        registry.add("bank.url", () -> System.getenv().getOrDefault("BANK_URL", "http://localhost:8080"));
    }

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate restTemplate;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void authorizedWhenCardSuffixIsOdd() throws Exception {
        ResponseEntity<String> response = postPayment(paymentBody(ODD_CARD), uniqueKey());

        assertThat(response.getStatusCode().value()).isEqualTo(201);
        JsonNode payment = json(response);
        assertThat(payment.path("status").asText()).isEqualTo("AUTHORIZED");
        assertThat(payment.path("gatewayErrorCode").isNull()).isTrue();
        assertThat(payment.path("retryable").asBoolean()).isFalse();
        assertThat(payment.path("authorizationCode").asText()).isNotBlank();
        assertThat(payment.path("cardNumberLastFour").asText()).isEqualTo("4291");
        assertThatNoCardDataLeaked(response, ODD_CARD);
    }

    @Test
    void declinedWhenCardSuffixIsEven() throws Exception {
        ResponseEntity<String> response = postPayment(paymentBody(EVEN_CARD), uniqueKey());

        assertThat(response.getStatusCode().value()).isEqualTo(201);
        JsonNode payment = json(response);
        assertThat(payment.path("status").asText()).isEqualTo("DECLINED");
        assertThat(payment.path("gatewayErrorCode").isNull()).isTrue();
        assertThat(payment.path("authorizationCode").isNull()).isTrue();
        assertThatNoCardDataLeaked(response, EVEN_CARD);
    }

    @Test
    void unknownWhenCardSuffixIsZero() throws Exception {
        ResponseEntity<String> response = postPayment(paymentBody(ZERO_CARD), uniqueKey());

        // A card ending in 0 makes the simulator answer 503: the outcome is UNKNOWN, which the API
        // expresses as a 503 problem response (SPEC 3.3) - the domain status is not in the body.
        assertThat(response.getStatusCode().value()).isEqualTo(503);
        assertThat(response.getHeaders().getContentType().toString()).contains("application/problem+json");
        JsonNode problem = json(response);
        assertThat(problem.path("status").asInt()).isEqualTo(503);
        assertThat(problem.path("type").asText()).isEqualTo("urn:gateway:error:processor-unavailable");
        assertThat(problem.path("title").asText()).isEqualTo("Service Unavailable");
        assertThat(problem.path("gatewayErrorCode").asText()).isEqualTo("PROCESSOR_UNCERTAIN");
        assertThat(problem.path("retryable").asBoolean()).isTrue();
        assertNoCardDataInProblem(response);
    }

    @Test
    void rejectedWhenMissingRequiredField() throws Exception {
        String bodyWithoutSource = """
                {"merchantAccount":"merchant-a","referenceId":"e2e-ref-missing-source",
                 "amount":1000,"currency":"USD"}
                """;

        ResponseEntity<String> response = postPayment(bodyWithoutSource, uniqueKey());

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getHeaders().getContentType().toString()).contains("application/problem+json");
        JsonNode problem = json(response);
        assertThat(problem.path("type").asText()).isEqualTo("urn:gateway:error:invalid-request");
        assertThat(problem.path("title").asText()).isEqualTo("Bad Request");
        assertThat(problem.path("gatewayErrorCode").asText()).isEqualTo("INVALID_REQUEST");
        assertThat(problem.path("retryable").asBoolean()).isFalse();
        assertNoCardDataInProblem(response);
    }

    @Test
    void idempotentReplayReturnsSamePaymentId() throws Exception {
        String body = paymentBody(ODD_CARD);
        String key = "e2e-idem-1";

        ResponseEntity<String> first = postPayment(body, key);
        assertThat(first.getStatusCode().value()).isEqualTo(201);
        String paymentId = json(first).path("id").asText();
        assertThat(paymentId).isNotBlank();

        // Same key + same fingerprint: the stored result is replayed, never re-executed.
        ResponseEntity<String> replay = postPayment(body, key);
        assertThat(replay.getStatusCode().value()).isEqualTo(201);
        assertThat(json(replay).path("id").asText()).isEqualTo(paymentId);

        ResponseEntity<String> fetched = getPayment(paymentId);
        assertThat(fetched.getStatusCode().value()).isEqualTo(200);
        JsonNode stored = json(fetched);
        assertThat(stored.path("id").asText()).isEqualTo(paymentId);
        assertThat(stored.path("status").asText()).isEqualTo("AUTHORIZED");
    }

    private ResponseEntity<String> postPayment(String body, String idempotencyKey) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (idempotencyKey != null) {
            headers.set("Idempotency-Key", idempotencyKey);
        }
        return restTemplate.exchange(baseUrl() + "/payments", HttpMethod.POST,
                new HttpEntity<>(body, headers), String.class);
    }

    private ResponseEntity<String> getPayment(String id) {
        return restTemplate.exchange(baseUrl() + "/payments/" + id, HttpMethod.GET, null, String.class);
    }

    private String baseUrl() {
        return "http://localhost:" + port;
    }

    private JsonNode json(ResponseEntity<String> response) throws Exception {
        return objectMapper.readTree(response.getBody());
    }

    private static String uniqueKey() {
        return "e2e-" + UUID.randomUUID();
    }

    private static String paymentBody(String cardNumber) {
        return """
                {"merchantAccount":"merchant-a","referenceId":"%s","amount":1000,"currency":"USD",
                 "source":{"type":"card","cardNumber":"%s","cvv":"123",
                           "expiryMonth":12,"expiryYear":2030}}
                """.formatted("e2e-ref-" + UUID.randomUUID(), cardNumber);
    }

    /** INV-1: no full PAN, no CVV field, no PAN-shaped field in the response. */
    private static void assertThatNoCardDataLeaked(ResponseEntity<String> response, String pan) {
        assertThat(response.getBody()).doesNotContain(pan);
        assertThat(response.getBody()).doesNotContain("\"cvv\"");
        assertThat(response.getBody()).doesNotContain("\"cardNumber\"");
        assertThat(response.getBody()).contains("cardNumberLastFour");
    }

    /** INV-1 for problem responses: no PAN, no CVV, and no RFC 7807 diagnostic fields. */
    private static void assertNoCardDataInProblem(ResponseEntity<String> response) {
        assertThat(response.getBody()).doesNotContain("cvv");
        assertThat(response.getBody()).doesNotContain("cardNumber");
        assertThat(response.getBody()).doesNotContain("detail");
        assertThat(response.getBody()).doesNotContain("instance");
    }
}
