package dev.seatrush.inventory;

import org.apache.kafka.clients.consumer.ConsumerRecord;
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

/** Carries out booking-service's commands. Anything thrown here is retried, then dead-lettered (KafkaErrorConfig). */
@Component
class SeatCommandListener {

    private final SeatEventReader reader;
    private final SeatSaleService sales;
    private final RedisInventory redis;

    SeatCommandListener(SeatEventReader reader, SeatSaleService sales, RedisInventory redis) {
        this.reader = reader;
        this.sales = sales;
        this.redis = redis;
    }

    @KafkaListener(topics = Topics.SEAT_COMMANDS, groupId = "inventory-service")
    void onCommand(ConsumerRecord<String, String> message) {
        SeatEvent command = reader.read(message);
        switch (command) {
            case ConfirmSeat confirm -> sales.confirm(confirm);
            case ReleaseSeat r -> redis.release(r.eventId(), r.seatId(), r.userId(), r.orderRef());
            case SeatHeld _, SeatSold _, SeatRejected _ ->
                    throw new UnreadableMessageException("Not a command: " + command);
        }
    }
}
