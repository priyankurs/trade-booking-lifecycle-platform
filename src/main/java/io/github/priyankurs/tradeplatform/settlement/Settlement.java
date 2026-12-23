package io.github.priyankurs.tradeplatform.settlement;

import io.github.priyankurs.tradeplatform.cashflow.Leg;

import java.math.BigDecimal;
import java.time.LocalDate;

public record Settlement(
        long settlementId,
        long cashflowId,
        long tradeVersionId,
        LocalDate settlementDate,
        BigDecimal amount,
        String currency,
        Leg direction,
        String settlementType,
        String counterpartyAccountRef,
        SettlementStatus status,
        String failureReason) {
}
