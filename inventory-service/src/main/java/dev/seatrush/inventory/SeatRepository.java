package dev.seatrush.inventory;

import org.springframework.data.jpa.repository.JpaRepository;

interface SeatRepository extends JpaRepository<Seat, String> {
}
