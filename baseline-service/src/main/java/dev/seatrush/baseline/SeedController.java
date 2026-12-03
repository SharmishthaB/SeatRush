package dev.seatrush.baseline;

import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Test and load-test helper: creates seats. Disabled when the "prod" profile is active. */
@RestController
@Profile("!prod")
class SeedController {

    static final int MAX_SEATS_PER_SEED = 10_000;

    private final SeatRepository seats;

    SeedController(SeatRepository seats) {
        this.seats = seats;
    }

    @PostMapping("/api/baseline/events/{eventId}/seed")
    List<String> seed(@PathVariable String eventId, @RequestParam("seats") int count) {
        if (count < 1 || count > MAX_SEATS_PER_SEED) {
            throw new IllegalArgumentException("seats must be between 1 and " + MAX_SEATS_PER_SEED);
        }
        List<Seat> created = IntStream.rangeClosed(1, count)
                .mapToObj(n -> new Seat(UUID.randomUUID().toString(), eventId, "S" + n))
                .toList();
        return seats.saveAll(created).stream().map(Seat::getId).toList();
    }
}
