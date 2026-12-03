package dev.akanksha.snapsort.limits;

import dev.akanksha.snapsort.config.SnapSortProperties;
import dev.akanksha.snapsort.limits.LimitExceededException.Kind;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Global guard in front of the Gemini free tier: at most N AI requests per UTC day, plus a
 * back-off window after Gemini itself answers 429.
 */
@Component
public class QuotaGuard {

    static final Duration DEFAULT_BACKOFF = Duration.ofSeconds(60);
    static final Duration MAX_BACKOFF = Duration.ofHours(24);
    private static final Pattern RETRY_DELAY = Pattern.compile("retryDelay\\W+(\\d+(?:\\.\\d+)?)s");

    private final SnapSortProperties props;
    private final Clock clock;
    private LocalDate day;
    private int used;
    private Instant blockedUntil = Instant.MIN;

    public QuotaGuard(SnapSortProperties props, Clock clock) {
        this.props = props;
        this.clock = clock;
    }

    /** Takes one AI request from today's budget, or throws GLOBAL_DAILY. */
    public synchronized void acquire() {
        Instant now = clock.instant();
        LocalDate today = now.atZone(ZoneOffset.UTC).toLocalDate();
        if (!today.equals(day)) {
            day = today;
            used = 0;
        }
        if (now.isBefore(blockedUntil)) {
            throw new LimitExceededException(Kind.GLOBAL_DAILY, Duration.between(now, blockedUntil));
        }
        if (used >= props.globalDailyRequests()) {
            throw new LimitExceededException(Kind.GLOBAL_DAILY, VisitorLimiter.untilMidnight(now));
        }
        used++;
    }

    /** Refuses every AI request for {@code delay} (after Gemini said 429). */
    public synchronized void backOff(Duration delay) {
        Duration d = delay == null || delay.isNegative() || delay.isZero() ? DEFAULT_BACKOFF : delay;
        if (d.compareTo(MAX_BACKOFF) > 0) {
            d = MAX_BACKOFF;
        }
        Instant until = clock.instant().plus(d);
        if (until.isAfter(blockedUntil)) {
            blockedUntil = until;
        }
    }

    /** Reads Gemini's {@code "retryDelay":"82759s"} out of an error text; 60 s when absent. */
    public static Duration parseRetryDelay(String text) {
        if (text != null) {
            Matcher m = RETRY_DELAY.matcher(text);
            if (m.find()) {
                double seconds = Math.min(Double.parseDouble(m.group(1)), MAX_BACKOFF.toSeconds());
                return Duration.ofMillis((long) Math.ceil(seconds * 1000));
            }
        }
        return DEFAULT_BACKOFF;
    }
}
