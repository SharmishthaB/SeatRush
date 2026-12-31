package dev.seatrush.inventory;

import java.time.Instant;
import java.util.Collection;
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
