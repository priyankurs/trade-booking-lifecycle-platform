package io.github.priyankurs.tradeplatform.lifecycle;

import io.github.priyankurs.tradeplatform.trade.FcnTerms;
import io.github.priyankurs.tradeplatform.trade.Underlying;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Pure evaluation of a worst-of FCN observation. No I/O, so every payoff branch is unit-tested directly.
 *
 * <ul>
 *   <li><b>Knock-out</b> (monthly, before maturity): the note redeems early only if <em>every</em> underlying is at
 *       or above its knock-out level, i.e. the worst performer has reached its KO. This is the standard worst-of
 *       convention.</li>
 *   <li><b>Final fixing</b>: if the worst performer (lowest observed / initial spot) is at or above its strike, the
 *       client gets par plus coupon in cash. Otherwise the client gets the coupon in cash and physical delivery of
 *       notional / strike units of the worst performer.</li>
 * </ul>
 */
public final class FixingEvaluator {

    public enum OutcomeKind { NO_EVENT, KNOCKED_OUT, MATURED_AT_PAR, MATURED_WITH_CONVERSION }

    public record Observation(String symbol, BigDecimal price, BigDecimal performance, boolean knockOutReached,
                              boolean belowStrike) {
    }

    /**
     * @param cashAmount       cash paid to the client (notional + coupon, or coupon only on conversion)
     * @param deliveryQuantity units of {@code deliverySymbol} delivered on conversion, otherwise null
     */
    public record Outcome(
            OutcomeKind kind,
            List<Observation> observations,
            String worstSymbol,
            BigDecimal worstPerformance,
            LocalDate paymentDate,
            BigDecimal cashAmount,
            String deliverySymbol,
            BigDecimal deliveryQuantity) {
    }

    private static final int AMOUNT_SCALE = 2;
    private static final int QUANTITY_SCALE = 8;
    private static final BigDecimal DAYS_IN_YEAR = BigDecimal.valueOf(365);

    /** Days after an early knock-out observation that the redemption is paid. */
    public static final int EARLY_REDEMPTION_LAG_DAYS = 2;

    private FixingEvaluator() {
    }

    /** Monthly observation dates: monthly anniversaries of the value date, the last one being the maturity date. */
    public static List<LocalDate> observationSchedule(LocalDate valueDate, LocalDate maturity) {
        List<LocalDate> dates = new ArrayList<>();
        for (int m = 1; ; m++) {
            LocalDate d = valueDate.plusMonths(m);
            if (!d.isBefore(maturity)) {
                break;
            }
            dates.add(d);
        }
        dates.add(maturity);
        return dates;
    }

    /** ACT/365 fixed coupon accrued from the value date to {@code end}. */
    public static BigDecimal coupon(BigDecimal notional, BigDecimal rate, LocalDate valueDate, LocalDate end) {
        long days = ChronoUnit.DAYS.between(valueDate, end);
        return notional.multiply(rate)
                .multiply(BigDecimal.valueOf(days))
                .divide(DAYS_IN_YEAR, AMOUNT_SCALE, RoundingMode.HALF_UP);
    }

    public static Outcome evaluate(FcnTerms terms, BigDecimal notional, LocalDate valueDate, LocalDate observationDate,
                                   Map<String, BigDecimal> prices) {
        List<Observation> observations = terms.underlyings().stream()
                .map(u -> observe(u, prices.get(u.symbol())))
                .toList();
        Observation worst = observations.stream()
                .min(Comparator.comparing(Observation::performance))
                .orElseThrow();
        boolean isFinal = observationDate.equals(terms.maturityDate());

        if (!isFinal) {
            boolean allAtOrAboveKo = observations.stream().allMatch(Observation::knockOutReached);
            if (!allAtOrAboveKo) {
                return new Outcome(OutcomeKind.NO_EVENT, observations, worst.symbol(), worst.performance(),
                        null, null, null, null);
            }
            BigDecimal amount = notional.add(coupon(notional, terms.couponRate(), valueDate, observationDate));
            return new Outcome(OutcomeKind.KNOCKED_OUT, observations, worst.symbol(), worst.performance(),
                    observationDate.plusDays(EARLY_REDEMPTION_LAG_DAYS), amount, null, null);
        }

        BigDecimal fullCoupon = coupon(notional, terms.couponRate(), valueDate, terms.maturityDate());
        if (!worst.belowStrike()) {
            return new Outcome(OutcomeKind.MATURED_AT_PAR, observations, worst.symbol(), worst.performance(),
                    terms.maturityDate(), notional.add(fullCoupon), null, null);
        }
        Underlying worstTerms = terms.underlyings().stream()
                .filter(u -> u.symbol().equals(worst.symbol()))
                .findFirst()
                .orElseThrow();
        BigDecimal quantity = notional.divide(worstTerms.strike(), QUANTITY_SCALE, RoundingMode.DOWN);
        return new Outcome(OutcomeKind.MATURED_WITH_CONVERSION, observations, worst.symbol(), worst.performance(),
                terms.maturityDate(), fullCoupon, worst.symbol(), quantity);
    }

    private static Observation observe(Underlying u, BigDecimal price) {
        if (price == null || price.signum() <= 0) {
            throw new IllegalArgumentException("Missing or non-positive price for " + u.symbol());
        }
        BigDecimal performance = price.divide(u.spot(), MathContext.DECIMAL64);
        return new Observation(u.symbol(), price, performance,
                price.compareTo(u.knockOut()) >= 0,
                price.compareTo(u.strike()) < 0);
    }
}
