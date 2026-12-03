package dev.akanksha.snapsort.limits;

import java.time.Duration;

/** A visitor or global limit was hit; {@code retryAfter} says when trying again can work. */
public class LimitExceededException extends RuntimeException {

    public enum Kind { VISITOR_DAILY, VISITOR_RATE, GLOBAL_DAILY }

    private final Kind kind;
    private final Duration retryAfter;

    public LimitExceededException(Kind kind, Duration retryAfter) {
        super("Limit exceeded: " + kind);
        this.kind = kind;
        this.retryAfter = retryAfter;
    }

    public Kind kind() {
        return kind;
    }

    public Duration retryAfter() {
        return retryAfter;
    }
}
