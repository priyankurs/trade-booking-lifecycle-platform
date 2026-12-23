package io.github.priyankurs.tradeplatform.messaging;

import io.github.priyankurs.tradeplatform.ops.OperationalExceptionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.Optional;

/**
 * Delivers one event to every interested consumer.
 *
 * <p>Each delivery runs in its own transaction that first records (consumer, eventId) in {@code processed_event}.
 * A redelivered event finds the row and is skipped, so at-least-once transport becomes effectively-once processing.
 * If the handler throws, the transaction rolls back (marker included) and the delivery is retried; after
 * {@code maxAttempts} the event is parked as an operational exception for an operator to repair and replay.
 */
@Component
public class EventDispatcher {

    private static final Logger log = LoggerFactory.getLogger(EventDispatcher.class);

    private final List<EventHandler> handlers;
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final OperationalExceptionRepository exceptions;
    private final Clock clock;
    private final int maxAttempts;

    public EventDispatcher(List<EventHandler> handlers,
                           JdbcClient jdbc,
                           PlatformTransactionManager txManager,
                           OperationalExceptionRepository exceptions,
                           Clock clock,
                           @Value("${platform.messaging.max-attempts:3}") int maxAttempts) {
        this.handlers = handlers;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.exceptions = exceptions;
        this.clock = clock;
        this.maxAttempts = maxAttempts;
    }

    public void dispatch(PlatformEvent event) {
        for (EventHandler handler : handlers) {
            if (handler.supports(event)) {
                deliver(handler, event);
            }
        }
    }

    /** Replays a parked event to one consumer (operator retry). Returns true if it succeeded this time. */
    public boolean redeliver(String consumerName, PlatformEvent event) {
        Optional<EventHandler> handler = handlers.stream()
                .filter(h -> h.consumerName().equals(consumerName))
                .findFirst();
        return handler.map(h -> deliver(h, event)).orElse(false);
    }

    private boolean deliver(EventHandler handler, PlatformEvent event) {
        RuntimeException last = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                tx.executeWithoutResult(status -> {
                    if (markProcessed(handler.consumerName(), event)) {
                        handler.handle(event);
                    } else {
                        log.debug("{} already processed {}, skipping", handler.consumerName(), event.eventId());
                    }
                });
                return true;
            } catch (RuntimeException e) {
                last = e;
                log.warn("{} failed on {} {} (attempt {}/{}): {}", handler.consumerName(), event.eventType(),
                        event.eventId(), attempt, maxAttempts, e.getMessage());
            }
        }
        exceptions.recordEventFailure(handler.consumerName(), event, last, maxAttempts);
        return false;
    }

    private boolean markProcessed(String consumer, PlatformEvent event) {
        return jdbc.sql("""
                        INSERT INTO processed_event (consumer, event_id, processed_at)
                        VALUES (:consumer, :eventId, :at)
                        ON CONFLICT DO NOTHING
                        """)
                .param("consumer", consumer)
                .param("eventId", event.eventId())
                .param("at", Timestamp.from(clock.instant()))
                .update() == 1;
    }
}
