package com.example.gateway.observability;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.gateway.api.model.PaymentRequest;
import com.example.gateway.api.model.PaymentResponse;
import com.example.gateway.domain.GatewayErrorCode;
import com.example.gateway.domain.PaymentStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Constructor;
import java.lang.reflect.Parameter;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/**
 * INV-1 guards for the logging allowlist (SPEC 11.1).
 *
 * <p>No Spring context: the projection is a value type, so the structural guarantees are asserted
 * directly on it (Charter 4.2: no test for getters, but these are contract assertions).
 */
class PaymentLogViewTest {

    private static final UUID PAYMENT_ID = UUID.fromString("2f1c9a54-3b6d-4e77-9c1a-8d5e0f4b7a21");
    private static final String LAST_FOUR = "4242";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void paymentLogViewConstructorDoesNotAcceptPaymentRequest() {
        List<Class<?>> forbidden = List.of(PaymentRequest.class, PaymentResponse.class);

        for (Constructor<?> constructor : PaymentLogView.class.getDeclaredConstructors()) {
            for (Parameter parameter : constructor.getParameters()) {
                assertThat(forbidden)
                        .as("constructor parameter %s of %s", parameter.getName(), constructor)
                        .doesNotContain(parameter.getType());
            }
        }

        // The allowlist is fixed at nine scalars: widening it is a design change, not a refactor.
        assertThat(Arrays.stream(PaymentLogView.class.getDeclaredConstructors())
                .map(Constructor::getParameterCount)
                .toList())
                .contains(9);
    }

    @Test
    void paymentLogViewSerializesWithoutCardNumberOrCvv() throws Exception {
        String json = objectMapper.writeValueAsString(view());

        assertThat(json).doesNotContain("cvv");
        assertThat(json.replace("cardNumberLastFour", "")).doesNotContain("cardNumber");
        // Sanity: the allowlisted fragment still reaches the log.
        assertThat(json).contains(LAST_FOUR);
    }

    @Test
    void logOutputContainsNoCardNumberOrCvv() {
        Logger logger = (Logger) LoggerFactory.getLogger(PaymentLogViewTest.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            logger.info("payment {}", view());
        } finally {
            logger.detachAppender(appender);
        }

        assertThat(appender.list).hasSize(1);
        String rendered = appender.list.get(0).getFormattedMessage();
        assertThat(rendered).doesNotContain("cvv");
        assertThat(rendered.replace("cardNumberLastFour", "")).doesNotContain("cardNumber");
    }

    private static PaymentLogView view() {
        return new PaymentLogView(PAYMENT_ID, PaymentStatus.AUTHORIZED, null, 1000L, "USD",
                LAST_FOUR, "merchant-a", "corr-1", 12L);
    }
}
