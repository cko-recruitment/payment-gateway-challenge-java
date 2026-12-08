package com.example.gateway.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.gateway.domain.PaymentStatus;
import com.example.gateway.processor.BankSimulatorAdapter;
import com.example.gateway.routing.ProcessorResult;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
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
 * GATE 2 - proves the payment log line is real, queryable, tracing-aware and PCI-free.
 *
 * <p>Captures {@link PaymentLoggingAspect}'s logger, drives one authorized payment through the real
 * HTTP stack with a caller-supplied {@code X-Correlation-Id}, and asserts the rendered line contains
 * the correlation id, the payment id and the status - and no PAN or CVV.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class LoggingOutputGateTest {

    private static final String CORRELATION_ID = "test-correlation-123";
    private static final String PAN = "4242424242424291";

    private static final Pattern UUID_PATTERN = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    private static final String BODY = """
            {"merchantAccount":"merchant-a","referenceId":"log-ref","amount":1000,"currency":"USD",
             "source":{"type":"card","cardNumber":"%s","cvv":"123",
                       "expiryMonth":12,"expiryYear":2030}}
            """.formatted(PAN);

    @Autowired
    private TestRestTemplate restTemplate;

    @MockBean
    private BankSimulatorAdapter bankSimulatorAdapter;

    @Test
    void paymentLogCarriesCorrelationIdPaymentIdAndStatusWithoutCardData() {
        given(bankSimulatorAdapter.authorize(any()))
                .willReturn(new ProcessorResult(PaymentStatus.AUTHORIZED, null, false, "auth-log"));

        Logger logger = (Logger) LoggerFactory.getLogger(PaymentLoggingAspect.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        ResponseEntity<String> response;
        try {
            response = post();
        } finally {
            logger.detachAppender(appender);
        }

        assertThat(response.getStatusCode().value()).isEqualTo(201);
        assertThat(appender.list).as("exactly one payment line is expected").hasSize(1);

        String logLine = appender.list.get(0).getFormattedMessage();

        assertThat(logLine).contains("correlationId=" + CORRELATION_ID);
        assertThat(logLine).contains("status=AUTHORIZED");
        Matcher paymentId = UUID_PATTERN.matcher(logLine);
        assertThat(paymentId.find()).as("log line must carry a payment id: %s", logLine).isTrue();
        assertThat(response.getBody()).contains(paymentId.group());

        // INV-1: neither the full PAN nor a CVV field can appear.
        assertThat(logLine).doesNotContain(PAN);
        assertThat(logLine).doesNotContain("cvv");
    }

    private ResponseEntity<String> post() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", "log-" + UUID.randomUUID());
        headers.set(ApiObservabilityInterceptor.CORRELATION_HEADER, CORRELATION_ID);
        return restTemplate.exchange("/payments", HttpMethod.POST, new HttpEntity<>(BODY, headers), String.class);
    }
}
