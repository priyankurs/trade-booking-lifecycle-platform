package io.github.priyankurs.tradeplatform;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

class BookingIT extends IntegrationTestBase {

    @Test
    void bookingWritesVersionTermsEventAndOutboxInOneTransaction() throws Exception {
        MvcResult result = book(TestTrades.fcnJson());

        assertThat(result.getResponse().getStatus()).isEqualTo(201);
        JsonNode booked = body(result);
        long tradeId = booked.path("tradeId").asLong();
        assertThat(booked.path("status").asText()).isEqualTo("BOOKED");
        assertThat(booked.path("versionNumber").asInt()).isEqualTo(1);

        JsonNode trade = getJson("/trades/" + tradeId);
        assertThat(trade.path("latest").asBoolean()).isTrue();
        assertThat(trade.path("terms").path("productType").asText()).isEqualTo("FCN");
        assertThat(trade.path("terms").path("underlyings")).hasSize(2);
        assertThat(trade.path("terms").path("underlyings").get(0).path("strike").decimalValue())
                .isEqualByComparingTo("55000");

        assertThat(count("SELECT COUNT(*) FROM lifecycle_event WHERE trade_id = ? AND event_type = 'BOOKING'", tradeId))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM outbox_event WHERE event_type = 'TRADE_BOOKED'")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM pre_trade_check_result WHERE result = 'PASS'")).isEqualTo(3);
        // nothing downstream until the event is published
        assertThat(count("SELECT COUNT(*) FROM cashflow")).isZero();
    }

    @Test
    void repeatingAnIdempotencyKeyReplaysTheOriginalResult() throws Exception {
        MvcResult first = book(TestTrades.bondJson(), "key-1");
        MvcResult second = book(TestTrades.bondJson(), "key-1");

        assertThat(first.getResponse().getStatus()).isEqualTo(201);
        assertThat(second.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(second).path("replayed").asBoolean()).isTrue();
        assertThat(body(second).path("tradeId").asLong()).isEqualTo(body(first).path("tradeId").asLong());
        assertThat(count("SELECT COUNT(*) FROM trade")).isEqualTo(1);
    }

    @Test
    void reusingAKeyForADifferentRequestIsRefused() throws Exception {
        book(TestTrades.bondJson(), "key-2");
        MvcResult other = book(TestTrades.fcnJson(), "key-2");

        assertThat(other.getResponse().getStatus()).isEqualTo(422);
        assertThat(count("SELECT COUNT(*) FROM trade")).isEqualTo(1);
    }

    @Test
    void concurrentDuplicatesBookExactlyOneTrade() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Integer>> calls = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                calls.add(() -> book(TestTrades.bondJson(), "same-key").getResponse().getStatus());
            }
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> f : pool.invokeAll(calls)) {
                statuses.add(f.get());
            }
            assertThat(statuses).containsOnly(200, 201);
            assertThat(statuses).filteredOn(s -> s == 201).hasSize(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(count("SELECT COUNT(*) FROM trade_version")).isEqualTo(1);
    }

    @Test
    void invalidEconomicsAreRejectedButAudited() throws Exception {
        String badIsin = TestTrades.bondJson().replace("US46647PFK75", "US46647PFK76");
        MvcResult result = book(badIsin);

        assertThat(result.getResponse().getStatus()).isEqualTo(422);
        JsonNode body = body(result);
        assertThat(body.path("status").asText()).isEqualTo("REJECTED");
        assertThat(body.path("rejectionReasons").get(0).asText()).contains("ISIN");

        long tradeId = body.path("tradeId").asLong();
        JsonNode history = history(tradeId);
        assertThat(history.path("versions").get(0).path("status").asText()).isEqualTo("REJECTED");
        assertThat(history.path("versions").get(0).path("latest").asBoolean()).isFalse();
        assertThat(history.path("lifecycleEvents").get(0).path("status").asText()).isEqualTo("REJECTED");
        assertThat(count("SELECT COUNT(*) FROM outbox_event")).isZero();
    }

    @Test
    void preTradeChecksBlockRestrictedProductsAndCreditBreaches() throws Exception {
        MvcResult restricted = book(TestTrades.fcnJson("CLIENT-NO-STRUCTURED", "200000"));
        assertThat(restricted.getResponse().getStatus()).isEqualTo(422);
        assertThat(body(restricted).path("rejectionReasons").toString()).contains("PRODUCT_ELIGIBILITY");

        MvcResult overLimit = book(TestTrades.fcnJson("CLIENT-SMALL", "200000"));
        assertThat(overLimit.getResponse().getStatus()).isEqualTo(422);
        assertThat(body(overLimit).path("rejectionReasons").toString()).contains("CREDIT_LIMIT");

        assertThat(count("SELECT COUNT(*) FROM pre_trade_check_result WHERE result = 'FAIL'")).isEqualTo(2);
    }

    @Test
    void malformedRequestsAreRejectedBeforeAnythingIsStored() throws Exception {
        MvcResult result = book("{\"counterparty\": \"CLIENT-A\"}");
        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        assertThat(count("SELECT COUNT(*) FROM trade")).isZero();
    }
}
