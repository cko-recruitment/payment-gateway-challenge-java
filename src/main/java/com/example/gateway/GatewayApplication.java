package com.example.gateway;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.Module;
import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;
import org.openapitools.jackson.nullable.JsonNullableModule;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Composition root for the payment gateway.
 *
 * <p>{@code @EnableScheduling} is required by INV-2: {@code IdempotencyService.cleanupExpired()}
 * is a {@code @Scheduled} sweep of expired idempotency slots (SPEC 2.5). Without it the PENDING
 * TTL would never be enforced.
 */
@OpenAPIDefinition(info = @Info(
        title = "Payment Gateway API",
        version = "1.0.0",
        description = "Authorize card payments against a bank simulator, with four terminal "
                + "states and idempotent replay. The contract-first source of truth is "
                + "openapi/payment-gateway.yaml."))
@SpringBootApplication
@EnableScheduling
public class GatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(GatewayApplication.class, args);
    }

    /**
     * Generated models declare nullable properties as {@code JsonNullable}; without this module
     * Jackson would serialize the wrapper object instead of the contract's value/null.
     */
    @Bean
    public Module jsonNullableModule() {
        return new JsonNullableModule();
    }

    /**
     * SPEC 3.4 forbids {@code detail} and {@code instance} in problem responses. The generated
     * RFC 7807 model carries a nullable {@code instance}, so null properties are omitted rather
     * than rendered as {@code "instance": null}.
     */
    @Bean
    public Jackson2ObjectMapperBuilderCustomizer omitNullProperties() {
        return builder -> builder.serializationInclusion(JsonInclude.Include.NON_NULL);
    }
}
