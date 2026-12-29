package dev.seatrush.common.messaging;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

/** What happens when a consumer throws. Spring Boot applies this bean to every @KafkaListener. */
@Configuration
class KafkaErrorConfig {

    /**
     * Retries the message in place, so later messages in its partition wait and keep their order.
     * When retries run out it moves to the dead-letter topic, named after the original topic plus "-dlt".
     */
    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaOperations<?, ?> kafka,
                                          @Value("${seatrush.kafka.retry-ms}") long retryMs) {
        var backOff = new ExponentialBackOff(1000, 2); // wait 1s, 2s, 4s, 8s, then 10s each time
        backOff.setMaxInterval(10_000);
        backOff.setMaxElapsedTime(retryMs);
        var handler = new DefaultErrorHandler(new DeadLetterPublishingRecoverer(kafka), backOff);
        handler.addNotRetryableExceptions(UnreadableMessageException.class);
        return handler;
    }
}
