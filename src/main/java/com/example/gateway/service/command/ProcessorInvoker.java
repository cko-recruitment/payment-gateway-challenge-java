package com.example.gateway.service.command;

import com.example.gateway.domain.GatewayErrorCode;
import com.example.gateway.domain.PaymentStatus;
import com.example.gateway.routing.PaymentProcessor;
import com.example.gateway.routing.ProcessorRequest;
import com.example.gateway.routing.ProcessorResult;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;
import org.apache.hc.core5.http.ConnectionRequestTimeoutException;
import org.springframework.stereotype.Component;

/**
 * Thin invocation seam between the command service and a {@link PaymentProcessor}.
 *
 * <p>INV-3: this is the only place where a thrown downstream failure is turned into gateway
 * vocabulary, so the command service never sees a transport exception or a processor-specific code.
 *
 * <p>INV-5: every outcome that leaves "did the downstream process it?" open becomes
 * {@code UNKNOWN} with {@code retryable=true}, so the command service stores it and refuses to
 * re-enter the processor under the same idempotency key.
 *
 * <p>Deliberately narrow: this class only translates <em>exceptions</em>. Statuses that arrive as a
 * completed call - including the adapter's 5xx and 4xx mapping - are the adapter's business.
 */
@Component
public class ProcessorInvoker {

    /** Simple name of framework timeout types that are not on this project's compile classpath. */
    private static final String READ_TIMEOUT_EXCEPTION = "ReadTimeoutException";

    /**
     * Invokes the processor, translating any thrown failure into a terminal {@code UNKNOWN}.
     *
     * @param processor routed processor implementation
     * @param request   processor-facing request carrying the PCI payload
     * @return the processor conclusion, or {@code UNKNOWN} when the call threw
     */
    public ProcessorResult invoke(PaymentProcessor processor, ProcessorRequest request) {
        try {
            return processor.authorize(request);
        } catch (RuntimeException failure) {
            // Connectivity first: an unreachable host - or a connection that could never be leased
            // from the pool - means the request definitely never reached the bank, which is the more
            // specific of the two conclusions.
            if (causeChainMatches(failure, cause -> cause instanceof ConnectException
                    || cause instanceof UnknownHostException
                    || cause instanceof NoRouteToHostException
                    || cause instanceof ConnectionRequestTimeoutException)) {
                return unknown(GatewayErrorCode.PROCESSOR_UNAVAILABLE);
            }
            if (causeChainMatches(failure, ProcessorInvoker::isTimeoutCause)) {
                return unknown(GatewayErrorCode.PROCESSOR_TIMEOUT);
            }
            // Anything else is a gateway-side failure whose downstream effect we cannot know.
            return unknown(GatewayErrorCode.GATEWAY_INTERNAL_ERROR);
        }
    }

    private static boolean isTimeoutCause(Throwable candidate) {
        return candidate instanceof SocketTimeoutException
                || candidate instanceof HttpTimeoutException
                || candidate instanceof TimeoutException
                || READ_TIMEOUT_EXCEPTION.equals(candidate.getClass().getSimpleName());
    }

    private static boolean causeChainMatches(Throwable failure, Predicate<Throwable> predicate) {
        Throwable candidate = failure;
        while (candidate != null) {
            if (predicate.test(candidate)) {
                return true;
            }
            Throwable cause = candidate.getCause();
            if (cause == candidate) {
                // Defensive: a self-referencing cause would otherwise loop forever.
                return false;
            }
            candidate = cause;
        }
        return false;
    }

    private static ProcessorResult unknown(GatewayErrorCode gatewayErrorCode) {
        return new ProcessorResult(PaymentStatus.UNKNOWN, gatewayErrorCode, true, null);
    }
}
