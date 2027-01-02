package dev.seatrush.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.RedisServerCommands;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/** Redis is repaired from MySQL (decisions 029, 032). Tests call reconcile() themselves, so the scheduled run is off. */
@SpringBootTest(properties = "seatrush.sweep-ms=3600000")
@Import(TestcontainersConfig.class)
class ReconcilerIT {

    @Autowired Reconciler reconciler;
    @MockitoSpyBean RedisInventory inventory; // real by default; one test makes it fail
    @Autowired HoldStore store;
    @Autowired HoldRepository holds;
    @Autowired SeatRepository seats;
    @Autowired StringRedisTemplate redis;
    @Autowired JdbcTemplate jdbc;

    private final Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
    private final String eventId = UUID.randomUUID().toString();

    /** Empty stores, so the counts belong to one test. */
    @BeforeEach
    void emptyStores() {
        wipeRedis();
        jdbc.update("DELETE FROM hold");
        jdbc.update("DELETE FROM seat");
    }

    private void wipeRedis() {
        redis.execute((RedisCallback<Void>) connection -> {
            connection.serverCommands().flushAll(RedisServerCommands.FlushOption.SYNC);
            return null;
        });
    }

    private List<String> seed(int count) {
        List<String> ids = Stream.generate(() -> UUID.randomUUID().toString()).limit(count).toList();
        seats.saveAll(ids.stream().map(id -> new Seat(id, eventId, "S")).toList());
        inventory.addSeats(eventId, ids);
        return ids;
    }

    private ClaimResult claim(String seatId, String userId, String orderRef) {
        return inventory.claim(eventId, seatId, userId, orderRef, Instant.now());
    }

    private ClaimResult bobClaims(String seatId) {
        return claim(seatId, "bob", "bobs-order");
    }

    private void saveHold(String seatId, String userId, String orderRef, Instant expiresAt) {
        store.save(new Hold(orderRef, orderRef, userId, eventId, seatId, now, expiresAt));
    }

    /** A complete hold, in both stores. Returns its order number. */
    private String hold(String seatId, String userId) {
        String orderRef = UUID.randomUUID().toString();
        assertThat(claim(seatId, userId, orderRef)).isEqualTo(ClaimResult.HELD);
        saveHold(seatId, userId, orderRef, now.plusSeconds(300));
        return orderRef;
    }

    private String sell(String seatId, String userId) {
        String orderRef = hold(seatId, userId);
        assertThat(inventory.confirm(eventId, seatId, userId, orderRef)).isTrue();
        jdbc.update("UPDATE seat SET sold_order_ref = ? WHERE id = ?", orderRef, seatId);
        return orderRef;
    }

    private String holdKey(String seatId) {
        return "hold:{" + eventId + "}:" + seatId;
    }

    private String holder(String seatId) {
        return redis.opsForValue().get(holdKey(seatId));
    }

    private long endsAt(String key) {
        return redis.execute(RedisScript.of("return redis.call('PEXPIRETIME', KEYS[1])", Long.class), List.of(key));
    }

    /** Looks as if the hold was made that long ago. */
    private void age(String seatId, Duration age) {
        redis.expire(holdKey(seatId), Duration.ofSeconds(inventory.holdTtlSeconds()).minus(age));
    }

    @Test
    void allHoldsReadsEveryBatchAndKeepsAnswersTogether() {
        int count = RedisInventory.READ_BATCH + 5; // the last batch is not full
        for (int i = 0; i < count; i++) {
            if (i % 2 == 0) redis.opsForValue().set(holdKey("s" + i), "order-" + i);
            else redis.opsForValue().set(holdKey("s" + i), "order-" + i, Duration.ofSeconds(300));
        }

        Map<String, RedisInventory.RedisHold> all = inventory.allHolds();

        assertThat(all).hasSize(count);
        for (int i = 0; i < count; i++) {
            RedisInventory.RedisHold hold = all.get(holdKey("s" + i));
            assertThat(hold.orderRef()).isEqualTo("order-" + i);
            assertThat(hold.sold()).isEqualTo(i % 2 == 0);
        }
    }

    // Held in Redis, never saved in MySQL (bug 022)

    @Test
    void oldHoldWithoutMySqlRowIsFreed() {
        String seat = seed(1).getFirst();
        claim(seat, "alice", "alices-order");
        age(seat, Duration.ofSeconds(61));

        assertThat(reconciler.reconcile()).containsEntry(Drift.STRANDED, 1);

        assertThat(bobClaims(seat)).isEqualTo(ClaimResult.HELD);
    }

    @Test
    void savedHoldIsKept() {
        String seat = seed(1).getFirst();
        hold(seat, "alice");
        age(seat, Duration.ofSeconds(61));

        reconciler.reconcile();

        assertThat(bobClaims(seat)).isEqualTo(ClaimResult.TAKEN);
    }

    /** Its save may still be on the way. */
    @Test
    void youngHoldIsKept() {
        String seat = seed(1).getFirst();
        claim(seat, "alice", "alices-order");
        age(seat, Duration.ofSeconds(50));

        reconciler.reconcile();

        assertThat(bobClaims(seat)).isEqualTo(ClaimResult.TAKEN);
    }

    @Test
    void soldSeatIsKept() {
        String seat = seed(1).getFirst();
        sell(seat, "alice");

        reconciler.reconcile();

        assertThat(bobClaims(seat)).isEqualTo(ClaimResult.TAKEN);
    }

    // Lost by Redis, restored from MySQL (decision 032)

    @Test
    void soldSeatIsRestoredAfterAWipe() {
        String seat = seed(1).getFirst();
        sell(seat, "alice");
        wipeRedis();

        assertThat(reconciler.reconcile()).containsEntry(Drift.SALE_MISSING, 1);

        assertThat(bobClaims(seat)).isEqualTo(ClaimResult.TAKEN);
        assertThat(redis.getExpire(holdKey(seat))).as("a sold seat never expires").isEqualTo(-1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "still a hold", "another order"})
    void saleMissingFromAnOldSnapshotIsRestored(String redisShows) {
        String seat = seed(1).getFirst();
        String orderRef = sell(seat, "alice");
        switch (redisShows) {
            case "missing" -> redis.delete(holdKey(seat));
            case "still a hold" -> redis.expire(holdKey(seat), Duration.ofSeconds(200));
            default -> redis.opsForValue().set(holdKey(seat), "bobs-order", Duration.ofSeconds(200));
        }

        assertThat(reconciler.reconcile()).containsEntry(Drift.SALE_MISSING, 1);

        assertThat(holder(seat)).isEqualTo(orderRef);
        assertThat(redis.getExpire(holdKey(seat))).isEqualTo(-1);
    }

    @Test
    void liveHoldIsRestoredWithItsOriginalEnd() {
        String seat = seed(1).getFirst();
        Instant end = now.plusSeconds(100);
        saveHold(seat, "alice", "alices-order", end);
        wipeRedis();

        assertThat(reconciler.reconcile()).containsEntry(Drift.HOLD_MISSING, 1);

        assertThat(bobClaims(seat)).isEqualTo(ClaimResult.TAKEN);
        assertThat(endsAt(holdKey(seat))).isEqualTo(end.toEpochMilli());
    }

    @Test
    void seatListIsRestored() {
        List<String> ids = seed(3);
        wipeRedis();
        assertThat(bobClaims(ids.getFirst())).isEqualTo(ClaimResult.NOT_FOUND);

        assertThat(reconciler.reconcile()).containsEntry(Drift.SEAT_NOT_LISTED, 3);

        assertThat(bobClaims(ids.getFirst())).isEqualTo(ClaimResult.HELD);
    }

    /** The seat list comes last: until the sale is back in Redis, nobody may claim the seat. */
    @Test
    void failedRepairKeepsSeatsUnclaimable() {
        String seat = seed(1).getFirst();
        sell(seat, "alice");
        wipeRedis();
        doThrow(new IllegalStateException("Redis died halfway")).when(inventory).restore(any());

        assertThatThrownBy(() -> reconciler.reconcile()).hasMessage("Redis died halfway");
        assertThat(bobClaims(seat)).isEqualTo(ClaimResult.NOT_FOUND);

        reset(inventory); // Redis is back
        reconciler.reconcile();
        assertThat(bobClaims(seat)).isEqualTo(ClaimResult.TAKEN);
    }

    /** That run still trusts what it read before the wipe, so it must not list the seats again (bug 027). */
    @Test
    void wipeDuringARunKeepsSoldSeatsUnclaimable() {
        String seat = seed(1).getFirst();
        sell(seat, "alice");
        doAnswer(call -> {
            Object read = call.callRealMethod();
            wipeRedis();
            return read;
        }).when(inventory).allHolds();

        reconciler.reconcile();
        assertThat(bobClaims(seat)).isEqualTo(ClaimResult.NOT_FOUND);

        reset(inventory);
        reconciler.reconcile();
        assertThat(bobClaims(seat)).isEqualTo(ClaimResult.TAKEN);
    }

    @Test
    void newerBuyersHoldIsKept() {
        String seat = seed(1).getFirst();
        hold(seat, "alice");
        redis.delete(holdKey(seat)); // an old snapshot, from before alice's hold
        assertThat(bobClaims(seat)).isEqualTo(ClaimResult.HELD);

        assertThat(reconciler.reconcile()).containsEntry(Drift.HOLD_CONFLICT, 1);

        assertThat(holder(seat)).isEqualTo("bobs-order");
    }

    /** The buyer's hold row stays live for up to 5 minutes after the sale. */
    @Test
    void justSoldSeatIsNotAConflict() {
        sell(seed(1).getFirst(), "alice");
        assertThat(reconciler.reconcile().values()).containsOnly(0);
    }

    @Test
    void releasedHoldIsNotRestored() {
        String seat = seed(1).getFirst();
        String orderRef = hold(seat, "alice");
        holds.expire(orderRef, Instant.now());
        inventory.release(eventId, seat, "alice", orderRef);

        reconciler.reconcile();

        assertThat(bobClaims(seat)).isEqualTo(ClaimResult.HELD);
    }

    @Test
    void seatLimitSurvivesAWipe() {
        List<String> ids = seed(5);
        sell(ids.get(0), "alice");
        for (int i = 1; i <= 3; i++) hold(ids.get(i), "alice");
        wipeRedis();

        reconciler.reconcile();

        assertThat(claim(ids.get(4), "alice", "fifth-order")).isEqualTo(ClaimResult.LIMIT_EXCEEDED);
    }

    @ParameterizedTest
    @CsvSource({"100, 200", "200, 100"})
    void seatCountLastsUntilTheLatestHoldEnds(int firstEnds, int secondEnds) {
        List<String> ids = seed(2);

        inventory.restore(new SeatOwner(eventId, ids.get(0), "order-1", "alice", now.plusSeconds(firstEnds)));
        inventory.restore(new SeatOwner(eventId, ids.get(1), "order-2", "alice", now.plusSeconds(secondEnds)));

        assertThat(endsAt("user:{" + eventId + "}:alice")).isEqualTo(now.plusSeconds(200).toEpochMilli());
    }

    /** The sale may be halfway: Redis is confirmed first, and Kafka retries the rest. */
    @Test
    void saleOnlyInRedisIsCountedNotChanged() {
        String seat = seed(1).getFirst();
        String orderRef = hold(seat, "alice");
        inventory.confirm(eventId, seat, "alice", orderRef);

        assertThat(reconciler.reconcile()).containsEntry(Drift.SOLD_ONLY_IN_REDIS, 1);

        assertThat(holder(seat)).isEqualTo(orderRef);
        assertThat(redis.getExpire(holdKey(seat))).isEqualTo(-1);
    }

    @Test
    void secondRunFindsNothing() {
        List<String> ids = seed(3);
        sell(ids.get(0), "alice");
        hold(ids.get(1), "carol");
        wipeRedis();

        assertThat(reconciler.reconcile()).containsEntry(Drift.SALE_MISSING, 1)
                .containsEntry(Drift.HOLD_MISSING, 1).containsEntry(Drift.SEAT_NOT_LISTED, 3);
        assertThat(reconciler.reconcile().values()).containsOnly(0);
    }
}
