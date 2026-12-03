package dev.akanksha.snapsort.limits;

import dev.akanksha.snapsort.config.SnapSortProperties;
import dev.akanksha.snapsort.limits.LimitExceededException.Kind;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Per-visitor (IP) limits, in memory: a daily image budget (UTC day) and a per-minute request
 * rate. Nothing is persisted, so a restart resets everyone, which is fine for a free demo.
 */
@Component
public class VisitorLimiter {

    private static final int PRUNE_THRESHOLD = 10_000;
    private static final Duration WINDOW = Duration.ofMinutes(1);

    private final SnapSortProperties props;
    private final Clock clock;
    private final Map<String, State> visitors = new HashMap<>();

    public VisitorLimiter(SnapSortProperties props, Clock clock) {
        this.props = props;
        this.clock = clock;
    }

    private static final class State {
        LocalDate day;
        int used;
        final ArrayDeque<Instant> recent = new ArrayDeque<>();
    }

    /** Counts one request and {@code images} images, or throws without charging anything. */
    public synchronized void charge(String visitor, int images) {
        Instant now = clock.instant();
        State s = state(visitor, now);

        while (!s.recent.isEmpty() && !s.recent.peekFirst().plus(WINDOW).isAfter(now)) {
            s.recent.removeFirst();
        }
        if (s.recent.size() >= props.visitorRequestsPerMinute()) {
            throw new LimitExceededException(Kind.VISITOR_RATE,
                    Duration.between(now, s.recent.peekFirst().plus(WINDOW)));
        }
        if (s.used + images > props.visitorDailyImages()) {
            throw new LimitExceededException(Kind.VISITOR_DAILY, untilMidnight(now));
        }
        s.recent.addLast(now);
        s.used += images;
    }

    public synchronized int remainingToday(String visitor) {
        State s = state(visitor, clock.instant());
        return Math.max(0, props.visitorDailyImages() - s.used);
    }

    private State state(String visitor, Instant now) {
        LocalDate today = now.atZone(ZoneOffset.UTC).toLocalDate();
        if (visitors.size() > PRUNE_THRESHOLD) {
            visitors.values().removeIf(v -> !today.equals(v.day)
                    && v.recent.stream().noneMatch(t -> t.plus(WINDOW).isAfter(now)));
        }
        State s = visitors.computeIfAbsent(visitor, k -> new State());
        if (!today.equals(s.day)) {
            s.day = today;
            s.used = 0;
        }
        return s;
    }

    static Duration untilMidnight(Instant now) {
        Instant next = now.atZone(ZoneOffset.UTC).toLocalDate().plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        return Duration.between(now, next);
    }
}
