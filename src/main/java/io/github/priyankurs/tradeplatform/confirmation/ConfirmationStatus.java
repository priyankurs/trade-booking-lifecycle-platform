package io.github.priyankurs.tradeplatform.confirmation;

/**
 * Generation and delivery are separate steps, so "document failed to generate" (stays PENDING) is distinguishable
 * from "document exists but could not be delivered" (stays GENERATED). FAILED after the retry budget is spent.
 */
public enum ConfirmationStatus {
    PENDING,
    GENERATED,
    SENT,
    FAILED
}
