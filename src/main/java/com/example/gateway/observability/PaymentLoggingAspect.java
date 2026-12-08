package com.example.gateway.observability;

import com.example.gateway.domain.Payment;
import java.util.concurrent.TimeUnit;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

/**
 * Emits exactly one structured log line per processed payment (SPEC 11.1).
 *
 * <p>Lives in the service layer because that is where the terminal {@link Payment} exists; HTTP
 * facts (method, status, latency) are the interceptor's job. The line is built from
 * {@link PaymentLogView}, the nine-field allowlist, so a PAN or CVV cannot reach the log even by
 * accident - the aspect never touches the request payload.
 *
 * <p>INV-2: the correlated {@code correlationId} comes from MDC, which the interceptor sets for the
 * lifetime of the request, making this line joinable with the access metrics.
 */
@Aspect
@Component
public class PaymentLoggingAspect {

    private static final Logger LOG = LoggerFactory.getLogger(PaymentLoggingAspect.class);

    @Around("execution(* com.example.gateway.service.command.PaymentCommandService.process(..))")
    public Object logTerminalOutcome(ProceedingJoinPoint joinPoint) throws Throwable {
        long startNanos = System.nanoTime();
        Object result = joinPoint.proceed();

        if (result instanceof Payment payment) {
            long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
            LOG.info("payment {}",
                    PaymentLogView.of(payment, MDC.get(ApiObservabilityInterceptor.CORRELATION_ID), durationMs));
        }
        return result;
    }
}
