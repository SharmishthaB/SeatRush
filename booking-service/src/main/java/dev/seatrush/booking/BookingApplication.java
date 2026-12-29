package dev.seatrush.booking;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.Bean;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin.NewTopics;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import dev.seatrush.common.messaging.Topics;

// The outbox and message classes live in common, outside this package, so Spring must be told to look there too.
@SpringBootApplication(scanBasePackages = {"dev.seatrush.booking", "dev.seatrush.common"})
@EntityScan({"dev.seatrush.booking", "dev.seatrush.common"})
@EnableJpaRepositories({"dev.seatrush.booking", "dev.seatrush.common"})
@EnableScheduling
public class BookingApplication {

    /**
     * Created on startup if missing. Includes the topics inventory-service also declares, so either service can start first;
     * otherwise Kafka could create them with one partition.
     */
    @Bean
    NewTopics topics() {
        return new NewTopics(topic(Topics.SEAT_EVENTS), topic(Topics.SEAT_EVENTS + "-dlt"), topic(Topics.SEAT_COMMANDS));
    }

    private static NewTopic topic(String name) {
        return TopicBuilder.name(name).partitions(3).replicas(1).build();
    }

    /** One thread each for the payment worker and the outbox relay. By default they share one, so a slow payment delays the relay (bug 018). */
    @Bean
    ThreadPoolTaskScheduler taskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        return scheduler;
    }

    public static void main(String[] args) {
        SpringApplication.run(BookingApplication.class, args);
    }
}
