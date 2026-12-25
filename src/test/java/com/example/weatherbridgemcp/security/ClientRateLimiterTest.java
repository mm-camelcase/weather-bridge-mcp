package com.example.weatherbridgemcp.security;

import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class ClientRateLimiterTest {

    private final AtomicLong now = new AtomicLong(1_000_000L);

    private void advanceSeconds(long seconds) {
        now.addAndGet(TimeUnit.SECONDS.toNanos(seconds));
    }

    @Test
    void allowsTheLimitThenRefusesWithAWaitTime() {
        ClientRateLimiter limiter = new ClientRateLimiter(3, now::get);

        assertThat(limiter.tryAcquire("10.0.0.1")).isZero();
        assertThat(limiter.tryAcquire("10.0.0.1")).isZero();
        assertThat(limiter.tryAcquire("10.0.0.1")).isZero();

        // 3 per minute means one new request every 20 seconds.
        assertThat(limiter.tryAcquire("10.0.0.1")).isEqualTo(20);
    }

    @Test
    void refillsOverTime() {
        ClientRateLimiter limiter = new ClientRateLimiter(3, now::get);
        for (int i = 0; i < 3; i++) {
            limiter.tryAcquire("10.0.0.1");
        }
        assertThat(limiter.tryAcquire("10.0.0.1")).isPositive();

        advanceSeconds(20);
        assertThat(limiter.tryAcquire("10.0.0.1")).isZero();
        assertThat(limiter.tryAcquire("10.0.0.1")).isPositive();

        // A long pause refills the bucket to the limit and no further.
        advanceSeconds(3600);
        for (int i = 0; i < 3; i++) {
            assertThat(limiter.tryAcquire("10.0.0.1")).isZero();
        }
        assertThat(limiter.tryAcquire("10.0.0.1")).isPositive();
    }

    @Test
    void clientsAreCountedSeparately() {
        ClientRateLimiter limiter = new ClientRateLimiter(1, now::get);

        assertThat(limiter.tryAcquire("10.0.0.1")).isZero();
        assertThat(limiter.tryAcquire("10.0.0.1")).isPositive();
        assertThat(limiter.tryAcquire("10.0.0.2")).isZero();
    }

    @Test
    void zeroOrNegativeLimitTurnsTheLimiterOff() {
        for (int limit : new int[] {0, -5}) {
            ClientRateLimiter limiter = new ClientRateLimiter(limit, now::get);
            assertThat(limiter.isEnabled()).isFalse();
            for (int i = 0; i < 1000; i++) {
                assertThat(limiter.tryAcquire("10.0.0.1")).isZero();
            }
            assertThat(limiter.trackedClients()).isZero();
        }
    }

    @Test
    void idleClientsAreForgotten() {
        ClientRateLimiter limiter = new ClientRateLimiter(5, now::get);
        limiter.tryAcquire("10.0.0.1");
        limiter.tryAcquire("10.0.0.2");
        assertThat(limiter.trackedClients()).isEqualTo(2);

        advanceSeconds(61);
        limiter.tryAcquire("10.0.0.3");

        assertThat(limiter.trackedClients()).isEqualTo(1);
    }

    @Test
    void whenTheClientTableIsFullANewClientReplacesTheOneQuietLongest() {
        ClientRateLimiter limiter = new ClientRateLimiter(1, now::get);
        for (int i = 0; i < ClientRateLimiter.MAX_TRACKED_CLIENTS; i++) {
            assertThat(limiter.tryAcquire("client-" + i)).isZero();
        }
        // client-0 has used its budget. This refused request makes it the most recently seen.
        assertThat(limiter.tryAcquire("client-0")).isPositive();

        assertThat(limiter.tryAcquire("newcomer")).isZero();
        assertThat(limiter.tryAcquire("newcomer")).isPositive();

        assertThat(limiter.trackedClients()).isEqualTo(ClientRateLimiter.MAX_TRACKED_CLIENTS);
        assertThat(limiter.tryAcquire("client-0")).isPositive();  // still tracked
        assertThat(limiter.tryAcquire("client-1")).isZero();      // was dropped, so it starts afresh
        assertThat(limiter.trackedClients()).isEqualTo(ClientRateLimiter.MAX_TRACKED_CLIENTS);
    }

    @Test
    void concurrentRequestsFromOneClientNeverExceedTheLimit() {
        ClientRateLimiter limiter = new ClientRateLimiter(50, now::get);

        long allowed = IntStream.range(0, 2000).parallel()
                .filter(i -> limiter.tryAcquire("10.0.0.1") == 0)
                .count();

        assertThat(allowed).isEqualTo(50);
    }
}
