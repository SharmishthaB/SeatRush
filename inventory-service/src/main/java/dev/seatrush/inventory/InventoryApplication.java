package dev.seatrush.inventory;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class InventoryApplication {

    /** Created on startup if missing. Partitioned by eventId (the record key), so one event's messages stay in order. */
    @Bean
    NewTopic seatEventsTopic() {
        return TopicBuilder.name(OutboxRelay.TOPIC).partitions(3).replicas(1).build();
    }

    public static void main(String[] args) {
        SpringApplication.run(InventoryApplication.class, args);
    }
}
