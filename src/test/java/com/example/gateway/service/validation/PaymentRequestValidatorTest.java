package com.example.gateway.service.validation;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.gateway.api.model.PaymentRequest;
import com.example.gateway.api.model.PaymentSource;
import com.example.gateway.domain.GatewayErrorCode;
import java.time.YearMonth;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the business rules delegated to {@link PaymentRequestValidator}.
 *
 * <p>Amount bounds are intentionally absent: they belong to the OpenAPI schema
 * (SPEC section 9).
 */
class PaymentRequestValidatorTest {

    private final PaymentRequestValidator validator = new PaymentRequestValidator();

    @Test
    void validLuhnPassesValidation() {
        PaymentRequest request = request("4242424242424242", "USD", YearMonth.now().plusYears(1));

        assertThat(validator.validate(request)).isEmpty();
    }

    @Test
    void invalidLuhnFailsValidation() {
        PaymentRequest request = request("4242424242424241", "USD", YearMonth.now().plusYears(1));

        assertThat(validator.validate(request)).contains(GatewayErrorCode.INVALID_REQUEST);
    }

    @Test
    void whitelistedCurrencyPassesValidation() {
        assertThat(validator.validate(request("4242424242424242", "USD", YearMonth.now().plusYears(1))))
                .isEmpty();
        assertThat(validator.validate(request("4242424242424242", "EUR", YearMonth.now().plusYears(1))))
                .isEmpty();
        assertThat(validator.validate(request("4242424242424242", "GBP", YearMonth.now().plusYears(1))))
                .isEmpty();
    }

    @Test
    void nonWhitelistedCurrencyFailsValidation() {
        PaymentRequest request = request("4242424242424242", "JPY", YearMonth.now().plusYears(1));

        assertThat(validator.validate(request)).contains(GatewayErrorCode.INVALID_REQUEST);
    }

    @Test
    void futureExpiryPassesValidation() {
        PaymentRequest request = request("4242424242424242", "USD", YearMonth.now().plusMonths(1));

        assertThat(validator.validate(request)).isEmpty();
    }

    @Test
    void pastExpiryFailsValidation() {
        PaymentRequest request = request("4242424242424242", "USD", YearMonth.now().minusMonths(1));

        assertThat(validator.validate(request)).contains(GatewayErrorCode.INVALID_REQUEST);
    }

    private PaymentRequest request(String cardNumber, String currency, YearMonth expiry) {
        PaymentSource source = new PaymentSource();
        source.setType(PaymentSource.TypeEnum.CARD);
        source.setCardNumber(cardNumber);
        source.setCvv("123");
        source.setExpiryMonth(expiry.getMonthValue());
        source.setExpiryYear(expiry.getYear());

        PaymentRequest request = new PaymentRequest();
        request.setMerchantAccount("merchant-a");
        request.setReferenceId("ref-1");
        request.setAmount(1000L);
        request.setCurrency(currency);
        request.setSource(source);
        return request;
    }
}
