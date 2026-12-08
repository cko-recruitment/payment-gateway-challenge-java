package com.example.gateway.routing;

/**
 * Processor-facing authorization request.
 *
 * <p>PCI-BOUNDARY: the only place where raw PAN/CVV may exist. This type is created from the
 * inbound request in the command service, passed once to the processor, and dropped afterwards —
 * it is never persisted, logged or returned.
 *
 * @param cardNumber      full PAN, PCI-restricted
 * @param cvv             card verification value, PCI-restricted
 * @param expiryMonth     card expiry month
 * @param expiryYear      card expiry year
 * @param currency        ISO 4217 currency code
 * @param amount          amount in the minor unit of {@code currency}
 * @param merchantAccount acquiring account used for routing
 * @param referenceId     merchant-side business reference, may be null
 */
public record ProcessorRequest(
        String cardNumber,
        String cvv,
        int expiryMonth,
        int expiryYear,
        String currency,
        long amount,
        String merchantAccount,
        String referenceId
) {
}
