package io.github.priyankurs.tradeplatform.trade;

import java.util.Set;

/**
 * Status of one trade version.
 *
 * <pre>
 * DRAFT ──validation ok──▶ BOOKED ──amendment──▶ SUPERSEDED   (a newer version takes over)
 *   │                        ├────cancel──────▶ CANCELLED
 *   │                        ├────final fixing▶ MATURED
 *   │                        └────knock-out───▶ TERMINATED_EARLY
 *   └──validation fails──▶ REJECTED
 * </pre>
 */
public enum VersionStatus {
    DRAFT,
    BOOKED,
    REJECTED,
    SUPERSEDED,
    CANCELLED,
    MATURED,
    TERMINATED_EARLY;

    private static final Set<VersionStatus> FROM_BOOKED = Set.of(SUPERSEDED, CANCELLED, MATURED, TERMINATED_EARLY);

    public boolean canTransitionTo(VersionStatus target) {
        return switch (this) {
            case DRAFT -> target == BOOKED || target == REJECTED;
            case BOOKED -> FROM_BOOKED.contains(target);
            default -> false;
        };
    }
}
