package dev.seatrush.booking;

/** payment-service's answers. A copy on purpose: services share an HTTP contract, not Java classes. */
enum PaymentStatus { AUTHORIZED, DECLINED, CAPTURED, CANCELLED }
