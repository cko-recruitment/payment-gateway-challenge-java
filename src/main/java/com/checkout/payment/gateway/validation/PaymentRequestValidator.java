package com.checkout.payment.gateway.validation;

import com.checkout.payment.gateway.exception.PaymentValidationException;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import java.time.Clock;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class PaymentRequestValidator {

  private static final Set<String> SUPPORTED_CURRENCIES = Set.of("GBP", "USD", "EUR");

  private final Clock clock;

  public PaymentRequestValidator(Clock clock) {
    this.clock = clock;
  }

  public void validate(PostPaymentRequest request) {
    List<String> errors = new ArrayList<>();
    if (request == null) {
      throw new PaymentValidationException(List.of("request: is required"));
    }

    validateCardNumber(request.getCardNumber(), errors);
    validateExpiry(request.getExpiryMonth(), request.getExpiryYear(), errors);
    validateCurrency(request.getCurrency(), errors);
    validateAmount(request.getAmount(), errors);
    validateCvv(request.getCvv(), errors);

    if (!errors.isEmpty()) {
      throw new PaymentValidationException(errors);
    }
  }

  private void validateCardNumber(String cardNumber, List<String> errors) {
    if (cardNumber == null || !cardNumber.matches("[0-9]{14,19}")) {
      errors.add("card_number: must contain 14 to 19 digits");
    }
  }

  private void validateExpiry(Integer month, Integer year, List<String> errors) {
    if (month == null) {
      errors.add("expiry_month: is required");
    } else if (month < 1 || month > 12) {
      errors.add("expiry_month: must be between 1 and 12");
    }

    if (year == null) {
      errors.add("expiry_year: is required");
    }

    if (month != null && year != null && month >= 1 && month <= 12) {
      YearMonth currentMonth = YearMonth.now(clock);
      if (year < currentMonth.getYear()
          || (year == currentMonth.getYear() && month < currentMonth.getMonthValue())) {
        errors.add("expiry_date: must be in the current or a future month");
      }
    }
  }

  private void validateCurrency(String currency, List<String> errors) {
    if (currency == null || currency.isBlank()) {
      errors.add("currency: is required");
    } else if (currency.length() != 3 || !SUPPORTED_CURRENCIES.contains(currency)) {
      errors.add("currency: must be one of GBP, USD, EUR");
    }
  }

  private void validateAmount(Integer amount, List<String> errors) {
    if (amount == null) {
      errors.add("amount: is required");
    } else if (amount <= 0) {
      errors.add("amount: must be greater than zero");
    }
  }

  private void validateCvv(String cvv, List<String> errors) {
    if (cvv == null || !cvv.matches("[0-9]{3,4}")) {
      errors.add("cvv: must contain 3 or 4 digits");
    }
  }
}
