package com.example.gateway.observability;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * HTTP-level observability: request counter, request timer and the correlation id.
 *
 * <p>Lives in the web layer on purpose. {@code afterCompletion} sees the <em>final</em> status code,
 * so 201 / 400 / 409 / 422 / 500 / 502 / 503 / 504 are tagged correctly. An AOP advice around the
 * controller cannot do this: it returns before {@code @ControllerAdvice} maps an exception, which is
 * why a previous aspect mislabelled every problem response as a fixed status.
 *
 * <p>INV-1: nothing here reads the request or response body, so no card data can be captured.
 */
public class ApiObservabilityInterceptor implements HandlerInterceptor {

    static final String TIMER_NAME = "payment.api.duration";

    static final String REQUESTS_NAME = "payment.api.requests";

    static final String CORRELATION_ID = "correlationId";

    static final String CORRELATION_HEADER = "X-Correlation-Id";

    private static final String METHOD_TAG = "method";

    private static final String HTTP_STATUS_TAG = "http_status";

    private static final String SAMPLE_ATTRIBUTE =
            ApiObservabilityInterceptor.class.getName() + ".sample";

    private final MeterRegistry meterRegistry;

    public ApiObservabilityInterceptor(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String correlationId = request.getHeader(CORRELATION_HEADER);
        if (correlationId == null || correlationId.isBlank()) {
            correlationId = UUID.randomUUID().toString();
        }
        MDC.put(CORRELATION_ID, correlationId);
        // Echoed back so a merchant can quote it when opening a support ticket.
        response.setHeader(CORRELATION_HEADER, correlationId);
        request.setAttribute(SAMPLE_ATTRIBUTE, Timer.start(meterRegistry));
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception failure) {
        String method = request.getMethod();
        String httpStatus = Integer.toString(response.getStatus());

        if (request.getAttribute(SAMPLE_ATTRIBUTE) instanceof Timer.Sample sample) {
            sample.stop(meterRegistry.timer(TIMER_NAME,
                    METHOD_TAG, method,
                    HTTP_STATUS_TAG, httpStatus));
        }
        meterRegistry.counter(REQUESTS_NAME,
                METHOD_TAG, method,
                HTTP_STATUS_TAG, httpStatus).increment();

        MDC.remove(CORRELATION_ID);
    }
}
