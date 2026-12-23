package io.github.priyankurs.tradeplatform;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.priyankurs.tradeplatform.confirmation.ConfirmationDelivery;
import io.github.priyankurs.tradeplatform.confirmation.LoggingConfirmationDelivery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/** Operational breaks: settlement generation that keeps failing, and a confirmation channel that is down. */
@Import(FailureHandlingIT.FlakyDeliveryConfig.class)
class FailureHandlingIT extends IntegrationTestBase {

    /** Fails the first {@code failuresLeft} deliveries, then delegates to the logging channel. */
    static class FlakyDelivery implements ConfirmationDelivery {
        final AtomicInteger failuresLeft = new AtomicInteger();
        private final LoggingConfirmationDelivery delegate = new LoggingConfirmationDelivery();

        @Override
        public String deliver(long confirmationId, String counterparty, JsonNode document) {
            if (failuresLeft.getAndDecrement() > 0) {
                throw new IllegalStateException("SFTP endpoint unreachable");
            }
            return delegate.deliver(confirmationId, counterparty, document);
        }
    }

    @TestConfiguration
    static class FlakyDeliveryConfig {
        @Bean
        @Primary
        FlakyDelivery flakyDelivery() {
            return new FlakyDelivery();
        }
    }

    @Autowired
    FlakyDelivery delivery;

    @BeforeEach
    void healthyChannel() {
        delivery.failuresLeft.set(0);
    }

    @Test
    void missingSsiParksTheEventAndAnOperatorCanRepairAndReplayIt() throws Exception {
        long tradeId = bookAndDrain(TestTrades.bondJson("CLIENT-UNKNOWN"));
        postJson("/ops/jobs/actualise-cashflows?asOf=2026-04-03", "", null);
        drain();

        // retried, then dead-lettered; the cashflow is visible as orphaned
        JsonNode parked = getJson("/ops/exceptions?category=EVENT_PROCESSING_FAILED&tradeId=" + tradeId);
        assertThat(parked).hasSize(1);
        assertThat(parked.get(0).path("consumer").asText()).isEqualTo("settlement-service");
        assertThat(parked.get(0).path("attempts").asInt()).isEqualTo(3);
        assertThat(parked.get(0).path("detail").asText()).contains("No standard settlement instruction");
        assertThat(getJson("/ops/reports/orphaned-cashflows")).hasSize(1);

        // ops adds the SSI and replays
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/ops/ssi/CLIENT-UNKNOWN")
                .contentType("application/json")
                .content("{\"accountRef\": \"SSI/CLIENT-UNKNOWN/CUSTODY-09\"}"));
        long exceptionId = parked.get(0).path("exceptionId").asLong();
        JsonNode retried = body(postJson("/ops/exceptions/" + exceptionId + "/retry", "", null));

        assertThat(retried.path("succeeded").asBoolean()).isTrue();
        assertThat(history(tradeId).path("settlements")).hasSize(1);
        assertThat(getJson("/ops/exceptions?tradeId=" + tradeId)).isEmpty();
        assertThat(getJson("/ops/reports/orphaned-cashflows")).isEmpty();
    }

    @Test
    void confirmationDeliveryFailureIsRetriedWithoutLosingTheGeneratedDocument() throws Exception {
        delivery.failuresLeft.set(1);
        long tradeId = bookAndDrain(TestTrades.fcnJson());

        JsonNode confirmation = history(tradeId).path("confirmations").get(0);
        assertThat(confirmation.path("status").asText()).isEqualTo("GENERATED");
        assertThat(confirmation.path("retryCount").asInt()).isEqualTo(1);
        assertThat(confirmation.path("lastError").asText()).contains("SFTP endpoint unreachable");
        assertThat(getJson("/ops/reports/unsent-confirmations")).hasSize(1);
        // the booking itself was unaffected, and so were cashflows
        assertThat(history(tradeId).path("cashflows")).hasSize(2);

        postJson("/ops/jobs/retry-confirmations", "", null);

        JsonNode sent = history(tradeId).path("confirmations").get(0);
        assertThat(sent.path("status").asText()).isEqualTo("SENT");
        assertThat(sent.path("document").path("terms").path("basket")).hasSize(2);
    }

    @Test
    void confirmationThatNeverGetsThroughEndsUpFailedAndRaised() throws Exception {
        delivery.failuresLeft.set(100);
        long tradeId = bookAndDrain(TestTrades.fcnJson());
        for (int i = 0; i < 5; i++) {
            postJson("/ops/jobs/retry-confirmations", "", null);
        }

        assertThat(history(tradeId).path("confirmations").get(0).path("status").asText()).isEqualTo("FAILED");
        assertThat(getJson("/ops/exceptions?category=CONFIRMATION_FAILED")).hasSize(1);
    }
}
