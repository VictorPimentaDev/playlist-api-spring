package io.github.victorpimentadev.playlists.error;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** Turns every failure inside Spring MVC into an RFC 9457 problem with a stable {@code code}. */
@RestControllerAdvice
class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException failure,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        ProblemDetail problem = ApiException.problem(
                HttpStatus.BAD_REQUEST, "validation_failed", "Request validation failed");
        List<Map<String, String>> errors = failure.getFieldErrors().stream()
                .map(error -> Map.of("field", error.getField(), "message", String.valueOf(error.getDefaultMessage())))
                .toList();
        problem.setProperty("errors", errors);
        return handleExceptionInternal(failure, problem, headers, status, request);
    }

    /** Racing writers: the version check passed for both, but only one commit can win. */
    @ExceptionHandler(OptimisticLockingFailureException.class)
    ResponseEntity<Object> staleVersion(OptimisticLockingFailureException failure, WebRequest request) {
        return conflict(failure, "stale_version", "The resource has changed; read it again and retry", request);
    }

    /** The service-level checks passed but a database constraint rejected the write under a race. */
    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<Object> constraintViolated(DataIntegrityViolationException failure, WebRequest request) {
        return conflict(failure, "conflict", "The request conflicts with current data; read it again and retry",
                request);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Object> unexpected(Exception failure, WebRequest request) {
        log.error("Unexpected failure", failure);
        ProblemDetail problem = ApiException.problem(
                HttpStatus.INTERNAL_SERVER_ERROR, "internal_server_error", "An unexpected error occurred");
        return handleExceptionInternal(failure, problem, new HttpHeaders(), HttpStatus.INTERNAL_SERVER_ERROR, request);
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception failure, Object body, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        ResponseEntity<Object> response = super.handleExceptionInternal(failure, body, headers, status, request);
        if (response == null) {
            return null; // already committed
        }
        if (response.getBody() instanceof ProblemDetail problem
                && (problem.getProperties() == null || !problem.getProperties().containsKey("code"))) {
            problem.setProperty("code", HttpStatus.valueOf(status.value()).name().toLowerCase(Locale.ROOT));
        }
        // Without this, "Accept: application/json" would negotiate the problem type away.
        return ResponseEntity.status(status)
                .headers(response.getHeaders())
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(response.getBody());
    }

    private ResponseEntity<Object> conflict(Exception failure, String code, String detail, WebRequest request) {
        ProblemDetail problem = ApiException.problem(HttpStatus.CONFLICT, code, detail);
        return handleExceptionInternal(failure, problem, new HttpHeaders(), HttpStatus.CONFLICT, request);
    }
}
