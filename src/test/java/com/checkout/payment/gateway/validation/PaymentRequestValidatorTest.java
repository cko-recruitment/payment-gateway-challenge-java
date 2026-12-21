package com.checkout.payment.gateway.validation;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.checkout.payment.gateway.exception.PaymentValidationException;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PaymentRequestValidatorTest {

  private final PaymentRequestValidator validator = new PaymentRequestValidator(
      Clock.fixed(Instant.parse("2025-01-15T00:00:00Z"), ZoneOffset.UTC));

  @Test
  void acceptsCurrentExpiryMonthAndLeadingZeroCvv() {
    PostPaymentRequest request = validRequest();
    request.setExpiryMonth(1);
    request.setExpiryYear(2025);
    request.setCvv("012");

    assertDoesNotThrow(() -> validator.validate(request));
  }

  @Test
  void rejectsExpiredCard() {
    PostPaymentRequest request = validRequest();
    request.setExpiryMonth(12);
    request.setExpiryYear(2024);

    PaymentValidationException exception =
        assertThrows(PaymentValidationException.class, () -> validator.validate(request));
    assertEquals("expiry_date: must be in the current or a future month", exception.getErrors().get(0));
  }

  @Test
  void rejectsEarlierMonthInCurrentYear() {
    PaymentRequestValidator octoberValidator = new PaymentRequestValidator(
        Clock.fixed(Instant.parse("2025-10-15T00:00:00Z"), ZoneOffset.UTC));
    PostPaymentRequest request = validRequest();
    request.setExpiryMonth(1);
    request.setExpiryYear(2025);

    assertThrows(PaymentValidationException.class, () -> octoberValidator.validate(request));
  }

  @Test
  void rejectsMissingExpiryValues() {
    PostPaymentRequest request = validRequest();
    request.setExpiryMonth(null);
    request.setExpiryYear(null);

    PaymentValidationException exception =
        assertThrows(PaymentValidationException.class, () -> validator.validate(request));
    assertEquals(
        List.of("expiry_month: is required", "expiry_year: is required"),
        exception.getErrors());
  }

  @Test
  void rejectsMissingExpiryYearWhenMonthIsPresent() {
    PostPaymentRequest request = validRequest();
    request.setExpiryYear(null);

    PaymentValidationException exception =
        assertThrows(PaymentValidationException.class, () -> validator.validate(request));
    assertEquals(List.of("expiry_year: is required"), exception.getErrors());
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 13})
  void rejectsExpiryMonthOutsideRange(int month) {
    PostPaymentRequest request = validRequest();
    request.setExpiryMonth(month);

    assertThrows(PaymentValidationException.class, () -> validator.validate(request));
  }

  @ParameterizedTest
  @ValueSource(ints = {14, 19})
  void acceptsCardNumberLengthBoundaries(int length) {
    PostPaymentRequest request = validRequest();
    request.setCardNumber("1".repeat(length));

    assertDoesNotThrow(() -> validator.validate(request));
  }

  @ParameterizedTest
  @ValueSource(ints = {13, 20})
  void rejectsCardNumbersOutsideLengthRange(int length) {
    PostPaymentRequest request = validRequest();
    request.setCardNumber("1".repeat(length));

    assertThrows(PaymentValidationException.class, () -> validator.validate(request));
  }

  @Test
  void rejectsNonNumericCardNumber() {
    PostPaymentRequest request = validRequest();
    request.setCardNumber("22224053432488a7");

    assertThrows(PaymentValidationException.class, () -> validator.validate(request));
  }

  @Test
  void rejectsUnsupportedCurrencyAndMalformedCvv() {
    PostPaymentRequest request = validRequest();
    request.setCurrency("CAD");
    request.setCvv("12x");

    PaymentValidationException exception =
        assertThrows(PaymentValidationException.class, () -> validator.validate(request));
    assertEquals(2, exception.getErrors().size());
  }

  @Test
  void rejectsBlankCurrencyAndShortCvv() {
    PostPaymentRequest request = validRequest();
    request.setCurrency(" ");
    request.setCvv("12");

    PaymentValidationException exception =
        assertThrows(PaymentValidationException.class, () -> validator.validate(request));
    assertEquals(2, exception.getErrors().size());
    assertEquals("currency: is required", exception.getErrors().get(0));
  }

  @Test
  void rejectsCurrencyWithIncorrectLength() {
    PostPaymentRequest request = validRequest();
    request.setCurrency("GB");

    PaymentValidationException exception =
        assertThrows(PaymentValidationException.class, () -> validator.validate(request));
    assertEquals("currency: must be one of GBP, USD, EUR", exception.getErrors().get(0));
  }

  @Test
  void rejectsZeroAmountAndInvalidExpiryMonth() {
    PostPaymentRequest request = validRequest();
    request.setAmount(0);
    request.setExpiryMonth(13);

    PaymentValidationException exception =
        assertThrows(PaymentValidationException.class, () -> validator.validate(request));
    assertEquals(2, exception.getErrors().size());
  }

  @Test
  void collectsAllValidationErrors() {
    PaymentValidationException exception =
        assertThrows(PaymentValidationException.class, () -> validator.validate(new PostPaymentRequest()));

    assertEquals(6, exception.getErrors().size());
  }

  @Test
  void rejectsNullRequest() {
    PaymentValidationException exception =
        assertThrows(PaymentValidationException.class, () -> validator.validate(null));

    assertEquals(List.of("request: is required"), exception.getErrors());
  }

  private PostPaymentRequest validRequest() {
    PostPaymentRequest request = new PostPaymentRequest();
    request.setCardNumber("2222405343248877");
    request.setExpiryMonth(4);
    request.setExpiryYear(2027);
    request.setCurrency("GBP");
    request.setAmount(100);
    request.setCvv("123");
    return request;
  }
}
