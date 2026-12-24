package dev.seatrush.inventory;

class SeatNotFoundException extends RuntimeException {

    SeatNotFoundException(String eventId, String seatId) {
        super("No seat " + seatId + " in event " + eventId);
    }
}
