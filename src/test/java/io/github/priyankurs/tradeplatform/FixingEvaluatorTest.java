package io.github.priyankurs.tradeplatform;

import io.github.priyankurs.tradeplatform.lifecycle.FixingEvaluator;
import io.github.priyankurs.tradeplatform.lifecycle.FixingEvaluator.Outcome;
import io.github.priyankurs.tradeplatform.lifecycle.FixingEvaluator.OutcomeKind;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

import static io.github.priyankurs.tradeplatform.TestTrades.FCN_MATURITY;
import static io.github.priyankurs.tradeplatform.TestTrades.FCN_VALUE_DATE;
import static io.github.priyankurs.tradeplatform.TestTrades.fcnTerms;
import static org.assertj.core.api.Assertions.assertThat;

class FixingEvaluatorTest {

    private static final BigDecimal NOTIONAL = new BigDecimal("200000");

    private static Outcome fix(LocalDate date, String btc, String eth) {
        return FixingEvaluator.evaluate(fcnTerms(), NOTIONAL, FCN_VALUE_DATE, date,
                Map.of("BTC", new BigDecimal(btc), "ETH", new BigDecimal(eth)));
    }

    @Test
    void monthlyScheduleEndsOnMaturity() {
        assertThat(FixingEvaluator.observationSchedule(FCN_VALUE_DATE, FCN_MATURITY)).containsExactly(
                LocalDate.of(2026, 5, 12), LocalDate.of(2026, 6, 12), LocalDate.of(2026, 7, 12),
                LocalDate.of(2026, 8, 12), LocalDate.of(2026, 9, 12), FCN_MATURITY);
    }

    @Test
    void oneNameAboveKnockOutIsNotEnoughForAWorstOf() {
        Outcome o = fix(LocalDate.of(2026, 8, 12), "86000", "2400");
        assertThat(o.kind()).isEqualTo(OutcomeKind.NO_EVENT);
        assertThat(o.worstSymbol()).isEqualTo("ETH");
    }

    @Test
    void knocksOutWhenEveryNameIsAtOrAboveItsLevel() {
        Outcome o = fix(LocalDate.of(2026, 8, 12), "85000", "2600");
        assertThat(o.kind()).isEqualTo(OutcomeKind.KNOCKED_OUT);
        // 122 days of coupon: 200,000 x 15% x 122/365 = 10,027.40
        assertThat(o.cashAmount()).isEqualByComparingTo("210027.40");
        assertThat(o.paymentDate()).isEqualTo(LocalDate.of(2026, 8, 14));
    }

    @Test
    void finalFixingAboveStrikeRedeemsAtParPlusCoupon() {
        Outcome o = fix(FCN_MATURITY, "60000", "1800");
        assertThat(o.kind()).isEqualTo(OutcomeKind.MATURED_AT_PAR);
        assertThat(o.cashAmount()).isEqualByComparingTo("215041.10");
        assertThat(o.deliveryQuantity()).isNull();
    }

    @Test
    void finalFixingBelowStrikeConvertsIntoTheWorstPerformer() {
        Outcome o = fix(FCN_MATURITY, "70000", "1400");
        assertThat(o.kind()).isEqualTo(OutcomeKind.MATURED_WITH_CONVERSION);
        assertThat(o.deliverySymbol()).isEqualTo("ETH");
        // notional / strike = 200,000 / 1,500
        assertThat(o.deliveryQuantity()).isEqualByComparingTo("133.33333333");
        assertThat(o.cashAmount()).isEqualByComparingTo("15041.10");
    }

    @Test
    void worstPerformerIsJudgedRelativeToInitialSpotNotByPrice() {
        // BTC down 29.6% and below its strike; ETH down 27.3% and above its strike
        Outcome o = fix(FCN_MATURITY, "50000", "1600");
        assertThat(o.worstSymbol()).isEqualTo("BTC");
        assertThat(o.kind()).isEqualTo(OutcomeKind.MATURED_WITH_CONVERSION);
        assertThat(o.deliveryQuantity()).isEqualByComparingTo("3.63636363");
    }
}
