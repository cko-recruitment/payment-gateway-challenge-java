package com.checkout.payment.gateway.validation;

import com.checkout.payment.gateway.model.PostPaymentRequest;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.YearMonth;

public class FutureExpiryValidator
    implements ConstraintValidator<FutureExpiry, PostPaymentRequest> {

  private final Clock clock;

  public FutureExpiryValidator(Clock clock) {
    this.clock = clock;
  }

  @Override
  public boolean isValid(PostPaymentRequest request, ConstraintValidatorContext context) {
    if (request == null || request.expiryMonth() == null || request.expiryYear() == null
        || request.expiryMonth() < 1 || request.expiryMonth() > 12) {
      return true;
    }

    try {
      return YearMonth.of(request.expiryYear(), request.expiryMonth())
          .isAfter(YearMonth.now(clock));
    } catch (DateTimeException exception) {
      return false;
    }
  }
}