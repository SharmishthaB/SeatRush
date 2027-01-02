package dev.seatrush.inventory;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

interface HoldRepository extends JpaRepository<Hold, String> {

    Optional<Hold> findByIdempotencyKey(String idempotencyKey);

    @Query("SELECT h.orderRef FROM Hold h WHERE h.orderRef IN :orderRefs")
    Set<String> findSavedOrderRefs(Collection<String> orderRefs);

    /** Without sold seats: the buyer's hold row stays live for a while after the sale. */
    @Query("""
            SELECT new dev.seatrush.inventory.SeatOwner(h.eventId, h.seatId, h.orderRef, h.userId, h.expiresAt)
            FROM Hold h JOIN Seat s ON s.id = h.seatId
            WHERE h.expiresAt > :now AND s.soldOrderRef IS NULL
            """)
    List<SeatOwner> findLiveHolds(Instant now);

    long countByEventId(String eventId);

    /** Ends a released hold early. Repeating it changes nothing. */
    @Transactional
    @Modifying
    @Query("UPDATE Hold h SET h.expiresAt = :now WHERE h.orderRef = :orderRef AND h.expiresAt > :now")
    void expire(String orderRef, Instant now);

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
