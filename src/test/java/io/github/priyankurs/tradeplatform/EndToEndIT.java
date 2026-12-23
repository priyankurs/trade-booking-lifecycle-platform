package io.github.priyankurs.tradeplatform;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;

/** The bond sample trade walked from booking to a settled purchase, with the full lineage checked at the end. */
class EndToEndIT extends IntegrationTestBase {

    @Test
    void bondFromBookingToSettledPurchase() throws Exception {
        long tradeId = bookAndDrain(TestTrades.bondJson());

        // booking produced the full deterministic schedule and a sent confirmation
        JsonNode afterBooking = history(tradeId);
        assertThat(afterBooking.path("cashflows")).hasSize(24);
        assertThat(afterBooking.path("settlements")).isEmpty();
        JsonNode confirmation = afterBooking.path("confirmations").get(0);
        assertThat(confirmation.path("status").asText()).isEqualTo("SENT");
        assertThat(confirmation.path("document").path("terms").path("isin").asText()).isEqualTo("US46647PFK75");
        assertThat(confirmation.path("document").path("lifecycleEventId").asLong())
                .isEqualTo(afterBooking.path("lifecycleEvents").get(0).path("lifecycleEventId").asLong());

        // two days before settlement the purchase consideration becomes ACTUAL, which creates its settlement
        assertThat(body(postJson("/ops/jobs/actualise-cashflows?asOf=2026-04-03", "", null))
                .path("actualised").asInt()).isEqualTo(1);
        drain();
        JsonNode settlement = history(tradeId).path("settlements").get(0);
        assertThat(settlement.path("amount").decimalValue()).isEqualByComparingTo("499149.63");
        assertThat(settlement.path("direction").asText()).isEqualTo("PAY");
        assertThat(settlement.path("counterpartyAccountRef").asText()).isEqualTo("SSI/CLIENT-A/CUSTODY-01");

        long settlementId = settlement.path("settlementId").asLong();
        for (String status : new String[] {"INSTRUCTED", "MATCHED", "SETTLED"}) {
            int code = mvc.perform(patch("/settlements/" + settlementId)
                            .contentType("application/json")
                            .content("{\"status\": \"" + status + "\"}"))
                    .andReturn().getResponse().getStatus();
            assertThat(code).isEqualTo(200);
        }

        // illegal transitions are refused
        int illegal = mvc.perform(patch("/settlements/" + settlementId)
                        .contentType("application/json")
                        .content("{\"status\": \"PENDING\"}"))
                .andReturn().getResponse().getStatus();
        assertThat(illegal).isEqualTo(422);

        JsonNode end = history(tradeId);
        assertThat(end.path("settlements").get(0).path("status").asText()).isEqualTo("SETTLED");
        // re-running the job the next day finds nothing new to actualise
        assertThat(body(postJson("/ops/jobs/actualise-cashflows?asOf=2026-04-04", "", null))
                .path("actualised").asInt()).isZero();
        assertThat(getJson("/ops/reports/booked-without-cashflows")).isEmpty();
        assertThat(getJson("/ops/reports/unsent-confirmations")).isEmpty();
    }

    @Test
    void replayingAnEventIsANoOpForEveryConsumer() throws Exception {
        long tradeId = bookAndDrain(TestTrades.fcnJson());
        // force the relay to publish the same events again, as after a crash between publish and mark
        jdbc.sql("UPDATE outbox_event SET published_at = NULL").update();
        drain();

        assertThat(history(tradeId).path("cashflows")).hasSize(2);
        assertThat(count("SELECT COUNT(*) FROM confirmation")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM processed_event")).isEqualTo(2);
    }
}
