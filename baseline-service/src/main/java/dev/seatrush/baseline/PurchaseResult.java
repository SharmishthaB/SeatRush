package dev.seatrush.baseline;

/** Every possible business outcome of a purchase; the compiler forces callers to handle all three. */
public sealed interface PurchaseResult {

    record Sold(String seatId) implements PurchaseResult {}

    record Taken() implements PurchaseResult {}

    record LimitExceeded() implements PurchaseResult {}

    /** Name stored in purchase.outcome. */
    default String outcome() {
        return switch (this) {
            case Sold s -> "SOLD";
            case Taken t -> "SEAT_TAKEN";
            case LimitExceeded l -> "LIMIT_EXCEEDED";
        };
    }

    static PurchaseResult fromStored(Purchase purchase) {
        return switch (purchase.getOutcome()) {
            case "SOLD" -> new Sold(purchase.getSeatId());
            case "SEAT_TAKEN" -> new Taken();
            case "LIMIT_EXCEEDED" -> new LimitExceeded();
            default -> throw new IllegalStateException("Unknown stored outcome: " + purchase.getOutcome());
        };
    }
}
