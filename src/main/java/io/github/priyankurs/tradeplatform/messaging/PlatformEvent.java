package io.github.priyankurs.tradeplatform.messaging;

import java.time.Instant;
import java.util.UUID;

/**
 * Envelope for everything published through the outbox. One flat shape keeps consumers simple; each consumer reads
 * the rows it needs from the database by id rather than trusting a fat payload.
 */
public record PlatformEvent(
        UUID eventId,
        EventType eventType,
        long tradeId,
        Long tradeVersionId,
        Long previousVersionId,
        Long lifecycleEventId,
        Long cashflowId,
        Instant occurredAt) {

    public enum EventType {
        TRADE_BOOKED(Topics.TRADE_EVENTS),
        TRADE_AMENDED(Topics.TRADE_EVENTS),
        TRADE_CANCELLED(Topics.TRADE_EVENTS),
        FIXING_APPLIED(Topics.TRADE_EVENTS),
        CASHFLOW_ACTUALISED(Topics.CASHFLOW_EVENTS),
        CASHFLOW_CANCELLED(Topics.CASHFLOW_EVENTS);

        private final String topic;

        EventType(String topic) {
            this.topic = topic;
        }

        public String topic() {
            return topic;
        }
    }

    public static PlatformEvent trade(EventType type, long tradeId, long versionId, Long previousVersionId,
                                      long lifecycleEventId, Instant at) {
        return new PlatformEvent(UUID.randomUUID(), type, tradeId, versionId, previousVersionId, lifecycleEventId,
                null, at);
    }

    public static PlatformEvent cashflow(EventType type, long tradeId, long versionId, long cashflowId, Instant at) {
        return new PlatformEvent(UUID.randomUUID(), type, tradeId, versionId, null, null, cashflowId, at);
    }
}
