package com.example.gateway.repository;

import com.example.gateway.domain.Payment;
import java.util.Optional;
import java.util.UUID;

/**
 * Single storage abstraction for {@link Payment} aggregates.
 *
 * <p>Read/write separation lives in the service layer
 * ({@code PaymentCommandService} vs {@code PaymentQueryService}); the repository deliberately
 * exposes both operations so no duplicate storage abstraction is needed (Charter 8.3).
 *
 * <p>PCI-FORBIDDEN: implementations must never persist raw PAN or CVV.
 */
public interface PaymentRepository {

    /**
     * Stores or replaces the payment.
     *
     * @param payment payment aggregate, never null
     * @return the stored payment
     */
    Payment save(Payment payment);

    /**
     * Looks up a payment by its gateway identifier.
     *
     * @param id payment identifier
     * @return the payment if present
     */
    Optional<Payment> findById(UUID id);
}
