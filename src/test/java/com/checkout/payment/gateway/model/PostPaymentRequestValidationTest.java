package com.checkout.payment.gateway.model;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.validation.Validator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EmptySource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

@SpringJUnitConfig(PostPaymentRequestValidationTest.ValidationConfiguration.class)
class PostPaymentRequestValidationTest {

  private static final String CARD_NUMBER = "2222405343240001";
  private static final String CVV = "012";

  @Autowired
  private Validator validator;

  @ParameterizedTest
  @MethodSource("missingFields")
  void eachFieldIsRequired(PostPaymentRequest request, String field) {
    assertThat(validator.validate(request))
        .extracting(violation -> violation.getPropertyPath().toString())
        .containsExactly(field);
  }

  static Stream<Arguments> missingFields() {
    return Stream.of(
        Arguments.of(new PostPaymentRequest(null, 7, 2026, "GBP", 100L, CVV), "cardNumber"),
        Arguments.of(new PostPaymentRequest(CARD_NUMBER, null, 2026, "GBP", 100L, CVV),
            "expiryMonth"),
        Arguments.of(new PostPaymentRequest(CARD_NUMBER, 7, null, "GBP", 100L, CVV),
            "expiryYear"),
        Arguments.of(new PostPaymentRequest(CARD_NUMBER, 7, 2026, null, 100L, CVV), "currency"),
        Arguments.of(new PostPaymentRequest(CARD_NUMBER, 7, 2026, "GBP", null, CVV), "amount"),
        Arguments.of(new PostPaymentRequest(CARD_NUMBER, 7, 2026, "GBP", 100L, null), "cvv"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"00000000000001", "0000000000000000001"})
  void acceptsCardNumberLengthBoundariesWithoutExtraCardRules(String cardNumber) {
    assertThat(validator.validate(
        new PostPaymentRequest(cardNumber, 7, 2026, "GBP", 100L, CVV))).isEmpty();
  }

  @ParameterizedTest
  @EmptySource
  @ValueSource(strings = {"2222405343240", "22224053432400010000", "222240534324000a",
      "2222 405343240001", " 2222405343240001", "222240534324000١"})
  void rejectsInvalidCardNumbers(String cardNumber) {
    assertThat(validator.validate(new PostPaymentRequest(cardNumber, 7, 2026, "GBP", 100L, CVV)))
        .extracting(violation -> violation.getPropertyPath().toString())
        .containsExactly("cardNumber");
  }

  @ParameterizedTest
  @ValueSource(strings = {"012", "0000"})
  void acceptsThreeAndFourDigitCvvsWithLeadingZeroes(String cvv) {
    assertThat(validator.validate(
        new PostPaymentRequest(CARD_NUMBER, 7, 2026, "GBP", 100L, cvv))).isEmpty();
  }

  @ParameterizedTest
  @EmptySource
  @ValueSource(strings = {"12", "12345", "12a", " 123", "١٢٣"})
  void rejectsInvalidCvvs(String cvv) {
    assertThat(validator.validate(new PostPaymentRequest(CARD_NUMBER, 7, 2026, "GBP", 100L, cvv)))
        .extracting(violation -> violation.getPropertyPath().toString())
        .containsExactly("cvv");
  }

  @ParameterizedTest
  @ValueSource(ints = {-1, 0, 13})
  void rejectsMonthsOutsideTheCalendarRange(int month) {
    assertThat(validator.validate(new PostPaymentRequest(CARD_NUMBER, month, 2026, "GBP", 100L,
        CVV))).extracting(violation -> violation.getPropertyPath().toString())
        .containsExactly("expiryMonth");
  }

  @ParameterizedTest
  @CsvSource({"1, 2026, false", "6, 2026, false", "7, 2026, true", "12, 2026, true",
      "1, 2027, true", "12, 2025, false", "1, 0, false", "1, -1, false",
      "1, 2147483647, false", "1, -2147483648, false"})
  void validatesExpiryAsACombinedFutureMonth(int month, int year, boolean valid) {
    assertThat(validator.validate(
        new PostPaymentRequest(CARD_NUMBER, month, year, "GBP", 100L, CVV)).isEmpty())
        .isEqualTo(valid);
  }

  @ParameterizedTest
  @ValueSource(strings = {"GBP", "USD", "EUR"})
  void acceptsOnlyTheThreeSupportedCurrencies(String currency) {
    assertThat(validator.validate(
        new PostPaymentRequest(CARD_NUMBER, 7, 2026, currency, 100L, CVV))).isEmpty();
  }

  @ParameterizedTest
  @EmptySource
  @ValueSource(strings = {" ", "JPY", "gbp", "GB", "GBPP", "US1", " EUR"})
  void rejectsUnsupportedOrMalformedCurrencyCodes(String currency) {
    assertThat(validator.validate(new PostPaymentRequest(CARD_NUMBER, 7, 2026, currency, 100L,
        CVV))).extracting(violation -> violation.getPropertyPath().toString())
        .containsExactly("currency");
  }

  @ParameterizedTest
  @ValueSource(longs = {1, 2147483648L, Long.MAX_VALUE})
  void acceptsPositiveIntegerAmountsBeyondTheOldIntRange(long amount) {
    assertThat(validator.validate(
        new PostPaymentRequest(CARD_NUMBER, 7, 2026, "GBP", amount, CVV))).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(longs = {0, -1, Long.MIN_VALUE})
  void rejectsNonPositiveAmounts(long amount) {
    assertThat(validator.validate(new PostPaymentRequest(CARD_NUMBER, 7, 2026, "GBP", amount,
        CVV))).extracting(violation -> violation.getPropertyPath().toString())
        .containsExactly("amount");
  }

  @Test
  void requestStringOutputAndValidationMessagesDoNotEchoSensitiveInput() {
    PostPaymentRequest request = new PostPaymentRequest(CARD_NUMBER + "x", 7, 2026, "GBP",
        100L, CVV + "x");

    assertThat(request.toString()).doesNotContain(CARD_NUMBER, CVV);
    assertThat(validator.validate(request)).hasSize(2).allSatisfy(violation ->
        assertThat(violation.getMessage()).doesNotContain(CARD_NUMBER, CVV));
  }

  @TestConfiguration(proxyBeanMethods = false)
  @Import(ValidationAutoConfiguration.class)
  static class ValidationConfiguration {

    @Bean
    Clock clock() {
      return Clock.fixed(Instant.parse("2026-06-15T12:00:00Z"), ZoneOffset.UTC);
    }
  }
}