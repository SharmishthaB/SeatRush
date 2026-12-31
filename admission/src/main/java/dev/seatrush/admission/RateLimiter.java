package dev.seatrush.admission;

import java.util.List;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

/** Fixed-window limit: counts requests for 10 seconds from the first one, then starts again (decision 028). */
public class RateLimiter {

    private static final String WINDOW_MILLIS = "10000";
    private static final RedisScript<Long> COUNT =
            RedisScript.of(new ClassPathResource("redis/rate-limit.lua"), Long.class);

    private final StringRedisTemplate redis;

    public RateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** Counts this request, and throws if it is over the limit. */
    public void check(String name, String who, int limit) {
        long count = redis.execute(COUNT, List.of("rate:" + name + ":" + who), WINDOW_MILLIS);
        if (count > limit) throw new RateLimitedException(name);
    }
}
