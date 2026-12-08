package com.example.gateway.config;

import java.time.Duration;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

/**
 * Outbound HTTP client for {@code BankSimulatorAdapter}, backed by Apache HttpClient 5.
 *
 * <p>INV-5: the bank call must never hang. Every wait is bounded - pool lease 1 s, response 5 s
 * (matching SPEC 5.1's timeout example), connect 2 s - so a slow or saturated downstream resolves to
 * a stored {@code UNKNOWN} instead of pinning a request thread. A pool-lease timeout happens before
 * the request leaves the JVM, so {@code ProcessorInvoker} maps it to
 * {@code PROCESSOR_UNAVAILABLE} ("definitely never reached the bank").
 *
 * <p>Kept out of {@code GatewayApplication} on purpose: plain {@code @Configuration} classes are not
 * part of the {@code @WebMvcTest} slice, so controller tests never build an HTTP client.
 */
@Configuration
public class HttpClientConfiguration {

    private static final int MAX_TOTAL_CONNECTIONS = 50;

    private static final int MAX_CONNECTIONS_PER_ROUTE = 20;

    /** Re-validate a pooled socket that has been idle this long before reusing it. */
    @Bean
    public PoolingHttpClientConnectionManager bankConnectionManager() {
        PoolingHttpClientConnectionManager manager = new PoolingHttpClientConnectionManager();
        manager.setMaxTotal(MAX_TOTAL_CONNECTIONS);
        manager.setDefaultMaxPerRoute(MAX_CONNECTIONS_PER_ROUTE);
        manager.setValidateAfterInactivity(TimeValue.ofSeconds(2));
        return manager;
    }

    @Bean
    public CloseableHttpClient bankHttpClient(PoolingHttpClientConnectionManager bankConnectionManager) {
        return HttpClients.custom()
                .setConnectionManager(bankConnectionManager)
                .evictIdleConnections(TimeValue.ofSeconds(30))
                .evictExpiredConnections()
                // Single source of timeout truth: the Apache client owns every wait, so the
                // RestTemplate below stays a thin wrapper (Spring 6.1's factory cannot have
                // per-request timeouts applied on top of a pre-configured client).
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setConnectionRequestTimeout(Timeout.ofSeconds(1))
                        .setConnectTimeout(Timeout.ofSeconds(2))
                        .setResponseTimeout(Timeout.ofSeconds(5))
                        .build())
                .build();
    }

    @Bean
    public RestTemplate restTemplate(CloseableHttpClient bankHttpClient) {
        return new RestTemplate(new HttpComponentsClientHttpRequestFactory(bankHttpClient));
    }
}
