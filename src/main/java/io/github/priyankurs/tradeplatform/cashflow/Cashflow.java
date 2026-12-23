package io.github.priyankurs.tradeplatform.cashflow;

import java.math.BigDecimal;
import java.time.LocalDate;

public record Cashflow(
        long cashflowId,
        long tradeVersionId,
        Long lifecycleEventId,
        CashflowType cashflowType,
        Leg leg,
        LocalDate dueDate,
        String currency,
        BigDecimal projectedAmount,
        BigDecimal actualAmount,
        boolean conditional,
        CashflowStatus status) {
}
