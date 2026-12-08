package com.example.gateway.repository;

import com.example.gateway.domain.Payment;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.stereotype.Repository;

/**
 * In-memory {@link PaymentRepository}.
 *
 * <p>A real database is deliberately out of scope; a {@link ConcurrentHashMap} is enough to prove
 * the domain logic. Production would replace this with a unique-constraint-backed table.
 *
 * <p>PCI-FORBIDDEN: only {@link Payment}, which cannot carry a PAN or CVV, is stored here.
 */
@Repository
public class InMemoryPaymentRepository implements PaymentRepository {

    private final ConcurrentMap<UUID, Payment> payments = new ConcurrentHashMap<>();

    @Override
    public Payment save(Payment payment) {
        payments.put(payment.id(), payment);
        return payment;
    }

    @Override
    public Optional<Payment> findById(UUID id) {
        return Optional.ofNullable(payments.get(id));
    }
}
