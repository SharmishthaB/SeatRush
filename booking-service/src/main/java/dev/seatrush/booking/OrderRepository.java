package dev.seatrush.booking;

import java.time.Instant;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

interface OrderRepository extends JpaRepository<BookingOrder, String> {

    long countByStatus(OrderStatus status);

    /** A repeated message changes nothing. Not INSERT IGNORE, because that also hides bad data. */
    @Modifying
    @Query(nativeQuery = true, value = """
            INSERT INTO booking_order
                (order_ref, event_id, seat_id, user_id, status, hold_expires_at, next_attempt_at, created_at)
            VALUES (:orderRef, :eventId, :seatId, :userId, 'AUTHORIZING', :holdExpiresAt, :now, :now)
            ON DUPLICATE KEY UPDATE order_ref = order_ref
            """)
    void insertIfAbsent(String orderRef, String eventId, String seatId, String userId, Instant holdExpiresAt, Instant now);

    /** Returns 1 if the order was in the expected state, otherwise 0. */
    @Modifying
    @Query("""
            UPDATE BookingOrder o SET o.status = :to, o.attempts = 0, o.nextAttemptAt = :now
            WHERE o.orderRef = :orderRef AND o.status = :from
            """)
    int move(String orderRef, OrderStatus from, OrderStatus to, Instant now);

    /**
     * Orders waiting for a payment call, locked; SKIP LOCKED lets another worker take different ones instead of waiting.
     * MySQL locks every row it reads, so it must read only the rows we take (bug 017). That needs one status per query
     * and the index, which is already sorted; FORCE INDEX because MySQL otherwise scans and sorts a small table.
     */
    @Query(nativeQuery = true, value = """
            SELECT * FROM booking_order FORCE INDEX (idx_order_due)
            WHERE status = :status AND next_attempt_at <= :now
            ORDER BY next_attempt_at LIMIT :limit FOR UPDATE SKIP LOCKED
            """)
    List<BookingOrder> findDue(String status, Instant now, int limit);

    @Modifying
    @Query("UPDATE BookingOrder o SET o.nextAttemptAt = :when WHERE o.orderRef = :orderRef AND o.status = :expected")
    void retryAt(String orderRef, OrderStatus expected, Instant when);
}
