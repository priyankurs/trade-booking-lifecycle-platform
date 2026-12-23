package io.github.priyankurs.tradeplatform.lifecycle;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** The append-only lifecycle event log: one row per booking, amendment, cancellation or fixing attempt. */
@Repository
public class LifecycleEventRepository {

    public enum Outcome { APPLIED, REJECTED }

    public record LifecycleEvent(
            long lifecycleEventId,
            long tradeId,
            LifecycleEventType eventType,
            Outcome status,
            Long previousVersionId,
            Long resultingVersionId,
            String correlationId,
            JsonNode payload,
            String createdBy,
            Instant createdAt) {
    }

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public LifecycleEventRepository(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public long insert(long tradeId, LifecycleEventType type, Outcome status, Long previousVersionId,
                       Long resultingVersionId, String correlationId, Object payload, String createdBy, Instant now) {
        return jdbc.sql("""
                        INSERT INTO lifecycle_event (trade_id, event_type, status, previous_version_id,
                            resulting_version_id, correlation_id, payload, created_by, created_at)
                        VALUES (:tradeId, :type, :status, :previous, :resulting, :correlationId,
                            CAST(:payload AS jsonb), :createdBy, :now)
                        RETURNING lifecycle_event_id
                        """)
                .param("tradeId", tradeId)
                .param("type", type.name())
                .param("status", status.name())
                .param("previous", previousVersionId)
                .param("resulting", resultingVersionId)
                .param("correlationId", correlationId)
                .param("payload", toJson(payload))
                .param("createdBy", createdBy)
                .param("now", Timestamp.from(now))
                .query(Long.class)
                .single();
    }

    public Optional<LifecycleEvent> findByCorrelationId(String correlationId) {
        return jdbc.sql("SELECT *, payload::text AS payload_text FROM lifecycle_event WHERE correlation_id = :c")
                .param("c", correlationId)
                .query(this::map)
                .optional();
    }

    public Optional<LifecycleEvent> find(long lifecycleEventId) {
        return jdbc.sql("SELECT *, payload::text AS payload_text FROM lifecycle_event WHERE lifecycle_event_id = :id")
                .param("id", lifecycleEventId)
                .query(this::map)
                .optional();
    }

    public List<LifecycleEvent> findForTrade(long tradeId) {
        return jdbc.sql("""
                        SELECT *, payload::text AS payload_text FROM lifecycle_event
                        WHERE trade_id = :tradeId ORDER BY lifecycle_event_id
                        """)
                .param("tradeId", tradeId)
                .query(this::map)
                .list();
    }

    private LifecycleEvent map(ResultSet rs, int rowNum) throws SQLException {
        try {
            return new LifecycleEvent(
                    rs.getLong("lifecycle_event_id"),
                    rs.getLong("trade_id"),
                    LifecycleEventType.valueOf(rs.getString("event_type")),
                    Outcome.valueOf(rs.getString("status")),
                    rs.getObject("previous_version_id", Long.class),
                    rs.getObject("resulting_version_id", Long.class),
                    rs.getString("correlation_id"),
                    json.readTree(rs.getString("payload_text")),
                    rs.getString("created_by"),
                    rs.getTimestamp("created_at").toInstant());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Corrupt lifecycle event payload", e);
        }
    }

    private String toJson(Object payload) {
        try {
            return json.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialise lifecycle payload", e);
        }
    }
}
