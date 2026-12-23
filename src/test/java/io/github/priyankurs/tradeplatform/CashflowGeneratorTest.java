package io.github.priyankurs.tradeplatform;

import io.github.priyankurs.tradeplatform.cashflow.CashflowGenerator;
import io.github.priyankurs.tradeplatform.cashflow.CashflowGenerator.NewCashflow;
import io.github.priyankurs.tradeplatform.cashflow.CashflowType;
import io.github.priyankurs.tradeplatform.cashflow.Leg;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CashflowGeneratorTest {

    @Test
    void bondScheduleIsFullyDeterministic() {
        List<NewCashflow> flows = CashflowGenerator.generate(TestTrades.bondVersion());

        NewCashflow purchase = flows.getFirst();
        assertThat(purchase.type()).isEqualTo(CashflowType.PURCHASE_SETTLEMENT);
        assertThat(purchase.leg()).isEqualTo(Leg.PAY);
        assertThat(purchase.dueDate()).isEqualTo(LocalDate.of(2026, 4, 5));
        assertThat(purchase.projectedAmount()).isEqualByComparingTo("499149.63");

        List<NewCashflow> coupons = flows.stream().filter(f -> f.type() == CashflowType.COUPON).toList();
        // semi-annual 5 Aug / 5 Feb from the first date after settlement to maturity
        assertThat(coupons).hasSize(22);
        assertThat(coupons.getFirst().dueDate()).isEqualTo(LocalDate.of(2026, 8, 5));
        assertThat(coupons.getLast().dueDate()).isEqualTo(LocalDate.of(2037, 2, 5));
        assertThat(coupons).allSatisfy(c -> {
            assertThat(c.projectedAmount()).isEqualByComparingTo("12982.50");
            assertThat(c.leg()).isEqualTo(Leg.RECEIVE);
        });

        NewCashflow redemption = flows.getLast();
        assertThat(redemption.type()).isEqualTo(CashflowType.REDEMPTION);
        assertThat(redemption.projectedAmount()).isEqualByComparingTo("500000");
        assertThat(flows).noneMatch(NewCashflow::conditional);
    }

    @Test
    void fcnHasDeterministicPurchaseAndConditionalPayoutPlaceholder() {
        List<NewCashflow> flows = CashflowGenerator.generate(TestTrades.fcnVersion());

        assertThat(flows).hasSize(2);
        assertThat(flows.get(0).type()).isEqualTo(CashflowType.PURCHASE_SETTLEMENT);
        assertThat(flows.get(0).projectedAmount()).isEqualByComparingTo("200000");
        assertThat(flows.get(0).conditional()).isFalse();

        NewCashflow payout = flows.get(1);
        assertThat(payout.type()).isEqualTo(CashflowType.MATURITY_PAYOUT);
        assertThat(payout.conditional()).isTrue();
        assertThat(payout.dueDate()).isEqualTo(TestTrades.FCN_MATURITY);
        // par case: 200,000 + 200,000 x 15% x 183/365
        assertThat(payout.projectedAmount()).isEqualByComparingTo(new BigDecimal("215041.10"));
        assertThat(payout.currency()).isEqualTo("USDT");
    }

    @Test
    void couponDatesRollBackFromMaturity() {
        assertThat(CashflowGenerator.couponDates(LocalDate.of(2026, 1, 10), LocalDate.of(2027, 1, 15), 4))
                .containsExactly(LocalDate.of(2026, 1, 15), LocalDate.of(2026, 4, 15), LocalDate.of(2026, 7, 15),
                        LocalDate.of(2026, 10, 15), LocalDate.of(2027, 1, 15));
    }
}
