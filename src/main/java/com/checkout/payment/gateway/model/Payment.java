package com.checkout.payment.gateway.model;

import com.checkout.payment.gateway.enums.PaymentStatus;
import java.util.UUID;

public record Payment(
    UUID id,
    PaymentStatus status,
    String cardNumberLastFour,
    int expiryMonth,
    int expiryYear,
    String currency,
    long amount) {

  public Payment {
    if (status != PaymentStatus.AUTHORIZED && status != PaymentStatus.DECLINED) {
      throw new IllegalArgumentException("A stored payment must be Authorized or Declined");
    }
    if (cardNumberLastFour == null || !cardNumberLastFour.matches("[0-9]{4}")) {
      throw new IllegalArgumentException("Last four card digits must contain exactly four digits");
    }
  }
}