package io.github.priyankurs.tradeplatform.confirmation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.priyankurs.tradeplatform.messaging.EventHandler;
import io.github.priyankurs.tradeplatform.messaging.PlatformEvent;
import io.github.priyankurs.tradeplatform.messaging.PlatformEvent.EventType;
import io.github.priyankurs.tradeplatform.ops.OperationalExceptionRepository;
import io.github.priyankurs.tradeplatform.ops.OperationalExceptionRepository.Category;
import io.github.priyankurs.tradeplatform.trade.TradeRepository;
import io.github.priyankurs.tradeplatform.trade.TradeVersion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Client confirmation consumer. On TRADE_BOOKED (and TRADE_AMENDED, for the new version) it creates one
 * confirmation per trade version, generates the document and hands it to the delivery channel.
 *
 * <p>Generation and delivery failures do not fail the event: the confirmation keeps its state (PENDING or
 * GENERATED), the error and retry count are recorded, and {@link #retryOutstanding()} picks it up later. When the
 * retry budget is spent it becomes FAILED and is raised to operations.
 */
@Service
public class ConfirmationService implements EventHandler {

    public record Confirmation(
            long confirmationId,
            long tradeVersionId,
            ConfirmationStatus status,
            JsonNode document,
            String documentRef,
            int retryCount,
            String lastError,
            Instant generatedAt,
            Instant sentAt) {
    }

    private static final Logger log = LoggerFactory.getLogger(ConfirmationService.class);

    private final JdbcClient jdbc;
    private final TradeRepository trades;
    private final ConfirmationRenderer renderer;
    private final ConfirmationDelivery delivery;
    private final OperationalExceptionRepository exceptions;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final int maxRetries;

    public ConfirmationService(JdbcClient jdbc, TradeRepository trades, ConfirmationRenderer renderer,
                               ConfirmationDelivery delivery, OperationalExceptionRepository exceptions,
                               ObjectMapper json, PlatformTransactionManager txManager, Clock clock,
                               @Value("${platform.confirmation.max-retries:5}") int maxRetries) {
        this.jdbc = jdbc;
        this.trades = trades;
        this.renderer = renderer;
        this.delivery = delivery;
        this.exceptions = exceptions;
        this.json = json;
        this.tx = new TransactionTemplate(txManager);
        this.clock = clock;
        this.maxRetries = maxRetries;
    }

    @Override
    public String consumerName() {
        return "confirmation-service";
    }

    @Override
    public boolean supports(PlatformEvent event) {
        return event.eventType() == EventType.TRADE_BOOKED || event.eventType() == EventType.TRADE_AMENDED;
    }

    @Override
    public void handle(PlatformEvent event) {
        jdbc.sql("""
                        INSERT INTO confirmation (trade_version_id, status, created_at, updated_at)
                        VALUES (:versionId, 'PENDING', :now, :now)
                        ON CONFLICT (trade_version_id) DO NOTHING
                        """)
                .param("versionId", event.tradeVersionId())
                .param("now", Timestamp.from(clock.instant()))
                .update();
        findByVersion(event.tradeVersionId()).ifPresent(c -> process(c, event.lifecycleEventId()));
    }

    /** Retries confirmations that failed to generate or deliver. Scheduled, and exposed through the ops API. */
    @Scheduled(fixedDelayString = "${platform.confirmation.retry-interval-ms:60000}")
    public int retryOutstanding() {
        List<Confirmation> outstanding = jdbc.sql("""
                        SELECT * FROM confirmation
                        WHERE status IN ('PENDING', 'GENERATED') AND retry_count > 0
                        ORDER BY confirmation_id
                        """)
                .query(this::map)
                .list();
        for (Confirmation c : outstanding) {
            tx.executeWithoutResult(status -> process(c, null));
        }
        return outstanding.size();
    }

    public Optional<Confirmation> findByVersion(long versionId) {
        return jdbc.sql("SELECT * FROM confirmation WHERE trade_version_id = :id")
                .param("id", versionId)
                .query(this::map)
                .optional();
    }

    public List<Confirmation> forTrade(long tradeId) {
        return jdbc.sql("""
                        SELECT c.* FROM confirmation c JOIN trade_version v ON v.trade_version_id = c.trade_version_id
                        WHERE v.trade_id = :tradeId ORDER BY c.trade_version_id
                        """)
                .param("tradeId", tradeId)
                .query(this::map)
                .list();
    }

    private void process(Confirmation c, Long lifecycleEventId) {
        TradeVersion version = trades.findVersion(c.tradeVersionId()).orElseThrow();
        JsonNode document = c.document();
        Instant now = clock.instant();

        if (c.status() == ConfirmationStatus.PENDING) {
            try {
                document = renderer.render(version, lifecycleEventId);
            } catch (RuntimeException e) {
                recordFailure(c, version, "generation failed: " + e.getMessage(), now);
                return;
            }
            jdbc.sql("""
                            UPDATE confirmation SET status = 'GENERATED', document = CAST(:doc AS jsonb),
                                generated_at = :now, updated_at = :now
                            WHERE confirmation_id = :id
                            """)
                    .param("doc", toJson(document))
                    .param("now", Timestamp.from(now))
                    .param("id", c.confirmationId())
                    .update();
        } else if (c.status() != ConfirmationStatus.GENERATED) {
            return;
        }

        try {
            String ref = delivery.deliver(c.confirmationId(), version.counterparty(), document);
            jdbc.sql("""
                            UPDATE confirmation SET status = 'SENT', document_ref = :ref, sent_at = :now,
                                last_error = NULL, updated_at = :now
                            WHERE confirmation_id = :id
                            """)
                    .param("ref", ref)
                    .param("now", Timestamp.from(now))
                    .param("id", c.confirmationId())
                    .update();
        } catch (RuntimeException e) {
            recordFailure(c, version, "delivery failed: " + e.getMessage(), now);
        }
    }

    private void recordFailure(Confirmation c, TradeVersion version, String error, Instant now) {
        int attempts = c.retryCount() + 1;
        log.warn("Confirmation {} for trade {} v{}: {} (attempt {})", c.confirmationId(), version.tradeId(),
                version.versionNumber(), error, attempts);
        boolean exhausted = attempts >= maxRetries;
        jdbc.sql("""
                        UPDATE confirmation SET retry_count = :attempts, last_error = :error, updated_at = :now,
                            status = CASE WHEN :exhausted THEN 'FAILED' ELSE status END
                        WHERE confirmation_id = :id
                        """)
                .param("attempts", attempts)
                .param("error", error)
                .param("now", Timestamp.from(now))
                .param("exhausted", exhausted)
                .param("id", c.confirmationId())
                .update();
        if (exhausted) {
            exceptions.record(Category.CONFIRMATION_FAILED, version.tradeId(), "confirmation " + c.confirmationId(),
                    error + " after " + attempts + " attempts");
        }
    }

    private Confirmation map(ResultSet rs, int rowNum) throws SQLException {
        try {
            String doc = rs.getString("document");
            Timestamp generated = rs.getTimestamp("generated_at");
            Timestamp sent = rs.getTimestamp("sent_at");
            return new Confirmation(
                    rs.getLong("confirmation_id"),
                    rs.getLong("trade_version_id"),
                    ConfirmationStatus.valueOf(rs.getString("status")),
                    doc == null ? null : json.readTree(doc),
                    rs.getString("document_ref"),
                    rs.getInt("retry_count"),
                    rs.getString("last_error"),
                    generated == null ? null : generated.toInstant(),
                    sent == null ? null : sent.toInstant());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Corrupt confirmation document", e);
        }
    }

    private String toJson(JsonNode node) {
        try {
            return json.writeValueAsString(node);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
