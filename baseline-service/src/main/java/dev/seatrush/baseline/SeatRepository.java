package dev.seatrush.baseline;

import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

interface SeatRepository extends JpaRepository<Seat, String> {

    boolean existsByIdAndEventId(String id, String eventId);

    /** SELECT ... FOR UPDATE: other transactions wanting this seat wait until we commit. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from Seat s where s.id = :id and s.eventId = :eventId")
    Optional<Seat> findForUpdate(String id, String eventId);

    long countByEventIdAndStatus(String eventId, Seat.Status status);
}
