package io.github.priyankurs.tradeplatform.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.List;

/**
 * Polls the outbox and publishes committed events in order. A row is marked published only after the bus has
 * accepted it, so a crash between publish and mark causes a duplicate publish, never a lost one; consumers
 * de-duplicate.
 */
@Component
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final int BATCH_SIZE = 100;

    private final OutboxRepository outbox;
    private final EventBus bus;
    private final TransactionTemplate tx;
    private final Clock clock;

    public OutboxRelay(OutboxRepository outbox, EventBus bus, PlatformTransactionManager txManager, Clock clock) {
        this.outbox = outbox;
        this.bus = bus;
        this.tx = new TransactionTemplate(txManager);
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${platform.outbox.poll-interval-ms:250}")
    public void poll() {
        try {
            publishBatch();
        } catch (RuntimeException e) {
            log.error("Outbox relay batch failed, will retry on next poll", e);
        }
    }

    /** Publishes one batch; returns how many events were published. */
    public int publishBatch() {
        Integer published = tx.execute(status -> {
            List<OutboxRepository.PendingEvent> batch = outbox.claimBatch(BATCH_SIZE);
            for (OutboxRepository.PendingEvent pending : batch) {
                bus.publish(pending.event());
                outbox.markPublished(pending.outboxId(), clock.instant());
            }
            return batch.size();
        });
        return published == null ? 0 : published;
    }

    /**
     * Publishes until the outbox is empty, including events written by consumers while handling earlier events
     * (e.g. a cashflow becoming ACTUAL). Used by the in-process bus in tests and local demos.
     */
    public int drain() {
        int total = 0;
        int published;
        do {
            published = publishBatch();
            total += published;
        } while (published > 0);
        return total;
    }
}
