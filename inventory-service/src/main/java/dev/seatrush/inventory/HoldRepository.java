package dev.seatrush.inventory;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface HoldRepository extends JpaRepository<Hold, String> {

    Optional<Hold> findByIdempotencyKey(String idempotencyKey);

    long countByEventId(String eventId);

    /** Seats with more than one unexpired hold row. Must always be 0; this is the double-hold detector. */
    @Query(nativeQuery = true, value = """
            SELECT COUNT(*) FROM (
                SELECT seat_id FROM hold
                WHERE event_id = :eventId AND expires_at > NOW(3)
                GROUP BY seat_id HAVING COUNT(*) > 1
            ) double_held_seats
            """)
    long countDoubleHeldSeats(String eventId);
}
