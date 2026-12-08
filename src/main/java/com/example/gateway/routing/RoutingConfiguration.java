package com.example.gateway.routing;

import com.example.gateway.processor.BankSimulatorAdapter;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires merchant accounts to their processor (INV-4: adding a processor is configuration, not a
 * core-service change). Lives in a dedicated {@code @Configuration} so {@code @WebMvcTest} contexts -
 * which exclude processor {@code @Component} beans - never try to build it.
 */
@Configuration
public class RoutingConfiguration {

    /**
     * The default {@code merchant-a} keeps the demo/curl suite working out of the box; production
     * overrides it via {@code application.yml} {@code bank.merchant-accounts}.
     */
    @Bean
    public RoutingEngine routingEngine(
            BankSimulatorAdapter bankSimulatorAdapter,
            @Value("${bank.merchant-accounts:merchant-a}") List<String> merchantAccounts) {
        Map<String, PaymentProcessor> routes = merchantAccounts.stream()
                .collect(Collectors.toMap(Function.identity(), account -> bankSimulatorAdapter));
        return new RoutingEngine(routes);
    }
}
