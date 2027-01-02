package dev.seatrush.inventory;

import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import dev.seatrush.inventory.RedisInventory.RedisHold;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;

/**
 * Compares Redis with MySQL and corrects Redis (decisions 029, 032). MySQL is the record and is never changed here.
 * Every repair can be repeated, so a run that stops halfway is finished by the next one.
 */
@Component
class Reconciler {

    /**
     * Much longer than a save normally takes, so we don't free a seat whose row is still on the way.
     * If a save were even slower, two people could hold the seat, but still only one could buy it:
     * confirm.lua and the final MySQL update check the order.
     */
    static final Duration MIN_AGE = Duration.ofSeconds(60);
    private static final Logger log = LoggerFactory.getLogger(Reconciler.class);

    private final RedisInventory redis;
    private final HoldRepository holds;
    private final SeatRepository seats;
    private final Map<Drift, AtomicInteger> lastFound = new EnumMap<>(Drift.class);
    private final Map<Drift, Counter> repaired = new EnumMap<>(Drift.class);
    private final Timer finishedRuns;

    Reconciler(RedisInventory redis, HoldRepository holds, SeatRepository seats, MeterRegistry metrics) {
        this.redis = redis;
        this.holds = holds;
        this.seats = seats;
        // All registered now, so a kind that never happened shows 0 instead of being missing.
        for (Drift kind : Drift.values()) {
            String name = kind.name().toLowerCase(Locale.ROOT);
            lastFound.put(kind, metrics.gauge("seatrush.drift.found", Tags.of("kind", name), new AtomicInteger()));
            if (kind.repaired) repaired.put(kind, metrics.counter("seatrush.drift.repaired", "kind", name));
        }
        finishedRuns = metrics.timer("seatrush.reconciler.run");
    }

    /** fixedRate, not fixedDelay: Spring runs fixedDelay jobs on one shared thread, so a slow run would delay the outbox relay. */
    @Scheduled(fixedRateString = "${seatrush.sweep-ms}")
    void run() {
        long start = System.nanoTime();
        Map<Drift, Integer> found = reconcile();
        found.forEach((kind, count) -> lastFound.get(kind).set(count));
        // Not reached if the run failed: lastFound is only as fresh as the last finished run, and this shows when that was.
        finishedRuns.record(Duration.ofNanos(System.nanoTime() - start));
        if (found.values().stream().anyMatch(count -> count > 0)) log.warn("Redis and MySQL disagreed: {}", found);
    }

    /** One run. Returns how much of each kind it found. */
    Map<Drift, Integer> reconcile() {
        Map<Drift, Integer> found = new EnumMap<>(Drift.class);
        for (Drift kind : Drift.values()) found.put(kind, 0);

        // Before reading the holds: if Redis is emptied during this run, we would list the seats without their sales (bug 027).
        List<String> incomplete = eventsWithMissingSeats();
        // Redis before MySQL, so a hold or sale made meanwhile isn't mistaken for one that MySQL never saved.
        Map<String, RedisHold> inRedis = redis.allHolds();
        freeStranded(inRedis, found);
        restoreSales(inRedis, found);
        restoreHolds(inRedis, found);
        // Last: a seat can't be claimed until it is listed, so after a wipe nobody can take a sold or held one.
        restoreSeatLists(incomplete, found);
        return found;
    }

    private void freeStranded(Map<String, RedisHold> inRedis, Map<Drift, Integer> found) {
        Map<String, String> old = new HashMap<>();
        inRedis.forEach((key, hold) -> {
            if (!hold.sold() && hold.secondsLeft() <= redis.holdTtlSeconds() - MIN_AGE.toSeconds()) old.put(key, hold.orderRef());
        });
        if (old.isEmpty()) return;
        Set<String> saved = holds.findSavedOrderRefs(old.values());
        old.forEach((key, orderRef) -> {
            if (!saved.contains(orderRef) && redis.freeStranded(key, orderRef)) count(found, Drift.STRANDED, 1);
        });
    }

    private void restoreSales(Map<String, RedisHold> inRedis, Map<Drift, Integer> found) {
        List<SeatOwner> sold = seats.findSoldSeats();
        Set<String> soldKeys = sold.stream().map(Reconciler::key).collect(Collectors.toSet());
        inRedis.forEach((key, hold) -> {
            if (hold.sold() && !soldKeys.contains(key)) count(found, Drift.SOLD_ONLY_IN_REDIS, 1);
        });
        for (SeatOwner owner : sold) {
            RedisHold hold = inRedis.get(key(owner));
            boolean correct = hold != null && hold.sold() && hold.orderRef().equals(owner.orderRef());
            if (!correct && redis.restore(owner).equals("RESTORED")) count(found, Drift.SALE_MISSING, 1);
        }
    }

    private void restoreHolds(Map<String, RedisHold> inRedis, Map<Drift, Integer> found) {
        for (SeatOwner owner : holds.findLiveHolds(Instant.now())) {
            RedisHold hold = inRedis.get(key(owner));
            if (hold != null && hold.orderRef().equals(owner.orderRef())) continue;
            switch (redis.restore(owner)) {
                case "RESTORED" -> count(found, Drift.HOLD_MISSING, 1);
                case "CONFLICT" -> count(found, Drift.HOLD_CONFLICT, 1);
                default -> { /* OK: the hold was made after we read Redis */ }
            }
        }
    }

    private List<String> eventsWithMissingSeats() {
        return seats.countSeatsPerEvent().stream()
                .filter(row -> redis.countSeats((String) row[0]) != (Long) row[1])
                .map(row -> (String) row[0])
                .toList();
    }

    private void restoreSeatLists(List<String> eventIds, Map<Drift, Integer> found) {
        for (String eventId : eventIds) {
            count(found, Drift.SEAT_NOT_LISTED, (int) redis.addSeats(eventId, seats.findIdsByEvent(eventId)));
        }
    }

    private static String key(SeatOwner owner) {
        return RedisInventory.holdKey(owner.eventId(), owner.seatId());
    }

    private void count(Map<Drift, Integer> found, Drift kind, int count) {
        found.merge(kind, count, Integer::sum);
        if (kind.repaired) repaired.get(kind).increment(count); // here, so a run that fails later still counts its repairs
    }
}
