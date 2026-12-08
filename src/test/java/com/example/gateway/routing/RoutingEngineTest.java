package com.example.gateway.routing;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.example.gateway.domain.PaymentStatus;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link RoutingEngine}: pure lookup, no error mapping.
 */
class RoutingEngineTest {

    private final PaymentProcessor processor =
            request -> new ProcessorResult(PaymentStatus.AUTHORIZED, null, false, "auth-1");

    @Test
    void routesKnownMerchantAccountToConfiguredProcessor() {
        RoutingEngine engine = new RoutingEngine(Map.of("merchant-a", processor));

        assertThat(engine.select("merchant-a")).containsSame(processor);
    }

    @Test
    void returnsEmptyOptionalForUnknownMerchantAccount() {
        RoutingEngine engine = new RoutingEngine(Map.of("merchant-a", processor));

        assertThat(engine.select("merchant-b")).isEmpty();
        assertThat(engine.select(null)).isEmpty();
    }

    @Test
    void routingEngineDoesNotReferenceGatewayErrorCodeOrPaymentStatus() {
        JavaClasses routingClasses = new ClassFileImporter()
                .importPackages("com.example.gateway.routing");

        noClasses().that().haveSimpleName("RoutingEngine")
                .should().dependOnClassesThat().haveSimpleName("GatewayErrorCode")
                .because("no-route is mapped to REJECTED by the command service, not by routing")
                .check(routingClasses);

        noClasses().that().haveSimpleName("RoutingEngine")
                .should().dependOnClassesThat().haveSimpleName("PaymentStatus")
                .because("routing must stay free of payment-status knowledge")
                .check(routingClasses);
    }
}
