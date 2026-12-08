package com.example.gateway.observability;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * Actuator surface convergence (SPEC 11.1): only {@code health} and {@code prometheus} are exposed,
 * {@code env} and {@code heapdump} are closed.
 *
 * <p>Full context on a random port: this is the one test that proves the management block in
 * {@code application.yml} is actually effective, not just present.
 *
 * <p>{@code @AutoConfigureObservability} is required because {@code @SpringBootTest} disables
 * metrics export by default (Boot 3.3 test optimisation); without it no Prometheus registry is
 * created and the scrape endpoint can never exist.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureObservability
class ActuatorConfigTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Test
    void healthEndpointIsExposed() {
        assertThat(restTemplate.getForEntity("/actuator/health", String.class).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    @Test
    void prometheusEndpointIsExposed() {
        ResponseEntity<String> response = restTemplate.getForEntity("/actuator/prometheus", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).contains("jvm_");
    }

    @Test
    void envEndpointIsNotExposed() {
        assertThat(restTemplate.getForEntity("/actuator/env", String.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void heapdumpEndpointIsNotExposed() {
        assertThat(restTemplate.getForEntity("/actuator/heapdump", String.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }
}
