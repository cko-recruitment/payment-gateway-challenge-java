package com.example.gateway.processor;

import com.example.gateway.domain.GatewayErrorCode;
import com.example.gateway.domain.PaymentStatus;
import com.example.gateway.routing.PaymentProcessor;
import com.example.gateway.routing.ProcessorRequest;
import com.example.gateway.routing.ProcessorResult;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

/**
 * Adapter for the local bank simulator.
 *
 * <p>INV-3: this class owns the whole downstream error mapping; nothing below it ever sees a
 * bank-specific code.
 *
 * <p>INV-5: every branch that leaves the outcome uncertain (5xx, timeout, unknown transport
 * failure) yields {@link PaymentStatus#UNKNOWN} so the caller stores it and refuses to re-enter
 * the processor under the same idempotency key.
 *
 * <p>INV-1: this is the only class allowed to hold raw PAN/CVV.
 */
@Component
public class BankSimulatorAdapter implements PaymentProcessor {

    private static final Logger LOG = LoggerFactory.getLogger(BankSimulatorAdapter.class);

    private static final String PAYMENTS_PATH = "/payments";

    private final RestTemplate restTemplate;
    private final String bankUrl;

    public BankSimulatorAdapter(RestTemplate restTemplate,
                                @Value("${bank.url:http://localhost:8080}") String bankUrl) {
        this.restTemplate = restTemplate;
        this.bankUrl = bankUrl;
    }

    // PCI-BOUNDARY: the only place where raw PAN/CVV may exist.
    @Override
    public ProcessorResult authorize(ProcessorRequest request) {
        try {
            ResponseEntity<BankResponse> response =
                    restTemplate.postForEntity(bankUrl + PAYMENTS_PATH, toBankRequest(request), BankResponse.class);
            return mapSuccessfulCall(response.getBody());
        } catch (HttpStatusCodeException httpFailure) {
            // Error statuses are mapped here, not in ProcessorInvoker: a 5xx is a *result*, only
            // transport failures are exceptions (SPEC section 6).
            return mapErrorStatus(httpFailure.getStatusCode());
        } catch (ResourceAccessException transportFailure) {
            return mapTransportFailure(transportFailure);
        }
    }

    // PCI-BOUNDARY: PAN/CVV leave the JVM only through this payload.
    private BankPaymentRequest toBankRequest(ProcessorRequest request) {
        return new BankPaymentRequest(
                request.cardNumber(),
                String.format("%02d/%d", request.expiryMonth(), request.expiryYear()),
                request.currency(),
                Math.toIntExact(request.amount()),
                request.cvv());
    }

    private ProcessorResult mapSuccessfulCall(BankResponse body) {
        if (body == null) {
            // A 2xx without a body gives us no business conclusion at all.
            LOG.debug("Bank simulator returned an empty body, treating outcome as UNKNOWN");
            return unknown(GatewayErrorCode.PROCESSOR_UNCERTAIN);
        }
        if (Boolean.TRUE.equals(body.authorized())) {
            return new ProcessorResult(PaymentStatus.AUTHORIZED, null, false, body.authorizationCode());
        }
        GatewayErrorCode declineCode = "insufficient_funds".equals(body.declineCode())
                ? GatewayErrorCode.INSUFFICIENT_FUNDS
                : null;
        return new ProcessorResult(PaymentStatus.DECLINED, declineCode, false, null);
    }

    private ProcessorResult mapErrorStatus(HttpStatusCode status) {
        if (status.is4xxClientError()) {
            // SPEC section 6 forbids REJECTED inside ProcessorResult and the processor package must
            // stay free of gateway-owned statuses. Local validation (Luhn / currency / expiry)
            // already short-circuits invalid requests, so a bank-side 4xx means the gateway's own
            // outbound call was malformed - a downstream contract issue, never a merchant request
            // error (SPEC 3.1 and 3.4). We cannot reach a business conclusion about this payment,
            // which is exactly what UNKNOWN / PROCESSOR_UNCERTAIN expresses.
            LOG.debug("Bank simulator rejected the request with status {}", status.value());
            return unknown(GatewayErrorCode.PROCESSOR_UNCERTAIN);
        }
        // 503 (card suffix 0), other 5xx and gateway errors: the downstream may or may not have
        // booked the payment, so the outcome is uncertain (SPEC section 3.1).
        LOG.debug("Bank simulator failed with status {}", status.value());
        return unknown(GatewayErrorCode.PROCESSOR_UNCERTAIN);
    }

    private ProcessorResult mapTransportFailure(ResourceAccessException transportFailure) {
        Throwable cause = transportFailure.getCause();
        if (cause instanceof SocketTimeoutException) {
            // The request may have reached the bank before the socket timed out.
            return unknown(GatewayErrorCode.PROCESSOR_TIMEOUT);
        }
        if (cause instanceof ConnectException || cause instanceof UnknownHostException) {
            // Definitely never reached the downstream, still UNKNOWN per INV-5 (SPEC 2.4).
            return unknown(GatewayErrorCode.PROCESSOR_UNAVAILABLE);
        }
        return unknown(GatewayErrorCode.PROCESSOR_UNAVAILABLE);
    }

    private ProcessorResult unknown(GatewayErrorCode gatewayErrorCode) {
        return new ProcessorResult(PaymentStatus.UNKNOWN, gatewayErrorCode, true, null);
    }

    /** Outbound payload shape required by the bank simulator. */
    record BankPaymentRequest(
            @JsonProperty("card_number") String cardNumber,
            @JsonProperty("expiry_date") String expiryDate,
            String currency,
            int amount,
            String cvv) {
        // PCI-BOUNDARY: serialized once per authorization attempt and never retained.
    }

    /** Subset of the bank simulator response the gateway actually uses. */
    record BankResponse(
            Boolean authorized,
            @JsonProperty("authorization_code") String authorizationCode,
            @JsonProperty("decline_code") String declineCode) {
    }
}
