package com.example.gateway.service.command;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.gateway.domain.GatewayErrorCode;
import com.example.gateway.domain.PaymentStatus;
import com.example.gateway.routing.PaymentProcessor;
import com.example.gateway.routing.ProcessorRequest;
import com.example.gateway.routing.ProcessorResult;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.TimeoutException;
import org.apache.hc.core5.http.ConnectionRequestTimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

/**
 * Unit tests for {@link ProcessorInvoker}'s exception mapping (SPEC section 6).
 *
 * <p>Only the four cases this class owns are asserted here. 5xx and bank-4xx mapping belong to
 * {@code BankSimulatorAdapter} (Slice 3) and are deliberately not repeated.
 */
class ProcessorInvokerTest {

    private final ProcessorInvoker invoker = new ProcessorInvoker();

    private final ProcessorRequest request = new ProcessorRequest(
            "4242424242424242", "123", 12, 2030, "USD", 1000L, "merchant-a", "ref-1");

    @Test
    void normalResultPassesThroughUnchanged() {
        ProcessorResult authorized = new ProcessorResult(PaymentStatus.AUTHORIZED, null, false, "auth-1");

        ProcessorResult result = invoker.invoke(processor -> authorized, request);

        assertThat(result).isSameAs(authorized);
    }

    @Test
    void connectionExceptionMappedToProcessorUnavailable() {
        // Real shape of a transport failure: the wrapper carries the real ConnectException.
        ProcessorResult result = invoker.invoke(
                failing(new ResourceAccessException("I/O error", new ConnectException("Connection refused"))),
                request);

        assertThat(result.status()).isEqualTo(PaymentStatus.UNKNOWN);
        assertThat(result.gatewayErrorCode()).isEqualTo(GatewayErrorCode.PROCESSOR_UNAVAILABLE);
        assertThat(result.retryable()).isTrue();
        assertThat(result.authorizationCode()).isNull();
    }

    @Test
    void timeoutExceptionMappedToProcessorTimeout() {
        ProcessorResult readTimeout = invoker.invoke(
                failing(new ResourceAccessException("I/O error",
                        new SocketTimeoutException("Read timed out"))),
                request);

        assertThat(readTimeout.status()).isEqualTo(PaymentStatus.UNKNOWN);
        assertThat(readTimeout.gatewayErrorCode()).isEqualTo(GatewayErrorCode.PROCESSOR_TIMEOUT);
        assertThat(readTimeout.retryable()).isTrue();
        assertThat(readTimeout.authorizationCode()).isNull();

        // Timeouts arrive in several JDK shapes; all of them must reach PROCESSOR_TIMEOUT.
        assertThat(mappedCode(new TimeoutException("timed out")))
                .isEqualTo(GatewayErrorCode.PROCESSOR_TIMEOUT);
        assertThat(mappedCode(new HttpTimeoutException("request timed out")))
                .isEqualTo(GatewayErrorCode.PROCESSOR_TIMEOUT);
        assertThat(mappedCode(new ReadTimeoutException("read timed out")))
                .isEqualTo(GatewayErrorCode.PROCESSOR_TIMEOUT);
    }

    @Test
    void runtimeExceptionMappedToGatewayInternalError() {
        ProcessorResult result = invoker.invoke(failing(new IllegalStateException("boom")), request);

        assertThat(result.status()).isEqualTo(PaymentStatus.UNKNOWN);
        assertThat(result.gatewayErrorCode()).isEqualTo(GatewayErrorCode.GATEWAY_INTERNAL_ERROR);
        assertThat(result.retryable()).isTrue();
        assertThat(result.authorizationCode()).isNull();
    }

    @Test
    void poolLeaseTimeoutMappedToProcessorUnavailable() {
        // The 1 s connectionRequestTimeout fires when the pool has no free socket: the request never
        // left the JVM, so this is "definitely never reached the bank", not an uncertain outcome.
        ProcessorResult result = invoker.invoke(
                failing(new ResourceAccessException("Timeout waiting for connection from pool",
                        new ConnectionRequestTimeoutException("Timeout deadline elapsed"))),
                request);

        assertThat(result.status()).isEqualTo(PaymentStatus.UNKNOWN);
        assertThat(result.gatewayErrorCode()).isEqualTo(GatewayErrorCode.PROCESSOR_UNAVAILABLE);
        assertThat(result.retryable()).isTrue();
        assertThat(result.authorizationCode()).isNull();
    }

    private GatewayErrorCode mappedCode(Throwable cause) {
        return invoker.invoke(failing(cause), request).gatewayErrorCode();
    }

    private static PaymentProcessor failing(Throwable cause) {
        return ignored -> {
            throw new IllegalStateException("processor invocation failed", cause);
        };
    }

    /** Stand-in for {@code io.netty.handler.timeout.ReadTimeoutException}, not on the classpath. */
    private static final class ReadTimeoutException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        ReadTimeoutException(String message) {
            super(message);
        }
    }
}
