package dev.seatrush.inventory;

import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import dev.seatrush.inventory.RedisInventory.RedisHold;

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

    Reconciler(RedisInventory redis, HoldRepository holds, SeatRepository seats) {
        this.redis = redis;
        this.holds = holds;
        this.seats = seats;
    }

    /** fixedRate, not fixedDelay: Spring runs fixedDelay jobs on one shared thread, so a slow run would delay the outbox relay. */
    @Scheduled(fixedRateString = "${seatrush.sweep-ms}")
    void run() {
        Map<Drift, Integer> found = reconcile();
        if (found.values().stream().anyMatch(count -> count > 0)) log.warn("Redis and MySQL disagreed: {}", found);
    }

    /** One run. Returns how much of each kind it found. */
    Map<Drift, Integer> reconcile() {
        Map<Drift, Integer> found = new EnumMap<>(Drift.class);
        for (Drift kind : Drift.values()) found.put(kind, 0);

        // Redis before MySQL, so a hold or sale made meanwhile isn't mistaken for one that MySQL never saved.
        Map<String, RedisHold> inRedis = redis.allHolds();
        freeStranded(inRedis, found);
        restoreSales(inRedis, found);
        restoreHolds(inRedis, found);
        // Last: a seat can't be claimed until it is listed, so after a wipe nobody can take a sold or held one.
        restoreSeatLists(found);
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
            if (!saved.contains(orderRef) && redis.freeStranded(key, orderRef)) add(found, Drift.STRANDED, 1);
        });
    }

    private void restoreSales(Map<String, RedisHold> inRedis, Map<Drift, Integer> found) {
        List<SeatOwner> sold = seats.findSoldSeats();
        Set<String> soldKeys = sold.stream().map(Reconciler::key).collect(Collectors.toSet());
        inRedis.forEach((key, hold) -> {
            if (hold.sold() && !soldKeys.contains(key)) add(found, Drift.SOLD_ONLY_IN_REDIS, 1);
        });
        for (SeatOwner owner : sold) {
            RedisHold hold = inRedis.get(key(owner));
            boolean correct = hold != null && hold.sold() && hold.orderRef().equals(owner.orderRef());
            if (!correct && redis.restore(owner).equals("RESTORED")) add(found, Drift.SALE_MISSING, 1);
        }
    }

    private void restoreHolds(Map<String, RedisHold> inRedis, Map<Drift, Integer> found) {
        for (SeatOwner owner : holds.findLiveHolds(Instant.now())) {
            RedisHold hold = inRedis.get(key(owner));
            if (hold != null && hold.orderRef().equals(owner.orderRef())) continue;
            switch (redis.restore(owner)) {
                case "RESTORED" -> add(found, Drift.HOLD_MISSING, 1);
                case "CONFLICT" -> add(found, Drift.HOLD_CONFLICT, 1);
                default -> { /* OK: the hold was made after we read Redis */ }
            }
        }
    }

    private void restoreSeatLists(Map<Drift, Integer> found) {
        for (Object[] row : seats.countSeatsPerEvent()) {
            String eventId = (String) row[0];
            long inMySql = (Long) row[1];
            if (redis.countSeats(eventId) != inMySql) {
                add(found, Drift.SEAT_NOT_LISTED, (int) redis.addSeats(eventId, seats.findIdsByEvent(eventId)));
            }
        }
    }

    private static String key(SeatOwner owner) {
        return RedisInventory.holdKey(owner.eventId(), owner.seatId());
    }

    private static void add(Map<Drift, Integer> found, Drift kind, int count) {
        found.merge(kind, count, Integer::sum);
    }
}
