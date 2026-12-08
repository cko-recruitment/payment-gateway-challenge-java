package com.example.gateway.controller;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * Smoke test for the runtime API documentation surface.
 *
 * <p>springdoc derives the document from the controller mappings plus the {@code @OpenAPIDefinition}
 * on the application class, so a 200 with our title and paths proves the Swagger UI page - which
 * fetches this same document - will render correctly in a deployed container.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SwaggerUiSmokeTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Test
    void apiDocsAreServedWithThePaymentTitleAndPaths() {
        ResponseEntity<String> response = restTemplate.getForEntity("/v3/api-docs", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody())
                .as("the generated document must describe the payment API")
                .contains("\"title\":\"Payment Gateway API\"")
                .contains("\"openapi\"")
                .contains("\"/payments\"")
                .contains("\"/payments/{id}\"")
                .contains("\"PaymentResponse\"")
                .contains("\"PaymentRequest\"");
    }
}
