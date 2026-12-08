package com.example.gateway.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;

import com.example.gateway.domain.PaymentStatus;
import com.example.gateway.processor.BankSimulatorAdapter;
import com.example.gateway.routing.ProcessorResult;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/**
 * GATE 1 - proves the technical metrics are tagged with the <em>real</em> HTTP status and that the
 * business metrics still fire on the same request.
 *
 * <p>The processor is mocked so the test needs no bank simulator and can live in the default
 * {@code mvn verify} run; the real downstream is covered by {@code PaymentE2ETest} ({@code @Tag("e2e")}).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ObservabilityMetricsGateTest {

    private static final String VALID_BODY = """
            {"merchantAccount":"merchant-a","referenceId":"metrics-ref","amount":1000,"currency":"USD",
             "source":{"type":"card","cardNumber":"4242424242424291","cvv":"123",
                       "expiryMonth":12,"expiryYear":2030}}
            """;

    /** Missing the required {@code source} object: rejected by OpenAPI validation, never routed. */
    private static final String INVALID_BODY = """
            {"merchantAccount":"merchant-a","referenceId":"metrics-ref","amount":1000,"currency":"USD"}
            """;

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private MeterRegistry meterRegistry;

    @MockBean
    private BankSimulatorAdapter bankSimulatorAdapter;

    @Test
    void technicalAndBusinessMetricsAreRecordedWithCorrectTags() {
        given(bankSimulatorAdapter.authorize(any()))
                .willReturn(new ProcessorResult(PaymentStatus.AUTHORIZED, null, false, "auth-metrics"));

        ResponseEntity<String> authorized = post(VALID_BODY);
        assertThat(authorized.getStatusCode().value()).isEqualTo(201);

        ResponseEntity<String> rejected = post(INVALID_BODY);
        assertThat(rejected.getStatusCode().value()).isEqualTo(400);

        // --- technical metrics: the tag carries the status the CLIENT received ---
        assertThat(counter("method", "POST", "http_status", "201")).isEqualTo(1.0);
        assertThat(counter("method", "POST", "http_status", "400")).isEqualTo(1.0);
        assertThat(meterRegistry.find("payment.api.duration").timers())
                .as("payment.api.duration must be recorded for both calls")
                .hasSizeGreaterThanOrEqualTo(2)
                .allSatisfy(timer -> assertThat(timer.count()).isPositive());

        // --- business metrics, written by PaymentCommandService ---
        assertThat(meterRegistry.get("payment.outcome").tag("status", "AUTHORIZED").counter().count())
                .isEqualTo(1.0);
        assertThat(meterRegistry.get("payment.idempotency.events").tag("result", "ABSENT").counter().count())
                .isEqualTo(1.0);
    }

    private double counter(String firstKey, String firstValue, String secondKey, String secondValue) {
        return meterRegistry.get("payment.api.requests")
                .tag(firstKey, firstValue)
                .tag(secondKey, secondValue)
                .counter()
                .count();
    }

    private ResponseEntity<String> post(String body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", "metrics-" + UUID.randomUUID());
        return restTemplate.exchange("/payments", HttpMethod.POST, new HttpEntity<>(body, headers), String.class);
    }
}
