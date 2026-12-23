package io.github.priyankurs.tradeplatform;

import org.junit.jupiter.api.Test;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Same flow as production: the scheduled relay publishes the outbox to Kafka, and the listener feeds the consumers.
 * Needs a broker on localhost:9092 (docker compose locally, a service container in CI).
 *
 * <p>The context is closed afterwards so its scheduled relay cannot pick up outbox rows written by other tests.
 */
@DirtiesContext
@TestPropertySource(properties = {
        "platform.event-bus=kafka",
        "platform.scheduling.enabled=true",
        "platform.outbox.poll-interval-ms=100",
        "platform.kafka.group-id=trade-platform-it-${random.uuid}"
})
class KafkaEventBusIT extends IntegrationTestBase {

    @Test
    void bookingFlowsThroughKafkaToCashflowsAndConfirmation() throws Exception {
        long tradeId = body(book(TestTrades.bondJson())).path("tradeId").asLong();

        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            assertThat(count("SELECT COUNT(*) FROM outbox_event WHERE published_at IS NULL")).isZero();
            assertThat(history(tradeId).path("cashflows")).hasSize(24);
            assertThat(history(tradeId).path("confirmations").path(0).path("status").asText()).isEqualTo("SENT");
        });

        postJson("/ops/jobs/actualise-cashflows?asOf=2026-04-03", "", null);

        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(history(tradeId).path("settlements")).hasSize(1));
    }
}
