package io.github.priyankurs.tradeplatform.messaging;

/** Kafka topics. Both are keyed by trade id so all events for one trade stay ordered on one partition. */
public final class Topics {

    public static final String TRADE_EVENTS = "trade-events";
    public static final String CASHFLOW_EVENTS = "cashflow-events";

    private Topics() {
    }
}
