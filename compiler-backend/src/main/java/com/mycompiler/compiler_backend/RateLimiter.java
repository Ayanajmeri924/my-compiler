package com.mycompiler.compiler_backend;

import org.springframework.stereotype.Service;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

// Remembers when each visitor did each action, and says no when they do it too often
@Service
public class RateLimiter {

    private static final long LONGEST_WINDOW_MS = 3_600_000L;   // one hour

    private final Map<String, Deque<Long>> hits = new ConcurrentHashMap<>();
    private final AtomicInteger calls = new AtomicInteger();

    // true if this visitor may do this action now. false if they already did it max times within windowMs.
    public boolean allow(String action, String visitor, int max, long windowMs) {
        long now = System.currentTimeMillis();

        // now and then, forget visitors who have been quiet for a long time (keeps memory small)
        if (calls.incrementAndGet() % 500 == 0) {
            hits.values().removeIf(times -> {
                synchronized (times) {
                    return times.isEmpty() || now - times.peekLast() > LONGEST_WINDOW_MS;
                }
            });
        }

        Deque<Long> times = hits.computeIfAbsent(action + ":" + visitor, k -> new ArrayDeque<>());
        synchronized (times) {
            while (!times.isEmpty() && now - times.peekFirst() > windowMs) {
                times.removeFirst();
            }
            if (times.size() >= max) return false;
            times.addLast(now);
            return true;
        }
    }
}