package dev.akanksha.snapsort.limits;

import dev.akanksha.snapsort.config.SnapSortProperties;
import dev.akanksha.snapsort.limits.LimitExceededException.Kind;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Per-visitor (IP) limits, in memory: a daily image budget (UTC day) and a per-minute request
 * rate. Nothing is persisted, so a restart resets everyone, which is fine for a free demo.
 */
@Component
public class VisitorLimiter {

    /** Hard cap on tracked visitors; the least recently used one is evicted (it just gets a fresh cap). */
    static final int MAX_VISITORS = 50_000;
    private static final Duration WINDOW = Duration.ofMinutes(1);

    private final SnapSortProperties props;
    private final Clock clock;
    private final Map<String, State> visitors;

    @Autowired
    public VisitorLimiter(SnapSortProperties props, Clock clock) {
        this(props, clock, MAX_VISITORS);
    }

    VisitorLimiter(SnapSortProperties props, Clock clock, int maxVisitors) {
        this.props = props;
        this.clock = clock;
        // access-order LinkedHashMap: eviction of the eldest (LRU) entry is O(1), no scans.
        this.visitors = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, State> eldest) {
                return size() > maxVisitors;
            }
        };
    }

    private static final class State {
        LocalDate day;
        int used;
        int requests;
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
        if (s.requests + 1 > props.visitorDailyRequests()
                || s.used + images > props.visitorDailyImages()) {
            throw new LimitExceededException(Kind.VISITOR_DAILY, untilMidnight(now));
        }
        s.recent.addLast(now);
        s.used += images;
        s.requests++;
    }

    /** Read-only: an unknown visitor gets the full cap and no entry is created. */
    public synchronized int remainingToday(String visitor) {
        State s = visitors.get(visitor);
        LocalDate today = clock.instant().atZone(ZoneOffset.UTC).toLocalDate();
        if (s == null || !today.equals(s.day)) {
            return props.visitorDailyImages();
        }
        return Math.max(0, props.visitorDailyImages() - s.used);
    }

    synchronized int trackedVisitors() {
        return visitors.size();
    }

    private State state(String visitor, Instant now) {
        LocalDate today = now.atZone(ZoneOffset.UTC).toLocalDate();
        State s = visitors.computeIfAbsent(visitor, k -> new State());
        if (!today.equals(s.day)) {
            s.day = today;
            s.used = 0;
            s.requests = 0;
        }
        return s;
    }

    static Duration untilMidnight(Instant now) {
        Instant next = now.atZone(ZoneOffset.UTC).toLocalDate().plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        return Duration.between(now, next);
    }
}
