package com.dellivery.ndr.tms;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** Sliding-window limiter, one window per TMS API key. In-memory, so it covers a single application instance. */
@Component
public class PerKeyRateLimiter {

    /** The TMS allows 30; the margin absorbs network jitter between our clock and theirs. */
    static final int LIMIT = 28;

    static final Duration WINDOW = Duration.ofSeconds(60);

    @FunctionalInterface
    public interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    private final ConcurrentHashMap<String, Deque<Instant>> windows = new ConcurrentHashMap<>();
    private final Clock clock;
    private final Sleeper sleeper;

    @Autowired
    public PerKeyRateLimiter() {
        this(Clock.systemUTC(), Thread::sleep);
    }

    public PerKeyRateLimiter(Clock clock, Sleeper sleeper) {
        this.clock = clock;
        this.sleeper = sleeper;
    }

    /** Blocks until the key has a free slot, then takes it. */
    public void acquire(String apiKey) {
        Deque<Instant> window = windows.computeIfAbsent(apiKey, key -> new ArrayDeque<>());
        while (true) {
            Duration wait;
            synchronized (window) {
                Instant now = clock.instant();
                while (!window.isEmpty() && !window.peekFirst().plus(WINDOW).isAfter(now)) {
                    window.pollFirst();
                }
                if (window.size() < LIMIT) {
                    window.addLast(now);
                    return;
                }
                wait = Duration.between(now, window.peekFirst().plus(WINDOW));
            }
            try {
                sleeper.sleep(wait);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new TmsException("Interrupted while waiting for the TMS rate limit", 0, 0, e);
            }
        }
    }
}
