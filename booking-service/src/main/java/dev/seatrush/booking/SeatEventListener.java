package dev.seatrush.booking;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import dev.seatrush.common.events.ConfirmSeat;
import dev.seatrush.common.events.ReleaseSeat;
import dev.seatrush.common.events.SeatEvent;
import dev.seatrush.common.events.SeatHeld;
import dev.seatrush.common.events.SeatRejected;
import dev.seatrush.common.events.SeatSold;
import dev.seatrush.common.messaging.SeatEventReader;
import dev.seatrush.common.messaging.Topics;
import dev.seatrush.common.messaging.UnreadableMessageException;

/**
 * Applies inventory-service's events to orders. It never calls payment-service: one slow call would hold up
 * every later message of the same concert (decision 021).
 */
@Component
class SeatEventListener {

    private static final Logger log = LoggerFactory.getLogger(SeatEventListener.class);

    private final SeatEventReader reader;
    private final OrderStore orders;

    SeatEventListener(SeatEventReader reader, OrderStore orders) {
        this.reader = reader;
        this.orders = orders;
    }

    @KafkaListener(topics = Topics.SEAT_EVENTS, groupId = "booking-service")
    void onEvent(ConsumerRecord<String, String> message) {
        SeatEvent event = reader.read(message);
        switch (event) {
            case SeatHeld held -> orders.create(held);
            case SeatSold sold -> applyReply(sold.orderRef(), OrderStatus.CAPTURING);
            case SeatRejected rejected -> applyReply(rejected.orderRef(), OrderStatus.CANCELLING);
            case ConfirmSeat _, ReleaseSeat _ -> throw new UnreadableMessageException("Not an event: " + event);
        }
    }

    private void applyReply(String orderRef, OrderStatus next) {
        if (!orders.move(orderRef, OrderStatus.CONFIRMING, next)) {
            log.info("Ignored repeated or late reply for order {}: not in CONFIRMING, so not moved to {}", orderRef, next);
        }
    }
}
