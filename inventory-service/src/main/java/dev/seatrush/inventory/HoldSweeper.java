package dev.seatrush.inventory;

import java.time.Duration;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Frees seats that are held in Redis but have no hold row in MySQL, for example because Redis answered too late (bug 022).
 * If a save were even slower than MIN_AGE, two people could hold the seat, but still only one could buy it:
 * confirm.lua and the final MySQL update check the order.
 */
@Component
class HoldSweeper {

    /** Much longer than a save normally takes, so we don't free a seat whose row is still on the way. */
    static final Duration MIN_AGE = Duration.ofSeconds(60);
    private static final Logger log = LoggerFactory.getLogger(HoldSweeper.class);

    private final RedisInventory redis;
    private final HoldRepository holds;

    HoldSweeper(RedisInventory redis, HoldRepository holds) {
        this.redis = redis;
        this.holds = holds;
    }

    /** fixedRate, not fixedDelay: Spring runs fixedDelay jobs on one shared thread, so a slow sweep would delay the outbox relay. */
    @Scheduled(fixedRateString = "${seatrush.sweep-ms}")
    void sweep() {
        Map<String, String> old = redis.unsoldHoldsOlderThan(MIN_AGE);
        if (old.isEmpty()) return;
        Set<String> saved = holds.findSavedOrderRefs(old.values());
        old.forEach((key, orderRef) -> {
            if (!saved.contains(orderRef) && redis.freeStranded(key, orderRef)) {
                log.warn("Freed {}: held in Redis by order {}, but never saved in MySQL", key, orderRef);
            }
        });
    }
}
