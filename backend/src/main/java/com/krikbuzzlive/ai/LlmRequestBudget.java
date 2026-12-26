package com.krikbuzzlive.ai;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.LongSupplier;

final class LlmRequestBudget {

    private static final long MINUTE_NANOS = Duration.ofMinutes(1).toNanos();
    private static final long DAY_NANOS = Duration.ofDays(1).toNanos();
    private final Deque<Long> requests = new ArrayDeque<>();
    private final LongSupplier nanoTime;
    private final int maxPerMinute;
    private final int maxPerDay;

    LlmRequestBudget(int maxPerMinute, int maxPerDay, LongSupplier nanoTime) {
        this.maxPerMinute = maxPerMinute;
        this.maxPerDay = maxPerDay;
        this.nanoTime = nanoTime;
    }

    synchronized boolean tryAcquire() {
        long nowNanos = nanoTime.getAsLong();
        while (!requests.isEmpty() && nowNanos - requests.getFirst() >= DAY_NANOS) {
            requests.removeFirst();
        }
        if (maxPerMinute <= 0 || requests.size() >= maxPerDay) {
            return false;
        }

        int requestsThisMinute = 0;
        for (var recent = requests.descendingIterator(); recent.hasNext(); ) {
            if (nowNanos - recent.next() >= MINUTE_NANOS) break;
            if (++requestsThisMinute >= maxPerMinute) return false;
        }

        requests.addLast(nowNanos);
        return true;
    }
}
