package dev.seatrush.inventory;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Test and load-test helpers: seeding and stats (stats SCANs Redis, so it must not be public). Off in "prod". */
@RestController
@Profile("!prod")
class SeedController {

    static final int MAX_SEATS_PER_SEED = 10_000;

    private final SeatRepository seats;
    private final RedisInventory redis;
    private final HoldRepository holds;

    SeedController(SeatRepository seats, RedisInventory redis, HoldRepository holds) {
        this.seats = seats;
        this.redis = redis;
        this.holds = holds;
    }

    @PostMapping("/api/inventory/events/{eventId}/seed")
    List<String> seed(@PathVariable String eventId, @RequestParam("seats") int count) {
        if (count < 1 || count > MAX_SEATS_PER_SEED) {
            throw new IllegalArgumentException("seats must be between 1 and " + MAX_SEATS_PER_SEED);
        }
        List<String> ids = seats.saveAll(IntStream.rangeClosed(1, count)
                        .mapToObj(n -> new Seat(UUID.randomUUID().toString(), eventId, "S" + n))
                        .toList())
                .stream().map(Seat::getId).toList();
        redis.addSeats(eventId, ids);
        return ids;
    }

    @GetMapping("/api/inventory/events/{eventId}/stats")
    Map<String, Long> stats(@PathVariable String eventId) {
        return Map.of(
                "held", redis.countHolds(eventId),
                "sold", seats.countByEventIdAndSoldOrderRefIsNotNull(eventId),
                "holdRows", holds.countByEventId(eventId),
                "doubleHeld", holds.countDoubleHeldSeats(eventId));
    }
}
