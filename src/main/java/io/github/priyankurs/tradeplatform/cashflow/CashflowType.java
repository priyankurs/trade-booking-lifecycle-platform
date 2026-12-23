package io.github.priyankurs.tradeplatform.cashflow;

public enum CashflowType {
    /** Consideration exchanged at the start: the bond's all-in price, or the FCN notional the client invests. */
    PURCHASE_SETTLEMENT,
    COUPON,
    REDEMPTION,
    /** FCN payout at maturity; conditional until the final fixing resolves it. */
    MATURITY_PAYOUT,
    /** FCN redemption after a knock-out. */
    EARLY_REDEMPTION,
    /** Delivery of the worst-performing underlying when an FCN converts at maturity. */
    PHYSICAL_DELIVERY
}
