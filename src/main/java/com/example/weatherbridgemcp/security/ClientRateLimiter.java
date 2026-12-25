package com.example.weatherbridgemcp.security;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * In-memory token bucket per client.
 *
 * <p>Each client may make {@code requestsPerMinute} requests in a burst, and the bucket
 * refills at the same rate spread evenly over a minute. State lives in this JVM only:
 * it is lost on restart and is not shared between instances.
 *
 * <p>The table of clients is bounded. Idle clients are dropped once their bucket is full
 * again. When the table is full, a new client replaces the one that has been quiet the
 * longest, so new clients are never locked out. A dropped client that comes back starts
 * with a full bucket.
 */
public class ClientRateLimiter {

    static final int MAX_TRACKED_CLIENTS = 10_000;

    private static final long WINDOW_NANOS = TimeUnit.MINUTES.toNanos(1);

    private final int requestsPerMinute;
    private final LongSupplier nanoClock;

    /** In access order, least recently seen first. Guarded by {@code this}. */
    private final Map<String, Bucket> buckets = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Bucket> eldest) {
            return size() > MAX_TRACKED_CLIENTS;
        }
    };

    public ClientRateLimiter(int requestsPerMinute) {
        this(requestsPerMinute, System::nanoTime);
    }

    ClientRateLimiter(int requestsPerMinute, LongSupplier nanoClock) {
        this.requestsPerMinute = requestsPerMinute;
        this.nanoClock = nanoClock;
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
    public synchronized long tryAcquire(String clientKey) {
        if (!isEnabled()) {
            return 0;
        }
        long now = nanoClock.getAsLong();
        forgetIdleClients(now);

        Bucket bucket = buckets.computeIfAbsent(clientKey, key -> new Bucket(requestsPerMinute, now));
        bucket.refill(now, requestsPerMinute);
        if (bucket.tokens >= 1.0) {
            bucket.tokens -= 1.0;
            return 0;
        }
        double nanosPerToken = (double) WINDOW_NANOS / requestsPerMinute;
        long waitNanos = (long) Math.ceil((1.0 - bucket.tokens) * nanosPerToken);
        return Math.max(1, (long) Math.ceil(waitNanos / 1_000_000_000.0));
    }

    synchronized int trackedClients() {
        return buckets.size();
    }

    /** A bucket untouched for a full window is full again, so forgetting it changes nothing. */
    private void forgetIdleClients(long now) {
        Iterator<Bucket> leastRecentFirst = buckets.values().iterator();
        while (leastRecentFirst.hasNext() && now - leastRecentFirst.next().lastSeenNanos >= WINDOW_NANOS) {
            leastRecentFirst.remove();
        }
    }

    /** Only read and written while holding the limiter's lock. */
    private static final class Bucket {
        private double tokens;
        private long lastSeenNanos;

        private Bucket(int capacity, long now) {
            this.tokens = capacity;
            this.lastSeenNanos = now;
        }

        private void refill(long now, int capacity) {
            double refilled = (double) (now - lastSeenNanos) * capacity / WINDOW_NANOS;
            tokens = Math.min(capacity, tokens + refilled);
            lastSeenNanos = now;
        }
    }
}
