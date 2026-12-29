package dev.seatrush.inventory;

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

    long countByEventIdAndSoldOrderRefIsNotNull(String eventId);
}
