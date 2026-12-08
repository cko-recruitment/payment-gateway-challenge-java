package com.example.gateway.observability;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Registers {@link ApiObservabilityInterceptor} for the payment API only.
 *
 * <p>The registry is resolved through {@link ObjectProvider} on purpose: {@code WebMvcConfigurer}
 * beans are part of the {@code @WebMvcTest} slice, which has no {@code MeterRegistry}. Without the
 * provider the controller slice tests would fail to start; with it they simply run without the
 * interceptor, while the real application always has a registry and therefore always times calls.
 */
@Configuration
public class ObservabilityConfiguration implements WebMvcConfigurer {

    private static final String PAYMENT_API_PATTERN = "/payments/**";

    private final ObjectProvider<MeterRegistry> meterRegistry;

    public ObservabilityConfiguration(ObjectProvider<MeterRegistry> meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        MeterRegistry available = meterRegistry.getIfAvailable();
        if (available != null) {
            registry.addInterceptor(new ApiObservabilityInterceptor(available))
                    .addPathPatterns(PAYMENT_API_PATTERN);
        }
    }
}
