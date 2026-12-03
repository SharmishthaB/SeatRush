package dev.seatrush.baseline;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Approach A: serialize purchases with MySQL row locks inside one transaction. */
@Service
public class PurchaseService {

    static final int MAX_SEATS_PER_USER = 4;

    private final SeatRepository seats;
    private final PurchaseRepository purchases;
    private final QuotaRepository quotas;
    private final TransactionTemplate transaction;

    PurchaseService(SeatRepository seats, PurchaseRepository purchases, QuotaRepository quotas,
                    PlatformTransactionManager transactionManager) {
        this.seats = seats;
        this.purchases = purchases;
        this.quotas = quotas;
        this.transaction = new TransactionTemplate(transactionManager);
        // READ COMMITTED avoids InnoDB gap locks around the quota upsert (decision 009);
        // correctness comes from the explicit FOR UPDATE row locks.
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public PurchaseResult purchase(String eventId, String seatId, String userId, String idempotencyKey) {
        try {
            return transaction.execute(status -> purchaseInTransaction(eventId, seatId, userId, idempotencyKey));
        } catch (DataIntegrityViolationException duplicateKey) {
            // Two requests with the same key raced; the other one committed first. Return its stored result.
            return purchases.findById(idempotencyKey)
                    .map(stored -> storedResult(stored, eventId, seatId, userId, idempotencyKey))
                    .orElseThrow(() -> duplicateKey);
        }
    }

    private PurchaseResult purchaseInTransaction(String eventId, String seatId, String userId, String idempotencyKey) {
        var previous = purchases.findById(idempotencyKey);
        if (previous.isPresent()) {
            return storedResult(previous.get(), eventId, seatId, userId, idempotencyKey);
        }
        if (!seats.existsByIdAndEventId(seatId, eventId)) {
            throw new SeatNotFoundException(eventId, seatId);
        }

        // Lock order is always quota row, then seat row, so two transactions can't wait on each other in a cycle.
        int seatsBought = quotas.lockAndGetSeatsBought(userId, eventId);
        Seat seat = seats.findForUpdate(seatId, eventId)
                .orElseThrow(() -> new SeatNotFoundException(eventId, seatId));

        PurchaseResult result = decide(seat, seatsBought);
        if (result instanceof PurchaseResult.Sold) {
            seat.sellTo(userId);
            quotas.increment(userId, eventId);
        }
        purchases.save(new Purchase(idempotencyKey, userId, eventId, seatId, result.outcome()));
        return result;
    }

    /** A key may only be retried for the identical request; anything else is a client bug (bug 004). */
    private static PurchaseResult storedResult(Purchase stored, String eventId, String seatId, String userId,
                                               String idempotencyKey) {
        if (!stored.isSameRequest(userId, eventId, seatId)) {
            throw new IdempotencyKeyReusedException(idempotencyKey);
        }
        return PurchaseResult.fromStored(stored);
    }

    private static PurchaseResult decide(Seat seat, int seatsBought) {
        if (!seat.isAvailable()) {
            return new PurchaseResult.Taken();
        }
        if (seatsBought >= MAX_SEATS_PER_USER) {
            return new PurchaseResult.LimitExceeded();
        }
        return new PurchaseResult.Sold(seat.getId());
    }
}
