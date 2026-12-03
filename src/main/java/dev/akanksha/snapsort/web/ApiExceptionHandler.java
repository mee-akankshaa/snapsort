package dev.akanksha.snapsort.web;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import dev.akanksha.snapsort.ai.AiNotConfiguredException;
import dev.akanksha.snapsort.limits.LimitExceededException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import jakarta.validation.ConstraintViolationException;

/** Every error leaves as a ProblemDetail. Exception messages are logged, never sent to the browser. */
@RestControllerAdvice
class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    /** Verbatim spec copy for the per-visitor daily cap. */
    static final String VISITOR_CAP_COPY =
            "Daily demo limit reached. The sample photos still work, or run it locally with your own key.";

    private static final java.time.Duration BUSY_MAX = java.time.Duration.ofMinutes(2);

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(ConstraintViolationException.class)
    ProblemDetail invalid(ConstraintViolationException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Invalid request");
    }

    @ExceptionHandler(BadRequestException.class)
    ProblemDetail badRequest(BadRequestException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler(AiNotConfiguredException.class)
    ProblemDetail aiNotConfigured() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, "AI not configured");
    }

    @ExceptionHandler(AiUnavailableException.class)
    ProblemDetail aiUnavailable(AiUnavailableException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, "AI service unavailable, try again");
    }

    @ExceptionHandler(RequestTooLargeException.class)
    ProblemDetail tooLarge() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONTENT_TOO_LARGE, "Request too large");
    }

    @ExceptionHandler(LimitExceededException.class)
    ResponseEntity<ProblemDetail> limit(LimitExceededException e) {
        // A short global back-off (Gemini's per-minute limit) is "busy", not "quota used up".
        boolean busy = e.kind() == LimitExceededException.Kind.GLOBAL_DAILY && e.retryAfter().compareTo(BUSY_MAX) <= 0;
        String detail = busy ? "The demo's AI is busy, try again in a minute." : switch (e.kind()) {
            case VISITOR_DAILY -> VISITOR_CAP_COPY;
            case VISITOR_RATE -> "Too many requests, wait a moment and try again.";
            case GLOBAL_DAILY -> "The demo's AI quota is used up for now. Try again later.";
        };
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, detail);
        pd.setProperty("kind", busy ? "GLOBAL_BUSY" : e.kind().name());
        long seconds = Math.max(1, (e.retryAfter().toMillis() + 999) / 1000);
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, Long.toString(seconds))
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(pd);
    }

    /** A body that blew past the 2 MB cap mid-read (chunked) is 413, not a generic 400. */
    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(HttpMessageNotReadableException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof RequestTooLargeException) {
                ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONTENT_TOO_LARGE, "Request too large");
                return handleExceptionInternal(ex, pd, headers, HttpStatus.CONTENT_TOO_LARGE, request);
            }
        }
        return super.handleHttpMessageNotReadable(ex, headers, status, request);
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail unexpected(Exception e) {
        log.error("Unexpected error", e);
        return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "Something went wrong");
    }
}
