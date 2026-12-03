package dev.akanksha.snapsort.web;

/** The model call failed for a reason other than quota; the cause is logged, never sent to the client. */
class AiUnavailableException extends RuntimeException {

    AiUnavailableException(Throwable cause) {
        super("AI service unavailable", cause);
    }
}
