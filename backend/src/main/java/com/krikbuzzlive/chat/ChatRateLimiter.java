package com.krikbuzzlive.chat;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Thread-safe sliding-window per-user rate limiter.
 * Synchronizes on each user's deque so concurrent requests cannot bypass the limit.
 */
@Component
public class ChatRateLimiter {

    private final int maxPosts;
    private final long windowMs;
    private final Clock clock;
    private final ConcurrentHashMap<Long, Deque<Long>> windows = new ConcurrentHashMap<>();

    @Autowired
    public ChatRateLimiter(
            @Value("${krikbuzz.chat.rate-limit-max:5}") int maxPosts,
            @Value("${krikbuzz.chat.rate-limit-window-ms:10000}") long windowMs
    ) {
        this(maxPosts, windowMs, Clock.systemUTC());
    }

    public ChatRateLimiter(int maxPosts, long windowMs, Clock clock) {
        this.maxPosts = maxPosts;
        this.windowMs = windowMs;
        this.clock = clock;
    }

    public boolean tryAcquire(long userId) {
        long nowMs = Instant.now(clock).toEpochMilli();
        long cutoff = nowMs - windowMs;
        Deque<Long> timestamps = windows.computeIfAbsent(userId, ignored -> new ArrayDeque<>());
        synchronized (timestamps) {
            while (!timestamps.isEmpty() && timestamps.peekFirst() <= cutoff) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= maxPosts) {
                return false;
            }
            timestamps.addLast(nowMs);
            return true;
        }
    }

    public long windowSeconds() {
        return Math.max(1L, (windowMs + 999L) / 1000L);
    }
}
