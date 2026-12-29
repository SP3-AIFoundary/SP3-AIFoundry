package com.sp3.foundry.platform.common.error;

import com.sp3.foundry.platform.common.api.FieldIssue;
import java.util.List;
import org.springframework.http.HttpStatus;

/** Business or request error that maps one-to-one onto the API error contract. */
public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final List<FieldIssue> details;
    private Integer retryAfterSeconds;

    private ApiException(HttpStatus status, String code, String message, List<FieldIssue> details) {
        super(message);
        this.status = status;
        this.code = code;
        this.details = details == null ? List.of() : List.copyOf(details);
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public List<FieldIssue> details() {
        return details;
    }

    /** Seconds after which the same request may work again (sent as Retry-After), or null. */
    public Integer retryAfterSeconds() {
        return retryAfterSeconds;
    }

    public static ApiException badRequest(String code, String message, List<FieldIssue> details) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, message, details);
    }

    public static ApiException validation(String field, String message) {
        return badRequest("VALIDATION_FAILED", "The request is invalid.", List.of(new FieldIssue(field, message)));
    }

    public static ApiException forbidden(String code, String message) {
        return new ApiException(HttpStatus.FORBIDDEN, code, message, null);
    }

    public static ApiException notFound(String code, String message) {
        return new ApiException(HttpStatus.NOT_FOUND, code, message, null);
    }

    public static ApiException conflict(String code, String message, List<FieldIssue> details) {
        return new ApiException(HttpStatus.CONFLICT, code, message, details);
    }

    public static ApiException conflict(String code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message, null);
    }

    public static ApiException unauthorized(String code, String message) {
        return new ApiException(HttpStatus.UNAUTHORIZED, code, message, null);
    }

    public static ApiException serviceUnavailable(String code, String message) {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, code, message, null);
    }

    public static ApiException payloadTooLarge(String code, String message) {
        return new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, code, message, null);
    }

    public static ApiException preconditionRequired(String code, String message) {
        return new ApiException(HttpStatus.PRECONDITION_REQUIRED, code, message, null);
    }

    /** 429: a rate limit was reached. {@code retryAfterSeconds} becomes the Retry-After header. */
    public static ApiException tooManyRequests(String code, String message, int retryAfterSeconds) {
        ApiException e = new ApiException(HttpStatus.TOO_MANY_REQUESTS, code, message, null);
        e.retryAfterSeconds = Math.max(1, retryAfterSeconds);
        return e;
    }
}
