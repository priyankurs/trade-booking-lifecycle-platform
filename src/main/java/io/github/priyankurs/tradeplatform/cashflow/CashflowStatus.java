package io.github.priyankurs.tradeplatform.cashflow;

/**
 * PROJECTED: expected but not yet due (bond coupons) or not yet resolved (FCN payout, see {@code isConditional}).
 * ACTUAL: amount fixed and due soon; only ACTUAL cashflows generate settlements. CANCELLED: will not happen.
 */
public enum CashflowStatus {
    PROJECTED,
    ACTUAL,
    CANCELLED
}
