package io.github.priyankurs.tradeplatform.messaging;

/** Where the outbox relay sends events: Kafka in production, in-process for local runs and most tests. */
public interface EventBus {

    /** Must not return until the event is durably handed over (Kafka ack) or fully dispatched (in-process). */
    void publish(PlatformEvent event);
}
