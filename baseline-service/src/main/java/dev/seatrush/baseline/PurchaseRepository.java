package dev.seatrush.baseline;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface PurchaseRepository extends JpaRepository<Purchase, String> {

    /** Seats with more than one SOLD purchase. Must always be 0; this is the oversell detector. */
    @Query(nativeQuery = true, value = """
            SELECT COUNT(*) FROM (
                SELECT seat_id FROM purchase
                WHERE event_id = :eventId AND outcome = 'SOLD'
                GROUP BY seat_id HAVING COUNT(*) > 1
            ) oversold_seats
            """)
    long countOversoldSeats(String eventId);
}
