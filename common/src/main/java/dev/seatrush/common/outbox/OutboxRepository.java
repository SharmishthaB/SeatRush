package dev.seatrush.common.outbox;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface OutboxRepository extends JpaRepository<OutboxEvent, Long> {

    /** Oldest unsent rows, locked; SKIP LOCKED lets another poller take different rows instead of waiting. */
    @Query(nativeQuery = true, value = """
            SELECT * FROM outbox WHERE sent_at IS NULL ORDER BY id LIMIT :limit FOR UPDATE SKIP LOCKED
            """)
    List<OutboxEvent> findBatchToSend(int limit);

    long countBySentAtIsNull();
}
