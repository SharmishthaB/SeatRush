package dev.seatrush.admission;

import java.time.Clock;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

/** Services add this with @Import. They don't start without a long enough secret. */
@Configuration
public class AdmissionConfig {

    @Bean
    AdmissionTokens admissionTokens(@Value("${seatrush.admission.secret}") String secret) {
        return new AdmissionTokens(secret, Clock.systemUTC());
    }

    @Bean
    RateLimiter rateLimiter(StringRedisTemplate redis) {
        return new RateLimiter(redis);
    }
}
