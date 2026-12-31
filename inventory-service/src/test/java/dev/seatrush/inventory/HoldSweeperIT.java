package dev.seatrush.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;

/** Bug 022: seats held in Redis whose hold never reached MySQL. Tests age a hold by shortening its time left. */
@SpringBootTest
@Import(TestcontainersConfig.class)
class HoldSweeperIT {

    @Autowired HoldSweeper sweeper;
    @Autowired RedisInventory inventory;
    @Autowired HoldStore store;
    @Autowired StringRedisTemplate redis;

    private final Instant now = Instant.now();
    private final String eventId = UUID.randomUUID().toString();
    private final String orderRef = UUID.randomUUID().toString();

    @BeforeEach
    void claimSeat() {
        inventory.addSeats(eventId, List.of("s1"));
        assertThat(inventory.claim(eventId, "s1", "alice", orderRef, now)).isEqualTo(ClaimResult.HELD);
    }

    private void age(Duration age) {
        redis.expire("hold:{" + eventId + "}:s1", Duration.ofSeconds(inventory.holdTtlSeconds()).minus(age));
    }

    private ClaimResult bobClaims() {
        return inventory.claim(eventId, "s1", "bob", "bobs-order", now);
    }

    @Test
    void oldHoldWithoutMySqlRowIsFreed() {
        age(Duration.ofSeconds(61));
        sweeper.sweep();
        assertThat(bobClaims()).isEqualTo(ClaimResult.HELD);
    }

    @Test
    void savedHoldIsKept() {
        store.save(new Hold(orderRef, orderRef, "alice", eventId, "s1", now, now.plusSeconds(300)));
        age(Duration.ofSeconds(61));
        sweeper.sweep();
        assertThat(bobClaims()).isEqualTo(ClaimResult.TAKEN);
    }

    /** Its save may still be on the way. */
    @Test
    void youngHoldIsKept() {
        age(Duration.ofSeconds(50));
        sweeper.sweep();
        assertThat(bobClaims()).isEqualTo(ClaimResult.TAKEN);
    }

    @Test
    void soldSeatIsKept() {
        assertThat(inventory.confirm(eventId, "s1", "alice", orderRef)).isTrue();
        sweeper.sweep();
        assertThat(bobClaims()).isEqualTo(ClaimResult.TAKEN);
    }
}
