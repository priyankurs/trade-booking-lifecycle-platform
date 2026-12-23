package io.github.priyankurs.tradeplatform.ops;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.priyankurs.tradeplatform.messaging.PlatformEvent;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Exceptions that need a human: events that kept failing (the dead-letter queue), settlement breaks, and
 * confirmations that could not be delivered. Searchable by category, trade and status.
 */
@Repository
public class OperationalExceptionRepository {

    public enum Category { EVENT_PROCESSING_FAILED, SETTLEMENT_BREAK, CONFIRMATION_FAILED }

    public record OperationalException(
            long exceptionId,
            Category category,
            String consumer,
            Long tradeId,
            String reference,
            String detail,
            String eventPayload,
            int attempts,
            String status,
            Instant createdAt) {
    }

    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final Clock clock;

    public OperationalExceptionRepository(JdbcClient jdbc, ObjectMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
    }

    public void recordEventFailure(String consumer, PlatformEvent event, Exception cause, int attempts) {
        String payload;
        try {
            payload = json.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            payload = null;
        }
        jdbc.sql("""
                        INSERT INTO operational_exception (category, consumer, trade_id, reference, detail,
                            event_payload, attempts, status, created_at)
                        VALUES ('EVENT_PROCESSING_FAILED', :consumer, :tradeId, :reference, :detail,
                            CAST(:payload AS jsonb), :attempts, 'OPEN', :now)
                        """)
                .param("consumer", consumer)
                .param("tradeId", event.tradeId())
                .param("reference", event.eventType() + " " + event.eventId())
                .param("detail", cause == null ? "unknown error" : String.valueOf(cause.getMessage()))
                .param("payload", payload)
                .param("attempts", attempts)
                .param("now", Timestamp.from(clock.instant()))
                .update();
    }

    public void record(Category category, long tradeId, String reference, String detail) {
        jdbc.sql("""
                        INSERT INTO operational_exception (category, trade_id, reference, detail, attempts, status,
                            created_at)
                        VALUES (:category, :tradeId, :reference, :detail, 0, 'OPEN', :now)
                        """)
                .param("category", category.name())
                .param("tradeId", tradeId)
                .param("reference", reference)
                .param("detail", detail)
                .param("now", Timestamp.from(clock.instant()))
                .update();
    }

    public List<OperationalException> findOpen(Category category, Long tradeId) {
        return jdbc.sql("""
                        SELECT exception_id, category, consumer, trade_id, reference, detail,
                               event_payload::text AS event_payload, attempts, status, created_at
                        FROM operational_exception
                        WHERE status = 'OPEN'
                          AND (CAST(:category AS text) IS NULL OR category = :category)
                          AND (CAST(:tradeId AS bigint) IS NULL OR trade_id = :tradeId)
                        ORDER BY exception_id
                        """)
                .param("category", category == null ? null : category.name())
                .param("tradeId", tradeId)
                .query((rs, n) -> new OperationalException(
                            rs.getLong("exception_id"),
                            Category.valueOf(rs.getString("category")),
                            rs.getString("consumer"),
                            rs.getObject("trade_id", Long.class),
                            rs.getString("reference"),
                            rs.getString("detail"),
                            rs.getString("event_payload"),
                            rs.getInt("attempts"),
                            rs.getString("status"),
                            rs.getTimestamp("created_at").toInstant()))
                .list();
    }

    public Optional<OperationalException> find(long exceptionId) {
        return findOpen(null, null).stream().filter(e -> e.exceptionId() == exceptionId).findFirst();
    }

    public void resolve(long exceptionId) {
        jdbc.sql("UPDATE operational_exception SET status = 'RESOLVED', resolved_at = :now WHERE exception_id = :id")
                .param("now", Timestamp.from(clock.instant()))
                .param("id", exceptionId)
                .update();
    }

    public void incrementAttempts(long exceptionId) {
        jdbc.sql("UPDATE operational_exception SET attempts = attempts + 1 WHERE exception_id = :id")
                .param("id", exceptionId)
                .update();
    }
}
