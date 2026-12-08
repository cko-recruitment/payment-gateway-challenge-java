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
 * Single place where problem responses are produced (SPEC 3.2 - 3.4).
 *
 * <p>INV-3: only the gateway's own {@code gatewayErrorCode} and its derived {@code retryable} flag
 * reach the client. Exception messages, stack traces and downstream text are never copied into the
 * body, so a PAN/CVV that slipped into an exception message could not leak.
 *
 * <p>SPEC 3.4: the body carries exactly the five contract fields. The RFC 7807 diagnostic fields are
 * never set, and exception messages/stack traces are never copied in. {@code type} and {@code title}
 * are derived from the HTTP status, which makes the 1:1 mapping of SPEC 3.2 structural rather than
 * duplicated per handler.
 *
 * <p>Scoped to the controller package so that unmapped paths and disabled actuator endpoints fall
 * through to Spring's own resolvers (404 / 405) instead of being caught by the Exception catch-all
 * and mislabelled as 503.
 */
@ControllerAdvice(basePackages = "com.example.gateway.controller")
public class GlobalExceptionHandler {

    private static final MediaType PROBLEM_JSON = MediaType.parseMediaType("application/problem+json");

    /** The gateway refused the request (business validation, unroutable merchant). */
    @ExceptionHandler(InvalidRequestException.class)
    public ResponseEntity<ProblemDetails> handleGatewayRefusal(InvalidRequestException failure) {
        return problem(HttpStatus.BAD_REQUEST, GatewayErrorCode.INVALID_REQUEST);
    }

    /** OpenAPI {@code @Valid} failures are stopped at the controller boundary (SPEC 8). */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetails> handleSchemaViolation(MethodArgumentNotValidException failure) {
        return problem(HttpStatus.BAD_REQUEST, GatewayErrorCode.INVALID_REQUEST);
    }

    /** Same key is still in flight (SPEC 2.4): 409, never a downstream call. */
    @ExceptionHandler(IdempotencyConflictException.class)
    public ResponseEntity<ProblemDetails> handleIdempotencyInProgress(IdempotencyConflictException failure) {
        return problem(HttpStatus.CONFLICT, GatewayErrorCode.IDEMPOTENCY_IN_PROGRESS);
    }

    /** Same key, different request (SPEC 2.4): 422, the first result is not silently replayed. */
    @ExceptionHandler(IdempotencyKeyReusedException.class)
    public ResponseEntity<ProblemDetails> handleIdempotencyKeyReused(IdempotencyKeyReusedException failure) {
        return problem(HttpStatus.UNPROCESSABLE_ENTITY, GatewayErrorCode.IDEMPOTENCY_KEY_REUSED);
    }

    /** INV-5: the outcome is unknown, and the specific code was decided upstream. */
    @ExceptionHandler(UncertainOutcomeException.class)
    public ResponseEntity<ProblemDetails> handleUncertainOutcome(UncertainOutcomeException failure) {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, failure.gatewayErrorCode());
    }

    /** SPEC 3.5: REJECTED payments are never persisted, so a lookup cannot find them. */
    @ExceptionHandler(PaymentNotFoundException.class)
    public ResponseEntity<ProblemDetails> handlePaymentNotFound(PaymentNotFoundException failure) {
        return problem(HttpStatus.NOT_FOUND, GatewayErrorCode.PAYMENT_NOT_FOUND);
    }

    /** INV-5 safety net: an unexpected failure may have reached the downstream - never a bare 500. */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetails> handleUnexpected(Exception failure) {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, GatewayErrorCode.GATEWAY_INTERNAL_ERROR);
    }

    private static ResponseEntity<ProblemDetails> problem(HttpStatus status, GatewayErrorCode gatewayErrorCode) {
        ProblemDetails body = new ProblemDetails();
        body.setType(typeFor(status));
        body.setTitle(titleFor(status));
        body.setStatus(status.value());
        body.setGatewayErrorCode(gatewayErrorCode.name());
        body.setRetryable(gatewayErrorCode.isRetryable());
        return ResponseEntity.status(status).contentType(PROBLEM_JSON).body(body);
    }

    private static ProblemDetails.TypeEnum typeFor(HttpStatus status) {
        return switch (status) {
            // The contract's `type` enum only offers four URNs and has none for 404, so a missing
            // payment reuses the invalid-request URN while keeping gatewayErrorCode=PAYMENT_NOT_FOUND.
            case BAD_REQUEST, NOT_FOUND -> ProblemDetails.TypeEnum.INVALID_REQUEST;
            case CONFLICT -> ProblemDetails.TypeEnum.IDEMPOTENCY_IN_PROGRESS;
            case UNPROCESSABLE_ENTITY -> ProblemDetails.TypeEnum.IDEMPOTENCY_KEY_REUSED;
            case SERVICE_UNAVAILABLE -> ProblemDetails.TypeEnum.PROCESSOR_UNAVAILABLE;
            default -> throw new IllegalArgumentException("no problem type URN for status " + status.value());
        };
    }

    private static String titleFor(HttpStatus status) {
        return switch (status) {
            case BAD_REQUEST -> "Bad Request";
            case NOT_FOUND -> "Not Found";
            case CONFLICT -> "Conflict";
            case UNPROCESSABLE_ENTITY -> "Unprocessable Entity";
            case SERVICE_UNAVAILABLE -> "Service Unavailable";
            default -> throw new IllegalArgumentException("no problem title for status " + status.value());
        };
    }
}
