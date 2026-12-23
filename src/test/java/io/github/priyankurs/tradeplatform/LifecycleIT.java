package io.github.priyankurs.tradeplatform;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;

class LifecycleIT extends IntegrationTestBase {

    // ----------------------------------------------------------------------------------------------- amendment

    @Test
    void amendmentCreatesANewVersionAndRegeneratesCashflows() throws Exception {
        long tradeId = bookAndDrain(TestTrades.bondJson());

        MvcResult result = postJson("/trades/" + tradeId + "/amendments", """
                { "expectedVersion": 1, "reason": "settlement date corrected", "settlementDate": "2026-04-06" }
                """, "amend-1");
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        drain();

        JsonNode history = history(tradeId);
        JsonNode versions = history.path("versions");
        assertThat(versions).hasSize(2);
        assertThat(versions.get(0).path("status").asText()).isEqualTo("SUPERSEDED");
        assertThat(versions.get(0).path("latest").asBoolean()).isFalse();
        assertThat(versions.get(1).path("status").asText()).isEqualTo("BOOKED");
        assertThat(versions.get(1).path("previousVersionId").asLong())
                .isEqualTo(versions.get(0).path("tradeVersionId").asLong());
        assertThat(versions.get(1).path("terms").path("settlementDate").asText()).isEqualTo("2026-04-06");

        JsonNode amendment = history.path("lifecycleEvents").get(1);
        assertThat(amendment.path("eventType").asText()).isEqualTo("AMENDMENT");
        assertThat(amendment.path("payload").path("changes").path("settlementDate").path("from").asText())
                .isEqualTo("2026-04-05");

        long v1 = versions.get(0).path("tradeVersionId").asLong();
        long v2 = versions.get(1).path("tradeVersionId").asLong();
        // old cashflows stay linked to v1 but are cancelled; v2 has a fresh schedule
        assertThat(count("SELECT COUNT(*) FROM cashflow WHERE trade_version_id = ? AND status <> 'CANCELLED'", v1))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM cashflow WHERE trade_version_id = ?", v2)).isEqualTo(24);
        assertThat(count("""
                SELECT COUNT(*) FROM cashflow
                WHERE trade_version_id = ? AND cashflow_type = 'PURCHASE_SETTLEMENT' AND due_date = DATE '2026-04-06'
                """, v2)).isEqualTo(1);
        // the amended version is re-confirmed
        assertThat(count("SELECT COUNT(*) FROM confirmation WHERE trade_version_id = ? AND status = 'SENT'", v2))
                .isEqualTo(1);
    }

    @Test
    void staleExpectedVersionIsAConflict() throws Exception {
        long tradeId = bookAndDrain(TestTrades.bondJson());
        postJson("/trades/" + tradeId + "/amendments", """
                { "expectedVersion": 1, "reason": "first", "settlementDate": "2026-04-06" }
                """, "a-1");

        MvcResult stale = postJson("/trades/" + tradeId + "/amendments", """
                { "expectedVersion": 1, "reason": "second", "settlementDate": "2026-04-07" }
                """, "a-2");
        assertThat(stale.getResponse().getStatus()).isEqualTo(409);
    }

    @Test
    void amendmentIsIdempotentOnItsKey() throws Exception {
        long tradeId = bookAndDrain(TestTrades.bondJson());
        String body = """
                { "expectedVersion": 1, "reason": "fix", "settlementDate": "2026-04-06" }
                """;
        postJson("/trades/" + tradeId + "/amendments", body, "same");
        MvcResult replay = postJson("/trades/" + tradeId + "/amendments", body, "same");

        assertThat(replay.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(replay).path("replayed").asBoolean()).isTrue();
        assertThat(count("SELECT COUNT(*) FROM trade_version WHERE trade_id = ?", tradeId)).isEqualTo(2);
    }

    @Test
    void rejectedAmendmentIsRecordedAndChangesNothing() throws Exception {
        long tradeId = bookAndDrain(TestTrades.bondJson());

        MvcResult result = postJson("/trades/" + tradeId + "/amendments", """
                { "expectedVersion": 1, "reason": "wrong product field", "couponRate": 0.2 }
                """, "bad");
        assertThat(result.getResponse().getStatus()).isEqualTo(422);

        JsonNode history = history(tradeId);
        assertThat(history.path("versions")).hasSize(1);
        assertThat(history.path("lifecycleEvents").get(1).path("status").asText()).isEqualTo("REJECTED");
    }

    @Test
    void amendmentIsRefusedOnceASettlementIsInstructed() throws Exception {
        long tradeId = bookAndDrain(TestTrades.bondJson());
        postJson("/ops/jobs/actualise-cashflows?asOf=2026-04-03", "", null);
        drain();
        long settlementId = getJson("/trades/" + tradeId + "/history").path("settlements").get(0)
                .path("settlementId").asLong();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .patch("/settlements/" + settlementId)
                .contentType("application/json")
                .content("{\"status\": \"INSTRUCTED\"}"));

        MvcResult result = postJson("/trades/" + tradeId + "/amendments", """
                { "expectedVersion": 1, "reason": "too late", "settlementDate": "2026-04-06" }
                """, "late");
        assertThat(result.getResponse().getStatus()).isEqualTo(422);
        assertThat(body(result).path("rejectionReasons").toString()).contains("cancel and rebook");
    }

    // -------------------------------------------------------------------------------------------- cancellation

    @Test
    void cancellationCancelsTheVersionInPlaceWithItsCashflows() throws Exception {
        long tradeId = bookAndDrain(TestTrades.fcnJson());

        MvcResult result = postJson("/trades/" + tradeId + "/cancellations", """
                { "expectedVersion": 1, "reason": "client withdrew" }
                """, "cancel-1");
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        drain();

        JsonNode history = history(tradeId);
        assertThat(history.path("versions")).hasSize(1);
        assertThat(history.path("versions").get(0).path("status").asText()).isEqualTo("CANCELLED");
        assertThat(history.path("versions").get(0).path("latest").asBoolean()).isTrue();
        assertThat(statuses(history.path("cashflows"))).containsOnly("CANCELLED");

        MvcResult again = postJson("/trades/" + tradeId + "/cancellations", """
                { "expectedVersion": 1, "reason": "again" }
                """, "cancel-2");
        assertThat(again.getResponse().getStatus()).isEqualTo(422);
    }

    @Test
    void cancellingAfterSettlementRaisesABreakInsteadOfRewritingHistory() throws Exception {
        long tradeId = bookAndDrain(TestTrades.bondJson());
        postJson("/ops/jobs/actualise-cashflows?asOf=2026-04-03", "", null);
        drain();
        long settlementId = history(tradeId).path("settlements").get(0).path("settlementId").asLong();
        for (String status : List.of("INSTRUCTED", "MATCHED", "SETTLED")) {
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                    .patch("/settlements/" + settlementId)
                    .contentType("application/json")
                    .content("{\"status\": \"" + status + "\"}"));
        }

        postJson("/trades/" + tradeId + "/cancellations", """
                { "expectedVersion": 1, "reason": "booked in error" }
                """, "cancel-settled");
        drain();

        JsonNode breaks = getJson("/ops/exceptions?category=SETTLEMENT_BREAK&tradeId=" + tradeId);
        assertThat(breaks).hasSize(1);
        assertThat(breaks.get(0).path("detail").asText()).contains("manual unwind");
        assertThat(history(tradeId).path("settlements").get(0).path("status").asText()).isEqualTo("SETTLED");
    }

    // ------------------------------------------------------------------------------------------------- fixing

    @Test
    void monthlyObservationBelowKnockOutChangesNothing() throws Exception {
        long tradeId = bookAndDrain(TestTrades.fcnJson());

        MvcResult result = fixing(tradeId, "2026-05-12", "80000", "2300");
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(result).path("versionStatus").asText()).isEqualTo("BOOKED");
        drain();

        assertThat(count("SELECT COUNT(*) FROM fixing_observation")).isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM cashflow WHERE status = 'PROJECTED'")).isEqualTo(2);
    }

    @Test
    void knockOutTerminatesEarlyAndCreatesASettledEarlyRedemption() throws Exception {
        long tradeId = bookAndDrain(TestTrades.fcnJson());

        MvcResult result = fixing(tradeId, "2026-08-12", "86000", "2600");
        assertThat(body(result).path("versionStatus").asText()).isEqualTo("TERMINATED_EARLY");
        drain();

        JsonNode history = history(tradeId);
        JsonNode early = find(history.path("cashflows"), "EARLY_REDEMPTION");
        assertThat(early.path("status").asText()).isEqualTo("ACTUAL");
        assertThat(early.path("actualAmount").decimalValue()).isEqualByComparingTo("210027.40");
        assertThat(early.path("dueDate").asText()).isEqualTo("2026-08-14");
        assertThat(early.path("lifecycleEventId").asLong())
                .isEqualTo(body(result).path("lifecycleEventId").asLong());
        assertThat(find(history.path("cashflows"), "MATURITY_PAYOUT").path("status").asText()).isEqualTo("CANCELLED");

        JsonNode settlement = history.path("settlements").get(0);
        assertThat(settlement.path("cashflowId").asLong()).isEqualTo(early.path("cashflowId").asLong());
        assertThat(settlement.path("amount").decimalValue()).isEqualByComparingTo("210027.40");
        assertThat(settlement.path("status").asText()).isEqualTo("PENDING");

        MvcResult later = fixing(tradeId, "2026-09-12", "90000", "2700");
        assertThat(later.getResponse().getStatus()).isEqualTo(422);
    }

    @Test
    void duplicateFixingFromAFeedRetryIsProcessedOnce() throws Exception {
        long tradeId = bookAndDrain(TestTrades.fcnJson());

        MvcResult first = fixing(tradeId, "2026-08-12", "86000", "2600");
        MvcResult retry = fixing(tradeId, "2026-08-12", "86000", "2600");
        drain();

        assertThat(body(retry).path("replayed").asBoolean()).isTrue();
        assertThat(body(retry).path("lifecycleEventId").asLong())
                .isEqualTo(body(first).path("lifecycleEventId").asLong());
        assertThat(count("SELECT COUNT(*) FROM cashflow WHERE cashflow_type = 'EARLY_REDEMPTION'")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM settlement")).isEqualTo(1);
    }

    @Test
    void finalFixingBelowStrikeConvertsIntoPhysicalDelivery() throws Exception {
        long tradeId = bookAndDrain(TestTrades.fcnJson());

        MvcResult result = fixing(tradeId, "2026-10-12", "70000", "1400");
        assertThat(body(result).path("versionStatus").asText()).isEqualTo("MATURED");
        drain();

        JsonNode history = history(tradeId);
        JsonNode payout = find(history.path("cashflows"), "MATURITY_PAYOUT");
        assertThat(payout.path("status").asText()).isEqualTo("ACTUAL");
        assertThat(payout.path("actualAmount").decimalValue()).isEqualByComparingTo("15041.10");
        JsonNode delivery = find(history.path("cashflows"), "PHYSICAL_DELIVERY");
        assertThat(delivery.path("currency").asText()).isEqualTo("ETH");
        assertThat(delivery.path("actualAmount").decimalValue()).isEqualByComparingTo("133.33333333");

        assertThat(StreamSupport.stream(history.path("settlements").spliterator(), false)
                .map(s -> s.path("settlementType").asText()).toList())
                .containsExactlyInAnyOrder("CASH", "SECURITY");
    }

    @Test
    void fixingOnAnUnscheduledDateIsRejected() throws Exception {
        long tradeId = bookAndDrain(TestTrades.fcnJson());
        MvcResult result = fixing(tradeId, "2026-05-13", "80000", "2300");
        assertThat(result.getResponse().getStatus()).isEqualTo(422);
        assertThat(count("SELECT COUNT(*) FROM fixing_observation")).isZero();
    }

    @Test
    void correctedResendAfterARejectedFixingIsAccepted() throws Exception {
        long tradeId = bookAndDrain(TestTrades.fcnJson());
        MvcResult missingEth = postJson("/trades/" + tradeId + "/fixings", """
                { "observationDate": "2026-05-12", "prices": { "BTC": 80000 } }
                """, null);
        assertThat(missingEth.getResponse().getStatus()).isEqualTo(422);

        MvcResult corrected = fixing(tradeId, "2026-05-12", "80000", "2300");
        assertThat(corrected.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(corrected).path("replayed").asBoolean()).isFalse();
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private MvcResult fixing(long tradeId, String date, String btc, String eth) throws Exception {
        return postJson("/trades/" + tradeId + "/fixings", """
                { "observationDate": "%s", "prices": { "BTC": %s, "ETH": %s } }
                """.formatted(date, btc, eth), null);
    }

    private static JsonNode find(JsonNode cashflows, String type) {
        return StreamSupport.stream(cashflows.spliterator(), false)
                .filter(c -> c.path("cashflowType").asText().equals(type))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no " + type + " cashflow in " + cashflows));
    }

    private static List<String> statuses(JsonNode cashflows) {
        return StreamSupport.stream(cashflows.spliterator(), false).map(c -> c.path("status").asText()).toList();
    }
}
