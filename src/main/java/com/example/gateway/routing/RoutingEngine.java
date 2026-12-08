package com.example.gateway.routing;

import java.util.Map;
import java.util.Optional;

/**
 * Selects the processor responsible for a merchant account.
 *
 * <p>INV-4: routing is pure lookup; adding a processor never touches the command service.
 *
 * <p>Instantiated by {@code GatewayApplication}'s {@code @Bean} method, not by component scan -
 * the merchant-to-processor map comes from configuration ({@code bank.merchant-accounts}), not
 * from Spring's bean-name convention.
 *
 * <p>Deliberately ignorant of {@link com.example.gateway.domain.PaymentStatus} and
 * {@link com.example.gateway.domain.GatewayErrorCode}: "no route" is expressed as
 * {@link Optional#empty()} and translated into {@code REJECTED / INVALID_REQUEST} by the
 * command service, not here.
 */
public class RoutingEngine {

    private final Map<String, PaymentProcessor> processorsByMerchantAccount;

    public RoutingEngine(Map<String, PaymentProcessor> processorsByMerchantAccount) {
        this.processorsByMerchantAccount = Map.copyOf(processorsByMerchantAccount);
    }

    /**
     * Looks up the processor for the given acquiring account.
     *
     * @param merchantAccount acquiring account identifier
     * @return the processor, or empty when the gateway cannot route the request
     */
    public Optional<PaymentProcessor> select(String merchantAccount) {
        if (merchantAccount == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(processorsByMerchantAccount.get(merchantAccount));
    }
}
