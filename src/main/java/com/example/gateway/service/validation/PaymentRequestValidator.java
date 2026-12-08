package com.example.gateway.service.validation;

import com.example.gateway.api.model.PaymentRequest;
import com.example.gateway.api.model.PaymentSource;
import com.example.gateway.domain.GatewayErrorCode;
import java.time.YearMonth;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Business-rule validation that OpenAPI cannot express (Charter section 9).
 *
 * <p>Pure function: no I/O, no clock injection, no persistence. Amount bounds are *not* checked
 * here — {@code minimum}/{@code maximum} on the OpenAPI schema already cover them.
 *
 * <p>INV-3: the failure result is a bare {@link GatewayErrorCode}; the offending value (especially
 * the card number) never leaves this class, so it cannot leak into an error response.
 */
@Component
public class PaymentRequestValidator {

    private static final Set<String> SUPPORTED_CURRENCIES = Set.of("USD", "EUR", "GBP");

    /**
     * Validates the business rules of an authorization request.
     *
     * @param request schema-valid request
     * @return empty when valid, otherwise {@link GatewayErrorCode#INVALID_REQUEST}
     */
    public Optional<GatewayErrorCode> validate(PaymentRequest request) {
        if (request == null || request.getSource() == null) {
            return invalid();
        }
        PaymentSource source = request.getSource();
        if (!passesLuhn(source.getCardNumber())) {
            return invalid();
        }
        if (!isSupportedCurrency(request.getCurrency())) {
            return invalid();
        }
        if (isExpired(source.getExpiryMonth(), source.getExpiryYear())) {
            return invalid();
        }
        return Optional.empty();
    }

    private boolean isSupportedCurrency(String currency) {
        return currency != null && SUPPORTED_CURRENCIES.contains(currency.toUpperCase(Locale.ROOT));
    }

    private boolean isExpired(Integer expiryMonth, Integer expiryYear) {
        if (expiryMonth == null || expiryYear == null) {
            return true;
        }
        // A card is valid through the end of its expiry month, so only strictly earlier months
        // count as expired.
        return YearMonth.of(expiryYear, expiryMonth).isBefore(YearMonth.now());
    }

    private boolean passesLuhn(String cardNumber) {
        if (cardNumber == null || cardNumber.isBlank()) {
            return false;
        }
        int sum = 0;
        boolean doubleDigit = false;
        for (int i = cardNumber.length() - 1; i >= 0; i--) {
            char character = cardNumber.charAt(i);
            if (!Character.isDigit(character)) {
                return false;
            }
            int digit = character - '0';
            if (doubleDigit) {
                digit *= 2;
                if (digit > 9) {
                    digit -= 9;
                }
            }
            sum += digit;
            doubleDigit = !doubleDigit;
        }
        return sum % 10 == 0;
    }

    private Optional<GatewayErrorCode> invalid() {
        return Optional.of(GatewayErrorCode.INVALID_REQUEST);
    }
}
