package dev.seatrush.admission;

/** Too many requests in the current window. Services answer 429. */
public class RateLimitedException extends RuntimeException {

    RateLimitedException(String name) {
        super("Over the " + name + " rate limit");
    }
}
