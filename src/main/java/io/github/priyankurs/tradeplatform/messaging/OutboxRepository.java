package io.github.priyankurs.tradeplatform.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

/**
 * Transactional outbox. Callers write events in the same transaction as the state change, so an event exists if and
 * only if the change committed. {@link OutboxRelay} publishes them afterwards.
 */
@Repository
public class OutboxRepository {

    public record PendingEvent(long outboxId, PlatformEvent event) {
    }

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public OutboxRepository(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public void append(PlatformEvent event) {
        jdbc.sql("""
                        INSERT INTO outbox_event (event_id, topic, event_type, aggregate_key, payload, created_at)
                        VALUES (:eventId, :topic, :eventType, :key, CAST(:payload AS jsonb), :createdAt)
                        """)
                .param("eventId", event.eventId())
                .param("topic", event.eventType().topic())
                .param("eventType", event.eventType().name())
                .param("key", Long.toString(event.tradeId()))
                .param("payload", toJson(event))
                .param("createdAt", Timestamp.from(event.occurredAt()))
                .update();
    }

    /**
     * Claims a batch of unpublished events. SKIP LOCKED lets several relay instances run side by side without
     * publishing the same row twice. Must run inside a transaction.
     */
    public List<PendingEvent> claimBatch(int limit) {
        return jdbc.sql("""
                        SELECT outbox_id, payload::text AS payload FROM outbox_event
                        WHERE published_at IS NULL
                        ORDER BY outbox_id
                        LIMIT :limit
                        FOR UPDATE SKIP LOCKED
                        """)
                .param("limit", limit)
                .query((rs, n) -> new PendingEvent(rs.getLong("outbox_id"), fromJson(rs.getString("payload"))))
                .list();
    }

    public void markPublished(long outboxId, Instant at) {
        jdbc.sql("UPDATE outbox_event SET published_at = :at WHERE outbox_id = :id")
                .param("at", Timestamp.from(at))
                .param("id", outboxId)
                .update();
    }

    public long countUnpublished() {
        return jdbc.sql("SELECT COUNT(*) FROM outbox_event WHERE published_at IS NULL").query(Long.class).single();
    }

    String toJson(PlatformEvent event) {
        try {
            return json.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialise " + event, e);
        }
    }

    PlatformEvent fromJson(String payload) {
        try {
            return json.readValue(payload, PlatformEvent.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot deserialise outbox payload " + payload, e);
        }
    }
}
