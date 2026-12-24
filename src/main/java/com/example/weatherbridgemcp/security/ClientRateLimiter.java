package com.example.weatherbridgemcp.security;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * In-memory token bucket per client.
 *
 * <p>Each client may make {@code requestsPerMinute} requests in a burst, and the bucket
 * refills at the same rate spread evenly over a minute. State lives in this JVM only:
 * it is lost on restart and is not shared between instances.
 *
 * <p>The table of clients is bounded. Idle clients are dropped once their bucket is full
 * again, and when the table is full new clients are refused until space frees up.
 */
public class ClientRateLimiter {

    static final int MAX_TRACKED_CLIENTS = 10_000;

    private static final long WINDOW_NANOS = TimeUnit.MINUTES.toNanos(1);

    private final int requestsPerMinute;
    private final LongSupplier nanoClock;
    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();
    private final AtomicLong lastPurgeNanos;

    public ClientRateLimiter(int requestsPerMinute) {
        this(requestsPerMinute, System::nanoTime);
    }

    ClientRateLimiter(int requestsPerMinute, LongSupplier nanoClock) {
        this.requestsPerMinute = requestsPerMinute;
        this.nanoClock = nanoClock;
        this.lastPurgeNanos = new AtomicLong(nanoClock.getAsLong());
    }

    /** A limit of zero or less turns the limiter off. */
    public boolean isEnabled() {
        return requestsPerMinute > 0;
    }

    public int requestsPerMinute() {
        return requestsPerMinute;
    }

    /**
     * Takes one request from the client's bucket.
     *
     * @return 0 when the request is allowed, otherwise the number of seconds to wait
     */
    public long tryAcquire(String clientKey) {
        if (!isEnabled()) {
            return 0;
        }
        long now = nanoClock.getAsLong();
        purgeIdleClients(now);

        if (buckets.size() >= MAX_TRACKED_CLIENTS && !buckets.containsKey(clientKey)) {
            return TimeUnit.NANOSECONDS.toSeconds(WINDOW_NANOS);
        }

        long[] retryAfterSeconds = {0};
        buckets.compute(clientKey, (key, existing) -> {
            Bucket bucket = (existing != null) ? existing : new Bucket(requestsPerMinute, now);
            bucket.refill(now, requestsPerMinute);
            if (bucket.tokens >= 1.0) {
                bucket.tokens -= 1.0;
            } else {
                double nanosPerToken = (double) WINDOW_NANOS / requestsPerMinute;
                long waitNanos = (long) Math.ceil((1.0 - bucket.tokens) * nanosPerToken);
                retryAfterSeconds[0] = Math.max(1, (long) Math.ceil(waitNanos / 1_000_000_000.0));
            }
            return bucket;
        });
        return retryAfterSeconds[0];
    }

    int trackedClients() {
        return buckets.size();
    }

    /** A bucket untouched for a full window is full again, so forgetting it changes nothing. */
    private void purgeIdleClients(long now) {
        long lastPurge = lastPurgeNanos.get();
        if (now - lastPurge < WINDOW_NANOS || !lastPurgeNanos.compareAndSet(lastPurge, now)) {
            return;
        }
        buckets.entrySet().removeIf(entry -> now - entry.getValue().lastSeenNanos >= WINDOW_NANOS);
    }

    /** Only read and written inside {@code ConcurrentHashMap.compute}, which locks the entry. */
    private static final class Bucket {
        private double tokens;
        private long lastRefillNanos;
        private volatile long lastSeenNanos;

        private Bucket(int capacity, long now) {
            this.tokens = capacity;
            this.lastRefillNanos = now;
            this.lastSeenNanos = now;
        }

        private void refill(long now, int capacity) {
            double refilled = (double) (now - lastRefillNanos) * capacity / WINDOW_NANOS;
            tokens = Math.min(capacity, tokens + refilled);
            lastRefillNanos = now;
            lastSeenNanos = now;
        }
    }
}
