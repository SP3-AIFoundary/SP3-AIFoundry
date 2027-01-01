package com.sp3.foundry.platform.common.error;

import com.fasterxml.jackson.databind.exc.InvalidFormatException;
import com.fasterxml.jackson.databind.exc.MismatchedInputException;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import com.sp3.foundry.platform.common.api.ApiError;
import com.sp3.foundry.platform.common.api.FieldIssue;
import com.sp3.foundry.platform.common.web.TraceContext;
import jakarta.validation.ConstraintViolationException;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import com.sp3.foundry.platform.governance.AccessDeniedAuditor;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Converts every failure into the stable {@link ApiError} contract. Unexpected errors are logged server-side
 * (with the trace ID) and returned without internals.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private final AccessDeniedAuditor deniedAuditor;

    public GlobalExceptionHandler(AccessDeniedAuditor deniedAuditor) {
        this.deniedAuditor = deniedAuditor;
    }

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ApiError> handleApi(ApiException ex) {
        if (ex.retryAfterSeconds() != null) {
            return ResponseEntity.status(ex.status()).header(HttpHeaders.RETRY_AFTER, String.valueOf(ex.retryAfterSeconds()))
                    .body(new ApiError(ex.code(), ex.getMessage(), TraceContext.current(), ex.details()));
        }
        return build(ex.status(), ex.code(), ex.getMessage(), ex.details());
    }

    @ExceptionHandler(ConstraintViolationException.class)
    ResponseEntity<ApiError> handleConstraintViolation(ConstraintViolationException ex) {
        List<FieldIssue> issues = ex.getConstraintViolations().stream()
                .map(v -> new FieldIssue(lastNode(v.getPropertyPath().toString()), v.getMessage()))
                .toList();
        return build(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "The request is invalid.", issues);
    }

    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    ResponseEntity<ApiError> handleOptimisticLock(ObjectOptimisticLockingFailureException ex) {
        return build(HttpStatus.CONFLICT, "TENANT_VERSION_CONFLICT",
                "The resource was changed by someone else. Reload it and try again.", List.of());
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ApiError> handleAccessDenied(AccessDeniedException ex, jakarta.servlet.http.HttpServletRequest request) {
        deniedAuditor.record(request);
        return build(HttpStatus.FORBIDDEN, "FORBIDDEN", "You do not have permission to perform this action.", List.of());
    }

    @ExceptionHandler(AuthenticationException.class)
    ResponseEntity<ApiError> handleAuthentication(AuthenticationException ex) {
        return build(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Authentication is required.", List.of());
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ApiError> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        return build(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "The request is invalid.",
                List.of(new FieldIssue(ex.getName(), "Invalid value.")));
    }

    /** A request that is not a valid multipart upload (the size limit is handled by the framework's own 413 mapping). */
    @ExceptionHandler(MultipartException.class)
    ResponseEntity<ApiError> handleMultipart(MultipartException ex) {
        if (ex instanceof MaxUploadSizeExceededException) {
            return build(HttpStatus.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE", "The file is larger than the allowed size.", List.of());
        }
        return build(HttpStatus.BAD_REQUEST, "INVALID_MULTIPART_REQUEST", "The request is not a valid file upload.", List.of());
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiError> handleUnexpected(Exception ex) {
        log.error("Unhandled exception", ex);
        return build(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR",
                "An unexpected error occurred. Quote the trace ID when contacting support.", List.of());
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<FieldIssue> issues = ex.getBindingResult().getFieldErrors().stream()
                .map(e -> new FieldIssue(e.getField(), e.getDefaultMessage()))
                .toList();
        List<FieldIssue> all = new java.util.ArrayList<>(issues);
        ex.getBindingResult().getGlobalErrors()
                .forEach(e -> all.add(new FieldIssue(e.getObjectName(), e.getDefaultMessage())));
        return body(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "The request is invalid.", all);
    }

    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(
            HandlerMethodValidationException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        return body(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "The request is invalid.", List.of());
    }

    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(
            HttpMessageNotReadableException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        Throwable cause = ex.getCause();
        List<FieldIssue> issues = List.of();
        if (cause instanceof UnrecognizedPropertyException unknown) {
            issues = List.of(new FieldIssue(unknown.getPropertyName(), "Unknown or read-only field."));
        } else if (cause instanceof InvalidFormatException invalid && !invalid.getPath().isEmpty()) {
            issues = List.of(new FieldIssue(invalid.getPath().get(invalid.getPath().size() - 1).getFieldName(),
                    "Invalid value."));
        } else if (cause instanceof MismatchedInputException mismatch && !mismatch.getPath().isEmpty()) {
            issues = List.of(new FieldIssue(mismatch.getPath().get(mismatch.getPath().size() - 1).getFieldName(),
                    "Invalid value."));
        }
        return body(HttpStatus.BAD_REQUEST, "INVALID_REQUEST_BODY", "The request body is missing or malformed.", issues);
    }

    /** Catches the remaining Spring MVC exceptions (404, 405, 415, missing parameters, ...). */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception ex, Object payload, HttpHeaders headers, HttpStatusCode statusCode, WebRequest request) {
        HttpStatus status = HttpStatus.resolve(statusCode.value());
        String code = switch (statusCode.value()) {
            case 404 -> "NOT_FOUND";
            case 405 -> "METHOD_NOT_ALLOWED";
            case 406 -> "NOT_ACCEPTABLE";
            case 413 -> "FILE_TOO_LARGE";
            case 415 -> "UNSUPPORTED_MEDIA_TYPE";
            default -> statusCode.is5xxServerError() ? "INTERNAL_ERROR" : "BAD_REQUEST";
        };
        String message = statusCode.is5xxServerError()
                ? "An unexpected error occurred. Quote the trace ID when contacting support."
                : "The request could not be processed.";
        if (statusCode.is5xxServerError()) {
            log.error("Framework exception", ex);
        }
        return body(status != null ? status : HttpStatus.BAD_REQUEST, code, message, List.of());
    }

    private static String lastNode(String path) {
        int dot = path.lastIndexOf('.');
        return dot >= 0 ? path.substring(dot + 1) : path;
    }

    private static ResponseEntity<ApiError> build(HttpStatus status, String code, String message, List<FieldIssue> details) {
        return ResponseEntity.status(status).body(new ApiError(code, message, TraceContext.current(), details));
    }

    private static ResponseEntity<Object> body(HttpStatus status, String code, String message, List<FieldIssue> details) {
        return ResponseEntity.status(status).body(new ApiError(code, message, TraceContext.current(), details));
    }
}
