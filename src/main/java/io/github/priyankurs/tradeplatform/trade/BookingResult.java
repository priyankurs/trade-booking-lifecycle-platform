package io.github.priyankurs.tradeplatform.trade;

import java.util.List;

/** Outcome of a booking request. {@code replayed} is true when an Idempotency-Key was seen before. */
public record BookingResult(
        long tradeId,
        long tradeVersionId,
        int versionNumber,
        VersionStatus status,
        List<String> rejectionReasons,
        boolean replayed) {

    public BookingResult asReplay() {
        return new BookingResult(tradeId, tradeVersionId, versionNumber, status, rejectionReasons, true);
    }
}
