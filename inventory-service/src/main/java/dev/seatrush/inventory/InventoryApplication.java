package dev.seatrush.inventory;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.scheduling.annotation.EnableScheduling;

import dev.seatrush.admission.AdmissionConfig;
import dev.seatrush.common.messaging.Topics;

// The outbox and message classes live in common, outside this package, so Spring must be told to look there too.
@SpringBootApplication(scanBasePackages = {"dev.seatrush.inventory", "dev.seatrush.common"})
@EntityScan({"dev.seatrush.inventory", "dev.seatrush.common"})
@EnableJpaRepositories({"dev.seatrush.inventory", "dev.seatrush.common"})
@EnableScheduling
@Import(AdmissionConfig.class)
public class InventoryApplication {

    /** Created on startup if missing. Partitioned by eventId (the record key), so one event's messages stay in order. */
    @Bean
    NewTopic seatEventsTopic() {
        return TopicBuilder.name(Topics.SEAT_EVENTS).partitions(3).replicas(1).build();
    }

    @Bean
    NewTopic seatCommandsTopic() {
        return TopicBuilder.name(Topics.SEAT_COMMANDS).partitions(3).replicas(1).build();
    }

    /** Same partition count as the topic it serves: a failed message keeps its partition number. */
    @Bean
    NewTopic seatCommandsDeadLetterTopic() {
        return TopicBuilder.name(Topics.SEAT_COMMANDS + "-dlt").partitions(3).replicas(1).build();
    }

    public static void main(String[] args) {
        SpringApplication.run(InventoryApplication.class, args);
    }
}
