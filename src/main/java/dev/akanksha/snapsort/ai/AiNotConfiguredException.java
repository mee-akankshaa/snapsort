package dev.akanksha.snapsort.ai;

/** Thrown at call time when no Gemini API key is configured (mapped to HTTP 503 by the web layer). */
public class AiNotConfiguredException extends RuntimeException {

    public AiNotConfiguredException() {
        super("AI not configured: set GEMINI_API_KEY");
    }
}
