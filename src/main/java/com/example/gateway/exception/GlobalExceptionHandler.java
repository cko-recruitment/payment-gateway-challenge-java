package com.example.gateway.exception;

import com.example.gateway.api.model.ProblemDetails;
import com.example.gateway.domain.GatewayErrorCode;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;

/**
 * Single place where problem responses are produced.
 *
 * <p>INV-3: only the gateway's own {@code gatewayErrorCode} and its derived {@code retryable} flag
 * reach the client. Exception messages, stack traces and downstream text are never copied into the
 * body, so a PAN/CVV that slipped into an exception message could not leak.
 *
 * <p>The body carries exactly the five contract fields and the RFC 7807 diagnostic fields are never
 * set. Status, {@code type} and {@code title} are all derived from the {@link GatewayErrorCode}, so
 * the error vocabulary maps to HTTP in one table instead of being duplicated per handler:
 *
 * <pre>
 * INVALID_REQUEST           400  urn:gateway:error:invalid-request          Bad Request
 * PAYMENT_NOT_FOUND         404  urn:gateway:error:invalid-request          Not Found
 * IDEMPOTENCY_IN_PROGRESS   409  urn:gateway:error:idempotency-in-progress Conflict
 * IDEMPOTENCY_KEY_REUSED    422  urn:gateway:error:idempotency-key-reused   Unprocessable Entity
 * GATEWAY_INTERNAL_ERROR    500  urn:gateway:error:internal-error           Internal Server Error
 * PROCESSOR_UNCERTAIN       502  urn:gateway:error:processor-uncertain      Bad Gateway
 * PROCESSOR_UNAVAILABLE     503  urn:gateway:error:processor-unavailable    Service Unavailable
 * PROCESSOR_TIMEOUT         504  urn:gateway:error:processor-timeout        Gateway Timeout
 * </pre>
 *
 * <p>Scoped to the controller package so that unmapped paths and disabled actuator endpoints fall
 * through to Spring's own resolvers (404 / 405) instead of being caught by the Exception catch-all
 * and mislabelled.
 */
@ControllerAdvice(basePackages = "com.example.gateway.controller")
public class GlobalExceptionHandler {

    private static final MediaType PROBLEM_JSON = MediaType.parseMediaType("application/problem+json");

    /** The gateway refused the request (business validation, unroutable merchant). */
    @ExceptionHandler(InvalidRequestException.class)
    public ResponseEntity<ProblemDetails> handleGatewayRefusal(InvalidRequestException failure) {
        return problem(GatewayErrorCode.INVALID_REQUEST);
    }

    /** OpenAPI {@code @Valid} failures are stopped at the controller boundary. */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetails> handleSchemaViolation(MethodArgumentNotValidException failure) {
        return problem(GatewayErrorCode.INVALID_REQUEST);
    }

    /** Same key is still in flight: 409, never a downstream call. */
    @ExceptionHandler(IdempotencyConflictException.class)
    public ResponseEntity<ProblemDetails> handleIdempotencyInProgress(IdempotencyConflictException failure) {
        return problem(GatewayErrorCode.IDEMPOTENCY_IN_PROGRESS);
    }

    /** Same key, different request: 422, the first result is not silently replayed. */
    @ExceptionHandler(IdempotencyKeyReusedException.class)
    public ResponseEntity<ProblemDetails> handleIdempotencyKeyReused(IdempotencyKeyReusedException failure) {
        return problem(GatewayErrorCode.IDEMPOTENCY_KEY_REUSED);
    }

    /**
     * INV-5: the outcome is unknown and the specific code was decided where the failure was
     * detected. That code then selects the status: 500, 502, 503 or 504.
     */
    @ExceptionHandler(UncertainOutcomeException.class)
    public ResponseEntity<ProblemDetails> handleUncertainOutcome(UncertainOutcomeException failure) {
        return problem(failure.gatewayErrorCode());
    }

    /** REJECTED payments are never persisted, so a lookup cannot find them. */
    @ExceptionHandler(PaymentNotFoundException.class)
    public ResponseEntity<ProblemDetails> handlePaymentNotFound(PaymentNotFoundException failure) {
        return problem(GatewayErrorCode.PAYMENT_NOT_FOUND);
    }

    /** INV-5 safety net: an unexpected failure may have reached the downstream. */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetails> handleUnexpected(Exception failure) {
        return problem(GatewayErrorCode.GATEWAY_INTERNAL_ERROR);
    }

    private static ResponseEntity<ProblemDetails> problem(GatewayErrorCode gatewayErrorCode) {
        HttpStatus status = statusFor(gatewayErrorCode);
        ProblemDetails body = new ProblemDetails();
        body.setType(typeFor(gatewayErrorCode));
        body.setTitle(titleFor(gatewayErrorCode));
        body.setStatus(status.value());
        body.setGatewayErrorCode(gatewayErrorCode.name());
        body.setRetryable(gatewayErrorCode.isRetryable());
        return ResponseEntity.status(status).contentType(PROBLEM_JSON).body(body);
    }

    private static HttpStatus statusFor(GatewayErrorCode gatewayErrorCode) {
        return switch (gatewayErrorCode) {
            case INVALID_REQUEST -> HttpStatus.BAD_REQUEST;
            case PAYMENT_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case IDEMPOTENCY_IN_PROGRESS -> HttpStatus.CONFLICT;
            case IDEMPOTENCY_KEY_REUSED -> HttpStatus.UNPROCESSABLE_ENTITY;
            case GATEWAY_INTERNAL_ERROR -> HttpStatus.INTERNAL_SERVER_ERROR;
            case PROCESSOR_UNCERTAIN -> HttpStatus.BAD_GATEWAY;
            case PROCESSOR_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            case PROCESSOR_TIMEOUT -> HttpStatus.GATEWAY_TIMEOUT;
            // Declines are a 201 business outcome, never a problem response.
            case CARD_DECLINED, INSUFFICIENT_FUNDS ->
                    throw new IllegalArgumentException("no problem status for " + gatewayErrorCode);
        };
    }

    private static ProblemDetails.TypeEnum typeFor(GatewayErrorCode gatewayErrorCode) {
        return switch (gatewayErrorCode) {
            // The contract has no dedicated 404 URN, so a missing payment reuses invalid-request
            // while keeping gatewayErrorCode=PAYMENT_NOT_FOUND for the client.
            case INVALID_REQUEST, PAYMENT_NOT_FOUND -> ProblemDetails.TypeEnum.INVALID_REQUEST;
            case IDEMPOTENCY_IN_PROGRESS -> ProblemDetails.TypeEnum.IDEMPOTENCY_IN_PROGRESS;
            case IDEMPOTENCY_KEY_REUSED -> ProblemDetails.TypeEnum.IDEMPOTENCY_KEY_REUSED;
            case GATEWAY_INTERNAL_ERROR -> ProblemDetails.TypeEnum.INTERNAL_ERROR;
            case PROCESSOR_UNCERTAIN -> ProblemDetails.TypeEnum.PROCESSOR_UNCERTAIN;
            case PROCESSOR_UNAVAILABLE -> ProblemDetails.TypeEnum.PROCESSOR_UNAVAILABLE;
            case PROCESSOR_TIMEOUT -> ProblemDetails.TypeEnum.PROCESSOR_TIMEOUT;
            case CARD_DECLINED, INSUFFICIENT_FUNDS ->
                    throw new IllegalArgumentException("no problem type for " + gatewayErrorCode);
        };
    }

    private static String titleFor(GatewayErrorCode gatewayErrorCode) {
        return switch (gatewayErrorCode) {
            case INVALID_REQUEST -> "Bad Request";
            case PAYMENT_NOT_FOUND -> "Not Found";
            case IDEMPOTENCY_IN_PROGRESS -> "Conflict";
            case IDEMPOTENCY_KEY_REUSED -> "Unprocessable Entity";
            case GATEWAY_INTERNAL_ERROR -> "Internal Server Error";
            case PROCESSOR_UNCERTAIN -> "Bad Gateway";
            case PROCESSOR_UNAVAILABLE -> "Service Unavailable";
            case PROCESSOR_TIMEOUT -> "Gateway Timeout";
            case CARD_DECLINED, INSUFFICIENT_FUNDS ->
                    throw new IllegalArgumentException("no problem title for " + gatewayErrorCode);
        };
    }
}
