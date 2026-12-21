package com.checkout.payment.gateway.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class PostPaymentRequestTest {

  @Test
  void formatsExpiryDateWithTwoDigitMonth() {
    PostPaymentRequest request = new PostPaymentRequest();
    request.setExpiryMonth(4);
    request.setExpiryYear(2027);

    assertEquals("04/2027", request.getExpiryDate());
  }

  @Test
  void expiryDateIsNullWhenEitherPartIsMissing() {
    PostPaymentRequest request = new PostPaymentRequest();
    request.setExpiryMonth(4);

    assertNull(request.getExpiryDate());

    request.setExpiryMonth(null);
    request.setExpiryYear(2027);
    assertNull(request.getExpiryDate());
  }
}
