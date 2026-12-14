package com.checkout.payment.gateway.model;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.checkout.payment.gateway.enums.PaymentStatus;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class PaymentTest {

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {"001", "00001", "000a", "000١", "2222405343240001"})
  void preventsInvalidOrFullCardNumbersFromEnteringStoredPayment(String lastFour) {
    assertThatThrownBy(() -> new Payment(UUID.randomUUID(), PaymentStatus.AUTHORIZED, lastFour,
        7, 2026, "GBP", 100L))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageNotContaining("2222405343240001");
  }

  @ParameterizedTest
  @NullSource
  @EnumSource(value = PaymentStatus.class, names = "REJECTED")
  void preventsNonFinalStatusesFromEnteringStoredPayment(PaymentStatus status) {
    assertThatThrownBy(() -> new Payment(UUID.randomUUID(), status, "0001", 7, 2026, "GBP", 100L))
        .isInstanceOf(IllegalArgumentException.class);
  }
}