package dev.seatrush.baseline;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Plain SQL on purpose: the locking IS the logic here, so it should be visible (decision 009).
 * Must be called inside a transaction; the lock is held until commit.
 */
@Repository
class QuotaRepository {

    private final JdbcClient jdbc;

    QuotaRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Creates the (user, event) row if missing, locks it, and returns seats already bought. */
    int lockAndGetSeatsBought(String userId, String eventId) {
        // Upsert: insert a 0 row, or touch the existing one. Either way we now hold an exclusive lock on it.
        jdbc.sql("""
                INSERT INTO user_event_quota (user_id, event_id, seats_bought) VALUES (:userId, :eventId, 0)
                ON DUPLICATE KEY UPDATE seats_bought = seats_bought
                """)
                .param("userId", userId).param("eventId", eventId)
                .update();
        return jdbc.sql("SELECT seats_bought FROM user_event_quota WHERE user_id = :userId AND event_id = :eventId FOR UPDATE")
                .param("userId", userId).param("eventId", eventId)
                .query(Integer.class)
                .single();
    }

    void increment(String userId, String eventId) {
        jdbc.sql("UPDATE user_event_quota SET seats_bought = seats_bought + 1 WHERE user_id = :userId AND event_id = :eventId")
                .param("userId", userId).param("eventId", eventId)
                .update();
    }
}
