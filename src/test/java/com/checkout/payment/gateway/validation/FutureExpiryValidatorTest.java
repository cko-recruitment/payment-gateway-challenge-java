package com.checkout.payment.gateway.validation;

import static org.assertj.core.api.Assertions.assertThat;

import com.checkout.payment.gateway.model.PostPaymentRequest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class FutureExpiryValidatorTest {

  @ParameterizedTest
  @CsvSource({"2026-06-30T23:59:59Z, 7, 2026, true",
      "2026-07-01T00:00:00Z, 7, 2026, false",
      "2026-12-31T23:59:59Z, 1, 2027, true",
      "2027-01-01T00:00:00Z, 1, 2027, false"})
  void usesTheInjectedClockAtUtcMonthAndYearBoundaries(String now, int month, int year,
      boolean valid) {
    Clock clock = Clock.fixed(Instant.parse(now), ZoneOffset.UTC);
    FutureExpiryValidator validator = new FutureExpiryValidator(clock);
    PostPaymentRequest request = new PostPaymentRequest("2222405343240001", month, year,
        "GBP", 100L, "012");

    assertThat(validator.isValid(request, null)).isEqualTo(valid);
  }
}