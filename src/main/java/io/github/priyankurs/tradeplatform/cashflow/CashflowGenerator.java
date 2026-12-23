package io.github.priyankurs.tradeplatform.cashflow;

import io.github.priyankurs.tradeplatform.lifecycle.FixingEvaluator;
import io.github.priyankurs.tradeplatform.trade.BondTerms;
import io.github.priyankurs.tradeplatform.trade.Direction;
import io.github.priyankurs.tradeplatform.trade.FcnTerms;
import io.github.priyankurs.tradeplatform.trade.TradeVersion;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Builds the initial cashflow set for a trade version. Pure: no I/O.
 *
 * <ul>
 *   <li><b>Bond</b>: fully deterministic. Purchase consideration on the settlement date, then every coupon after
 *       settlement and the redemption at maturity, all PROJECTED with known amounts.</li>
 *   <li><b>FCN</b>: the notional the client invests on the value date is deterministic; the maturity payout is a
 *       conditional placeholder carrying the par-case amount as an indication until a fixing resolves it.</li>
 * </ul>
 *
 * Simplification: dates are not adjusted for business days; a production version would roll them on the
 * relevant calendars.
 */
public final class CashflowGenerator {

    public record NewCashflow(CashflowType type, Leg leg, LocalDate dueDate, String currency, BigDecimal projectedAmount,
                              boolean conditional) {
    }

    private CashflowGenerator() {
    }

    public static List<NewCashflow> generate(TradeVersion version) {
        if (version.terms() instanceof BondTerms bond) {
            return bond(version, bond);
        }
        return fcn(version, version.fcn());
    }

    static List<NewCashflow> bond(TradeVersion v, BondTerms bond) {
        List<NewCashflow> flows = new ArrayList<>();
        if (v.direction() == Direction.SELL) {
            // The client sells the bond: it receives the consideration and no longer holds the coupons.
            flows.add(new NewCashflow(CashflowType.PURCHASE_SETTLEMENT, Leg.RECEIVE, bond.settlementDate(),
                    v.currency(), bond.consideration(), false));
            return flows;
        }
        flows.add(new NewCashflow(CashflowType.PURCHASE_SETTLEMENT, Leg.PAY, bond.settlementDate(), v.currency(),
                bond.consideration(), false));
        BigDecimal coupon = v.notional().multiply(bond.couponRate())
                .divide(BigDecimal.valueOf(bond.couponFrequency()), 2, RoundingMode.HALF_UP);
        for (LocalDate date : couponDates(bond.settlementDate(), bond.bondMaturity(), bond.couponFrequency())) {
            flows.add(new NewCashflow(CashflowType.COUPON, Leg.RECEIVE, date, v.currency(), coupon, false));
        }
        flows.add(new NewCashflow(CashflowType.REDEMPTION, Leg.RECEIVE, bond.bondMaturity(), v.currency(),
                v.notional(), false));
        return flows;
    }

    /** Coupon dates strictly after settlement, rolled back from maturity in steps of 12 / frequency months. */
    public static List<LocalDate> couponDates(LocalDate settlement, LocalDate maturity, int frequency) {
        int stepMonths = 12 / frequency;
        List<LocalDate> dates = new ArrayList<>();
        for (int i = 0; ; i++) {
            LocalDate d = maturity.minusMonths((long) i * stepMonths);
            if (!d.isAfter(settlement)) {
                break;
            }
            dates.add(d);
        }
        dates.sort(Comparator.naturalOrder());
        return dates;
    }

    static List<NewCashflow> fcn(TradeVersion v, FcnTerms fcn) {
        BigDecimal indicativePayout = v.notional()
                .add(FixingEvaluator.coupon(v.notional(), fcn.couponRate(), v.valueDate(), fcn.maturityDate()));
        return List.of(
                new NewCashflow(CashflowType.PURCHASE_SETTLEMENT, Leg.PAY, v.valueDate(), fcn.settlementCurrency(),
                        v.notional(), false),
                new NewCashflow(CashflowType.MATURITY_PAYOUT, Leg.RECEIVE, fcn.maturityDate(),
                        fcn.settlementCurrency(), indicativePayout, true));
    }
}
