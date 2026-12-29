package dev.seatrush.payment;

/** AUTHORIZED = money reserved, CAPTURED = money taken. */
enum PaymentStatus { AUTHORIZED, DECLINED, CAPTURED, CANCELLED }
