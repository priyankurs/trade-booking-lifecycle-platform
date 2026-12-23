package io.github.priyankurs.tradeplatform.trade;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** Worst-of Fixed Coupon Note terms. */
public record FcnTerms(
        @NotNull BasketType basketType,
        @NotNull BigDecimal couponRate,
        @NotNull DayCount dayCount,
        @NotNull ObservationFrequency koObservation,
        @NotNull PayoutFrequency payoutFrequency,
        @NotNull LocalDate maturityDate,
        @NotBlank String settlementCurrency,
        @NotEmpty List<@Valid Underlying> underlyings) implements ProductTerms {

    public enum BasketType { WORST_OF }

    public enum DayCount { ACT_365 }

    public enum ObservationFrequency { MONTHLY }

    public enum PayoutFrequency { AT_MATURITY }

    public FcnTerms {
        underlyings = underlyings == null ? List.of() : List.copyOf(underlyings);
    }

    public FcnTerms withCouponRate(BigDecimal rate) {
        return new FcnTerms(basketType, rate, dayCount, koObservation, payoutFrequency, maturityDate,
                settlementCurrency, underlyings);
    }

    public FcnTerms withMaturityDate(LocalDate date) {
        return new FcnTerms(basketType, couponRate, dayCount, koObservation, payoutFrequency, date,
                settlementCurrency, underlyings);
    }
}
