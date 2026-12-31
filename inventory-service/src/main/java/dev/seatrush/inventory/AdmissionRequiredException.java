package dev.seatrush.inventory;

/** No valid admission token for this user and event: the buyer has to queue first. */
class AdmissionRequiredException extends RuntimeException {
}
