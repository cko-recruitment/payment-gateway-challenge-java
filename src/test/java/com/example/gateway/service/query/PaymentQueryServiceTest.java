package com.example.gateway.service.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;

import com.example.gateway.domain.Payment;
import com.example.gateway.domain.PaymentStatus;
import com.example.gateway.exception.PaymentNotFoundException;
import com.example.gateway.repository.PaymentRepository;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * Unit tests for the read path (Charter 8.5).
 *
 * <p>Only the repository is mocked: the read path deliberately has no other collaborators, which
 * {@code ArchitectureTest} enforces structurally.
 */
@ExtendWith(MockitoExtension.class)
class PaymentQueryServiceTest {

    private static final UUID PAYMENT_ID = UUID.fromString("0f3b2c1a-9d8e-4f70-8a11-5c6b7d8e9f01");

    @Mock
    private PaymentRepository paymentRepository;

    @Test
    void findByIdReturnsResponseWhenPresent() {
        Payment stored = payment();
        given(paymentRepository.findById(PAYMENT_ID)).willReturn(Optional.of(stored));

        Payment found = new PaymentQueryService(paymentRepository).findById(PAYMENT_ID);

        assertThat(found).isEqualTo(stored);
    }

    @Test
    void findByIdThrowsPaymentNotFoundWhenMissing() {
        given(paymentRepository.findById(PAYMENT_ID)).willReturn(Optional.empty());

        assertThatThrownBy(() -> new PaymentQueryService(paymentRepository).findById(PAYMENT_ID))
                .isInstanceOf(PaymentNotFoundException.class)
                .hasMessageContaining(PAYMENT_ID.toString());
    }

    private static Payment payment() {
        return new Payment(
                PAYMENT_ID,
                PaymentStatus.AUTHORIZED,
                null,
                false,
                "4242",
                12,
                2030,
                "USD",
                1000L,
                "ref-1",
                "merchant-a",
                "auth-1",
                Instant.parse("2026-01-01T00:00:00Z"));
    }
}
