package dev.akanksha.snapsort.limits;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.akanksha.snapsort.config.SnapSortProperties;
import dev.akanksha.snapsort.limits.LimitExceededException.Kind;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class QuotaGuardTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-03T10:00:00Z"));
    private final QuotaGuard guard = new QuotaGuard(new SnapSortProperties("m", 12, 300, 10, 450, 0.5, 40), clock);

    @Test
    void stopsAt450RequestsPerDay() {
        for (int i = 0; i < 450; i++) {
            guard.acquire();
        }
        assertThatThrownBy(guard::acquire).isInstanceOfSatisfying(LimitExceededException.class,
                e -> assertThat(e.kind()).isEqualTo(Kind.GLOBAL_DAILY));
        clock.advance(Duration.ofHours(14)); // next UTC day
        guard.acquire();
    }

    @Test
    void backOffBlocksUntilTheDelayPasses() {
        guard.backOff(Duration.ofSeconds(90));
        assertThatThrownBy(guard::acquire).isInstanceOfSatisfying(LimitExceededException.class, e -> {
            assertThat(e.kind()).isEqualTo(Kind.GLOBAL_DAILY);
            assertThat(e.retryAfter()).isEqualTo(Duration.ofSeconds(90));
        });
        clock.advance(Duration.ofSeconds(89));
        assertThatThrownBy(guard::acquire).isInstanceOf(LimitExceededException.class);
        clock.advance(Duration.ofSeconds(1));
        guard.acquire();
    }

    @Test
    void parsesRetryDelayFromGeminiErrorText() {
        assertThat(QuotaGuard.parseRetryDelay("429 RESOURCE_EXHAUSTED {\"retryDelay\":\"82759s\"}"))
                .isEqualTo(Duration.ofSeconds(82759));
        assertThat(QuotaGuard.parseRetryDelay("retryDelay\\\":\\\"12.5s\\\"")).isEqualTo(Duration.ofMillis(12500));
        assertThat(QuotaGuard.parseRetryDelay("no delay here")).isEqualTo(Duration.ofSeconds(60));
        assertThat(QuotaGuard.parseRetryDelay(null)).isEqualTo(Duration.ofSeconds(60));
    }

    @Test
    void hugeRetryDelayIsClamped() {
        assertThat(QuotaGuard.parseRetryDelay("retryDelay\":\"99999999999s\"")).isEqualTo(Duration.ofHours(24));
        assertThat(QuotaGuard.parseRetryDelay("retryDelay\":\"" + "9".repeat(400) + "s\"")).isEqualTo(Duration.ofHours(24));
        guard.backOff(Duration.ofSeconds(Long.MAX_VALUE / 1000)); // must not throw
        assertThatThrownBy(guard::acquire).isInstanceOf(LimitExceededException.class);
    }
}
