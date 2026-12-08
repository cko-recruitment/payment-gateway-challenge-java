package com.example.gateway.service.query;

import com.example.gateway.domain.Payment;
import com.example.gateway.exception.PaymentNotFoundException;
import com.example.gateway.repository.PaymentRepository;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Read-path service: look a payment up by id, nothing else.
 *
 * <p>INV-4: depends on {@link PaymentRepository} only - no processor, no
 * idempotency, no routing - so write-path changes can never leak into reads. The isolation is
 * enforced structurally by {@code ArchitectureTest}.
 *
 * <p>Returns the domain aggregate, not the transport DTO: {@code Payment -> PaymentResponse} is the
 * controller's job; the service never learns the transport DTO.
 */
@Service
public class PaymentQueryService {

    private final PaymentRepository paymentRepository;

    public PaymentQueryService(PaymentRepository paymentRepository) {
        this.paymentRepository = paymentRepository;
    }

    /**
     * Looks a payment up by its gateway identifier.
     *
     * @param id payment identifier
     * @return the stored payment aggregate
     * @throws PaymentNotFoundException when no payment exists for {@code id}
     */
    public Payment findById(UUID id) {
        return paymentRepository.findById(id)
                .orElseThrow(() -> new PaymentNotFoundException(id));
    }
}
