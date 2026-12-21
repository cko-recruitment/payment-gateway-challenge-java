package com.checkout.payment.gateway.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.model.Payment;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PaymentsRepositoryTest {

  private final PaymentsRepository repository = new PaymentsRepository();

  @Test
  void returnsPaymentAfterItIsAdded() {
    Payment payment = new Payment(
        UUID.randomUUID(), PaymentStatus.AUTHORIZED, "auth-code", "8877", 4, 2027, "GBP", 100);

    repository.add(payment);

    assertEquals(payment, repository.get(payment.id()).orElseThrow());
  }

  @Test
  void returnsEmptyWhenPaymentDoesNotExist() {
    assertTrue(repository.get(UUID.randomUUID()).isEmpty());
  }
}
