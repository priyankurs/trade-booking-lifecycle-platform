package io.github.priyankurs.tradeplatform.trade;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Secondary-market bond purchase. The common notional is the face amount; {@code consideration} is the all-in
 * cash amount (clean price plus accrued interest) paid on {@code settlementDate}.
 */
public record BondTerms(
        @NotBlank String isin,
        @NotBlank String issuer,
        @NotBlank String securityDescription,
        @NotNull BigDecimal couponRate,
        int couponFrequency,
        @NotNull LocalDate bondMaturity,
        @NotNull BigDecimal price,
        @NotNull BigDecimal consideration,
        @NotNull LocalDate settlementDate) implements ProductTerms {

    public BondTerms withSettlementDate(LocalDate date) {
        return new BondTerms(isin, issuer, securityDescription, couponRate, couponFrequency, bondMaturity, price,
                consideration, date);
    }

    public BondTerms withPriceAndConsideration(BigDecimal newPrice, BigDecimal newConsideration) {
        return new BondTerms(isin, issuer, securityDescription, couponRate, couponFrequency, bondMaturity, newPrice,
                newConsideration, settlementDate);
    }
}
