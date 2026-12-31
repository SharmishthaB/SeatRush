package dev.seatrush.inventory;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.CannotCreateTransactionException;

/** Hold flow: seat taken? (Redis) → idempotency lookup → Redis claim → MySQL hold + outbox → release if the save never happened (decisions 013, 018). */
@Service
class HoldService {

    private final RedisInventory redis;
    private final HoldStore store;
    private final HoldRepository holds;

    HoldService(RedisInventory redis, HoldStore store, HoldRepository holds) {
        this.redis = redis;
        this.store = store;
        this.holds = holds;
    }

    Hold hold(String eventId, String seatId, String userId, String idempotencyKey) {
        // Same user + key always gives the same orderRef, so a concurrent retry gets ALREADY_YOURS from Redis.
        // The length prefix keeps user "a" + key "b:c" different from user "a:b" + key "c" (bug 012).
        String orderRef = UUID.nameUUIDFromBytes((userId.length() + ":" + userId + ":" + idempotencyKey).getBytes(StandardCharsets.UTF_8)).toString();

        // Redis first: most buyers in a rush want a taken seat, and must not queue for a MySQL connection (bug 021).
        if (redis.isHeldByAnother(eventId, seatId, orderRef)) throw new HoldConflictException("TAKEN");

        var existing = holds.findByIdempotencyKey(idempotencyKey);
        if (existing.isPresent()) return replay(existing.get(), eventId, seatId, userId, idempotencyKey);

        // Millisecond precision to match TIMESTAMP(3), so the first response equals every replay.
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        switch (redis.claim(eventId, seatId, userId, orderRef, now)) {
            case NOT_FOUND -> throw new SeatNotFoundException(eventId, seatId);
            case TAKEN -> throw new HoldConflictException("TAKEN");
            case LIMIT_EXCEEDED -> throw new HoldConflictException("LIMIT_EXCEEDED");
            // Never write here: the first copy may have failed and released, and a write would resurrect it.
            case ALREADY_YOURS -> {
                return holds.findByIdempotencyKey(idempotencyKey)
                        .map(h -> replay(h, eventId, seatId, userId, idempotencyKey))
                        .orElseThrow(() -> new HoldConflictException("IN_PROGRESS"));
            }
            case HELD -> { /* we own the seat in Redis; record it below */ }
        }

        Hold hold = new Hold(orderRef, idempotencyKey, userId, eventId, seatId, now, now.plusSeconds(redis.holdTtlSeconds()));
        try {
            store.save(hold);
            return hold;
        } catch (DataIntegrityViolationException e) {
            // Another request with this key saved first (keys are global, decision 010).
            Hold winner = holds.findByIdempotencyKey(idempotencyKey).orElse(null);
            if (winner != null && winner.getOrderRef().equals(orderRef) && winner.isSameRequest(userId, eventId, seatId)) {
                return winner;
            }
            redis.release(eventId, seatId, userId, orderRef);
            if (winner == null) throw e;
            throw new IdempotencyKeyReusedException(idempotencyKey);
        } catch (CannotCreateTransactionException e) {
            redis.release(eventId, seatId, userId, orderRef); // compensation: nothing was written, so freeing is safe
            throw e;
        }
        // Any other error may come after MySQL committed. Freeing the seat then could double-hold it,
        // so we don't catch it: the hold's TTL frees the seat instead (decision 018).
    }

    private Hold replay(Hold stored, String eventId, String seatId, String userId, String idempotencyKey) {
        if (!stored.isSameRequest(userId, eventId, seatId)) throw new IdempotencyKeyReusedException(idempotencyKey);
        return stored;
    }
}
