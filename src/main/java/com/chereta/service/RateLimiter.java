package com.chereta.service;

import com.chereta.core.ApiException;
import com.chereta.core.TimeSource;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Fixed-window in-memory limiter (per instance), same limits as the original. */
@Component
public class RateLimiter {
    private static final class Hit {
        final long reset; final AtomicInteger n = new AtomicInteger();
        Hit(long reset) { this.reset = reset; }
    }
    private final ConcurrentHashMap<String, Hit> hits = new ConcurrentHashMap<>();
    private final TimeSource time;

    public RateLimiter(TimeSource time) { this.time = time; }

    public void limit(String key, int max, long windowMs) {
        long t = time.now();
        Hit h = hits.compute(key, (k, old) -> old == null || old.reset < t ? new Hit(t + windowMs) : old);
        if (h.n.incrementAndGet() > max) throw ApiException.of(429, "too_many", "retryAfter", (h.reset - t + 999) / 1000);
    }

    @Scheduled(fixedDelay = 60000)
    void sweep() {
        long t = time.now();
        hits.entrySet().removeIf(e -> e.getValue().reset < t);
    }
}
