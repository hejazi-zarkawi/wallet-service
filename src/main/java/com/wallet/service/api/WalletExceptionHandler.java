package com.wallet.service.api;

import com.wallet.service.application.WalletException;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
public class WalletExceptionHandler extends ResponseEntityExceptionHandler {
    private static final Logger LOGGER = LoggerFactory.getLogger(WalletExceptionHandler.class);

    @ExceptionHandler(WalletException.class)
    public ProblemDetail handleWalletError(WalletException exception) {
        HttpStatus status = switch (exception.reason()) {
            case ACCOUNT_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case INVALID_REQUEST, SELF_TRANSFER -> HttpStatus.BAD_REQUEST;
            case INSUFFICIENT_FUNDS, BALANCE_LIMIT_EXCEEDED, IDEMPOTENCY_KEY_CONFLICT -> HttpStatus.CONFLICT;
        };
        return problem(status, exception.reason().name(), exception.getMessage());
    }

    @ExceptionHandler(PessimisticLockingFailureException.class)
    public ResponseEntity<ProblemDetail> handleLockFailure() {
        ProblemDetail body = problem(HttpStatus.SERVICE_UNAVAILABLE, "WALLET_BUSY",
                "The wallet is busy. Retry the request shortly.");
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header(HttpHeaders.RETRY_AFTER, "1").body(body);
    }

    @ExceptionHandler(Exception.class)
    public ProblemDetail handleUnexpectedError(Exception exception) {
        LOGGER.error("Unexpected wallet request failure", exception);
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "An unexpected error occurred.");
    }

    @Override
    protected @Nullable ResponseEntity<Object> handleExceptionInternal(
            Exception exception, @Nullable Object body, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        String code = "HTTP_" + status.value();
        String detail = "The request could not be processed.";
        if (status.value() == 400) {
            code = "INVALID_REQUEST";
        } else if (status.is5xxServerError()) {
            code = "INTERNAL_ERROR";
            LOGGER.error("Failed to process wallet request", exception);
        }
        if (exception instanceof HttpMessageNotReadableException) {
            detail = "The request body must be valid JSON with the expected field types.";
        }

        ProblemDetail problem = problem(status, code, detail);
        if (exception instanceof MethodArgumentNotValidException validation) {
            problem.setProperty("errors", validation.getBindingResult().getFieldErrors().stream()
                    .map(error -> new FieldViolation(error.getField(), error.getDefaultMessage())).toList());
        }
        return super.handleExceptionInternal(exception, problem, headers, status, request);
    }

    private static ProblemDetail problem(HttpStatusCode status, String code, String detail) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
        body.setProperty("code", code);
        return body;
    }

    private record FieldViolation(String field, @Nullable String message) {
    }
}
