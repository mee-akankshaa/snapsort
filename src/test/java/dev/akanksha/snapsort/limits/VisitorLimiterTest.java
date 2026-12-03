package dev.akanksha.snapsort.limits;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.akanksha.snapsort.config.SnapSortProperties;
import dev.akanksha.snapsort.limits.LimitExceededException.Kind;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class VisitorLimiterTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-03T10:00:00Z"));
    private final VisitorLimiter limiter =
            new VisitorLimiter(new SnapSortProperties("m", 12, 300, 10, 450, 0.5, 40), clock);

    @Test
    void allows300ImagesPerVisitorPerDayThenRefuses() {
        for (int i = 0; i < 25; i++) {
            limiter.charge("1.1.1.1", 12);
            clock.advance(Duration.ofSeconds(10));
        }
        assertThat(limiter.remainingToday("1.1.1.1")).isZero();
        assertThatThrownBy(() -> limiter.charge("1.1.1.1", 1))
                .isInstanceOfSatisfying(LimitExceededException.class, e -> {
                    assertThat(e.kind()).isEqualTo(Kind.VISITOR_DAILY);
                    assertThat(e.retryAfter()).isPositive();
                });
    }

    @Test
    void aRequestOverTheRemainingBudgetIsRefusedWithoutCharging() {
        limiter.charge("1.1.1.1", 295);
        assertThatThrownBy(() -> limiter.charge("1.1.1.1", 6)).isInstanceOf(LimitExceededException.class);
        assertThat(limiter.remainingToday("1.1.1.1")).isEqualTo(5);
    }

    @Test
    void resetsAtUtcMidnight() {
        limiter.charge("1.1.1.1", 300);
        clock.advance(Duration.ofHours(14).minusSeconds(1)); // 23:59:59
        assertThat(limiter.remainingToday("1.1.1.1")).isZero();
        clock.advance(Duration.ofSeconds(1)); // 00:00:00
        assertThat(limiter.remainingToday("1.1.1.1")).isEqualTo(300);
        limiter.charge("1.1.1.1", 12);
    }

    @Test
    void separateVisitorsHaveSeparateCaps() {
        limiter.charge("1.1.1.1", 300);
        limiter.charge("2.2.2.2", 12);
        assertThat(limiter.remainingToday("2.2.2.2")).isEqualTo(288);
        assertThat(limiter.remainingToday("1.1.1.1")).isZero();
    }

    @Test
    void rateLimitsTenRequestsPerMinute() {
        for (int i = 0; i < 10; i++) {
            limiter.charge("1.1.1.1", 1);
        }
        assertThatThrownBy(() -> limiter.charge("1.1.1.1", 1))
                .isInstanceOfSatisfying(LimitExceededException.class, e -> {
                    assertThat(e.kind()).isEqualTo(Kind.VISITOR_RATE);
                    assertThat(e.retryAfter()).isEqualTo(Duration.ofMinutes(1));
                });
        assertThat(limiter.remainingToday("1.1.1.1")).isEqualTo(290);
        clock.advance(Duration.ofMinutes(1));
        limiter.charge("1.1.1.1", 1);
    }

    @Test
    void zeroImageRequestsStillCountForTheRate() {
        for (int i = 0; i < 10; i++) {
            limiter.charge("1.1.1.1", 0);
        }
        assertThatThrownBy(() -> limiter.charge("1.1.1.1", 0)).isInstanceOf(LimitExceededException.class);
    }

    @Test
    void limitsLookupDoesNotCreateState() {
        assertThat(limiter.remainingToday("8.8.8.8")).isEqualTo(300);
        assertThat(limiter.trackedVisitors()).isZero();
    }

    @Test
    void visitorMapStaysBounded() {
        VisitorLimiter small = new VisitorLimiter(new SnapSortProperties("m", 12, 300, 10, 450, 0.5, 40), clock, 100);
        for (int i = 0; i < 1000; i++) {
            small.charge("10.0." + (i / 250) + "." + (i % 250), 1);
        }
        assertThat(small.trackedVisitors()).isLessThanOrEqualTo(100);
        // the most recent visitor is still tracked
        assertThat(small.remainingToday("10.0.3.249")).isEqualTo(299);
    }

    @Test
    void dailyRequestCapStopsAfter40RequestsEvenWithZeroImages() {
        for (int i = 0; i < 40; i++) {
            limiter.charge("1.1.1.1", 0);
            clock.advance(Duration.ofSeconds(10));
        }
        assertThatThrownBy(() -> limiter.charge("1.1.1.1", 0))
                .isInstanceOfSatisfying(LimitExceededException.class,
                        e -> assertThat(e.kind()).isEqualTo(Kind.VISITOR_DAILY));
    }
}
