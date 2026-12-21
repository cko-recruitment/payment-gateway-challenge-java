package com.checkout.payment.gateway.exception;

public class PaymentNotFoundException extends RuntimeException {

  public PaymentNotFoundException() {
    super("Payment not found");
  }
}
