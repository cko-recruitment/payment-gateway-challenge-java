package com.example.gateway.service.command;

import com.example.gateway.observability.PaymentMetrics;
import com.example.gateway.repository.PaymentRepository;
import com.example.gateway.routing.RoutingEngine;
import com.example.gateway.service.idempotency.IdempotencyService;
import com.example.gateway.service.validation.PaymentRequestValidator;
import org.springframework.stereotype.Component;

/**
 * Parameter object for {@link PaymentCommandService} (Charter 4.1: no more than four constructor
 * parameters - the orchestrator legitimately needs six collaborators).
 *
 * <p>Annotated {@code @Component} on purpose: it keeps the wiring decision inside this package
 * instead of adding a {@code @Bean} factory to {@code GatewayApplication}. A record has exactly one
 * (canonical) constructor, so Spring resolves it without an {@code @Autowired} hint.
 */
@Component
public record PaymentCommandDependencies(
        IdempotencyService idempotencyService,
        PaymentRequestValidator validator,
        RoutingEngine routingEngine,
        ProcessorInvoker processorInvoker,
        PaymentRepository paymentRepository,
        PaymentMetrics paymentMetrics) {
}
