package com.krikbuzzlive.ai;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.LongSupplier;

final class GroqRequestBudget {

    private static final long MINUTE_NANOS = Duration.ofMinutes(1).toNanos();
    private static final long DAY_NANOS = Duration.ofDays(1).toNanos();
    private static final int MAX_PER_MINUTE = 10;
    private static final int MAX_PER_DAY = 100;

    private final Deque<Long> requests = new ArrayDeque<>();
    private final LongSupplier nanoTime;

    GroqRequestBudget(LongSupplier nanoTime) {
        this.nanoTime = nanoTime;
    }

    synchronized boolean tryAcquire() {
        long nowNanos = nanoTime.getAsLong();
        while (!requests.isEmpty() && nowNanos - requests.getFirst() >= DAY_NANOS) {
            requests.removeFirst();
        }
        if (requests.size() >= MAX_PER_DAY) {
            return false;
        }

        int requestsThisMinute = 0;
        for (var recent = requests.descendingIterator(); recent.hasNext(); ) {
            if (nowNanos - recent.next() >= MINUTE_NANOS) break;
            if (++requestsThisMinute >= MAX_PER_MINUTE) return false;
        }

        requests.addLast(nowNanos);
        return true;
    }
}
