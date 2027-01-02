package dev.seatrush.inventory;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

interface SeatRepository extends JpaRepository<Seat, String> {

    /** Returns 1 if this order got the seat, 0 if it was already sold or doesn't exist. */
    @Modifying
    @Query(nativeQuery = true, value = """
            UPDATE seat SET sold_order_ref = :orderRef
            WHERE id = :seatId AND event_id = :eventId AND sold_order_ref IS NULL
            """)
    int sell(String seatId, String eventId, String orderRef);

    /** The order that bought the seat; empty if it isn't sold. */
    @Query("SELECT s.soldOrderRef FROM Seat s WHERE s.id = :seatId")
    Optional<String> findSoldOrderRef(String seatId);

    /** LEFT JOIN: a sale must reach Redis even if its hold row, and so its buyer, is unknown. */
    @Query("""
            SELECT new dev.seatrush.inventory.SeatOwner(s.eventId, s.id, s.soldOrderRef, COALESCE(h.userId, ''), NULL)
            FROM Seat s LEFT JOIN Hold h ON h.orderRef = s.soldOrderRef
            WHERE s.soldOrderRef IS NOT NULL
            """)
    List<SeatOwner> findSoldSeats();

    /** Pairs of event ID and number of seats. */
    @Query("SELECT s.eventId, COUNT(s) FROM Seat s GROUP BY s.eventId")
    List<Object[]> countSeatsPerEvent();

    @Query("SELECT s.id FROM Seat s WHERE s.eventId = :eventId")
    List<String> findIdsByEvent(String eventId);

    long countByEventIdAndSoldOrderRefIsNotNull(String eventId);
}
