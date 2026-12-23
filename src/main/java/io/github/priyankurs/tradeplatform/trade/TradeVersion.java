package io.github.priyankurs.tradeplatform.trade;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/** Read model of one immutable trade version with its product terms. */
public record TradeVersion(
        long tradeVersionId,
        long tradeId,
        int versionNumber,
        Long previousVersionId,
        VersionStatus status,
        boolean latest,
        String counterparty,
        Direction direction,
        LocalDate tradeDate,
        LocalDate valueDate,
        String currency,
        BigDecimal notional,
        ProductType productType,
        ProductTerms terms,
        String createdBy,
        Instant createdAt) {

    public FcnTerms fcn() {
        if (terms instanceof FcnTerms f) {
            return f;
        }
        throw new IllegalStateException("Trade " + tradeId + " is not an FCN");
    }

    public BondTerms bond() {
        if (terms instanceof BondTerms b) {
            return b;
        }
        throw new IllegalStateException("Trade " + tradeId + " is not a bond");
    }
}
