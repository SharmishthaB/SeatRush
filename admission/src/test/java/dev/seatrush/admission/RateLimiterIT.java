package dev.seatrush.admission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;

class RateLimiterIT {

    private static final GenericContainer<?> container = new GenericContainer<>("redis:7.4").withExposedPorts(6379);
    private static LettuceConnectionFactory connections;
    private static StringRedisTemplate redis;

    private final RateLimiter limiter = new RateLimiter(redis);
    private final String alice = "alice-" + UUID.randomUUID(); // a new user per test = no shared counters

    @BeforeAll
    static void startRedis() {
        container.start();
        connections = new LettuceConnectionFactory(container.getHost(), container.getMappedPort(6379));
        connections.afterPropertiesSet();
        connections.start();
        redis = new StringRedisTemplate(connections);
    }

    @AfterAll
    static void stopRedis() {
        connections.destroy();
        container.stop();
    }

    private void useUpLimitOfThree() {
        for (int i = 0; i < 3; i++) limiter.check("test", alice, 3);
    }

    @Test
    void requestOverLimitIsRefused() {
        useUpLimitOfThree();
        assertThatThrownBy(() -> limiter.check("test", alice, 3)).isInstanceOf(RateLimitedException.class);
    }

    @Test
    void nextWindowAllowsAgain() throws InterruptedException {
        useUpLimitOfThree();
        redis.expire("rate:test:" + alice, Duration.ofMillis(1)); // end the window now instead of waiting 10s
        Thread.sleep(20);
        assertThatCode(() -> limiter.check("test", alice, 3)).doesNotThrowAnyException();
    }

    @Test
    void usersDoNotShareALimit() {
        useUpLimitOfThree();
        assertThatCode(() -> limiter.check("test", "bob-" + UUID.randomUUID(), 3)).doesNotThrowAnyException();
    }

    /** A counter without an expiry would lock a buyer out forever; one that is renewed never ends for a busy buyer. */
    @Test
    void windowStartsAtTheFirstRequest() throws InterruptedException {
        limiter.check("test", alice, 3);
        assertThat(redis.getExpire("rate:test:" + alice, TimeUnit.MILLISECONDS)).isBetween(1L, 10_000L);
        Thread.sleep(200);
        limiter.check("test", alice, 3);
        assertThat(redis.getExpire("rate:test:" + alice, TimeUnit.MILLISECONDS)).isBetween(1L, 9_800L);
    }
}
