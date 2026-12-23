package io.github.priyankurs.tradeplatform.settlement;

import java.util.Map;
import java.util.Set;

/**
 * Operational settlement status, driven by the custody / settlement integration:
 * PENDING → INSTRUCTED → MATCHED → SETTLED, with FAILED possible from any live state and re-instruction after a
 * failure. CANCELLED only from PENDING (nothing has been sent yet).
 */
public enum SettlementStatus {
    PENDING,
    INSTRUCTED,
    MATCHED,
    SETTLED,
    FAILED,
    CANCELLED;

    private static final Map<SettlementStatus, Set<SettlementStatus>> ALLOWED = Map.of(
            PENDING, Set.of(INSTRUCTED, FAILED, CANCELLED),
            INSTRUCTED, Set.of(MATCHED, FAILED),
            MATCHED, Set.of(SETTLED, FAILED),
            FAILED, Set.of(INSTRUCTED),
            SETTLED, Set.of(),
            CANCELLED, Set.of());

    public boolean canMoveTo(SettlementStatus target) {
        return ALLOWED.get(this).contains(target);
    }

    public boolean moneyMoving() {
        return this == INSTRUCTED || this == MATCHED || this == SETTLED;
    }
}
