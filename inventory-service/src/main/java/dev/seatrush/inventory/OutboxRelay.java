package dev.seatrush.inventory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Polling publisher (decision 015): moves unsent outbox rows to Kafka, at-least-once.
 * A crash after send but before commit re-sends the row, so consumers must deduplicate.
 */
@Component
public class OutboxRelay {

    static final String TOPIC = "seat-events";
    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final OutboxRepository outbox;
    private final KafkaTemplate<String, String> kafka;
    private final int batchSize;

    OutboxRelay(OutboxRepository outbox, KafkaTemplate<String, String> kafka,
                @Value("${seatrush.outbox.batch-size}") int batchSize) {
        this.outbox = outbox;
        this.kafka = kafka;
        this.batchSize = batchSize;
    }

    /** Sends the whole batch first, then waits, so a slow Kafka costs ~2s per batch, not 2s per row. Returns rows sent. */
    // shortcut: sent rows are never deleted; add a cleanup job when the outbox table size matters.
    @Scheduled(fixedDelayString = "${seatrush.outbox.poll-ms}")
    // READ_COMMITTED: MySQL's default level would also lock the gap where new outbox rows go,
    // so every new hold would wait until this transaction ends (bug 010).
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public int relayBatch() {
        List<OutboxEvent> batch = outbox.findBatchToSend(batchSize);
        List<CompletableFuture<SendResult<String, String>>> sends = new ArrayList<>();
        for (OutboxEvent row : batch) {
            try {
                sends.add(kafka.send(TOPIC, row.getAggregateId(), row.getPayload()));
            } catch (RuntimeException e) {
                // Thrown when no broker answers within max.block.ms; every further send() would block that long again.
                log.warn("Kafka unreachable at outbox row {}, rest of batch retried next poll: {}", row.getId(), e.toString());
                break;
            }
        }

        int sent = 0;
        Instant now = Instant.now();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2); // shared by the whole batch
        for (int i = 0; i < sends.size(); i++) {
            OutboxEvent row = batch.get(i);
            try {
                sends.get(i).get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                row.markSent(now); // flushed on commit
                sent++;
            } catch (ExecutionException | TimeoutException e) {
                log.warn("Outbox row {} not sent, will retry next poll: {}", row.getId(), e.toString());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break; // rows already marked still commit; the rest are retried
            }
        }
        return sent;
    }
}
