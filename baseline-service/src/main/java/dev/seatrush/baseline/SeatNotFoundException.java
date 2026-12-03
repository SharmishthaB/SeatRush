package dev.seatrush.baseline;

class SeatNotFoundException extends RuntimeException {

    SeatNotFoundException(String eventId, String seatId) {
        super("Seat " + seatId + " not found in event " + eventId);
    }
}
