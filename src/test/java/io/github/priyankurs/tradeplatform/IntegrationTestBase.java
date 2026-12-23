package io.github.priyankurs.tradeplatform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.priyankurs.tradeplatform.messaging.OutboxRelay;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Runs the whole application against a real PostgreSQL (docker compose locally, a service container in CI) with
 * the in-process event bus and scheduling off, so each test drives the outbox explicitly with {@link #drain()}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class IntegrationTestBase {

    @Autowired
    protected MockMvc mvc;

    @Autowired
    protected JdbcClient jdbc;

    @Autowired
    protected ObjectMapper json;

    @Autowired
    protected OutboxRelay relay;

    @BeforeEach
    void cleanDatabase() {
        // TRUNCATE does not fire the append-only row trigger on lifecycle_event.
        jdbc.sql("""
                TRUNCATE operational_exception, processed_event, outbox_event, confirmation, settlement, cashflow,
                         pre_trade_check_result, fixing_observation, lifecycle_event, bond_terms, fcn_underlying,
                         fcn_terms, trade_version, trade CASCADE
                """).update();
    }

    protected void drain() {
        relay.drain();
    }

    protected MvcResult book(String body) throws Exception {
        return book(body, UUID.randomUUID().toString());
    }

    protected MvcResult book(String body, String idempotencyKey) throws Exception {
        return mvc.perform(post("/trades")
                        .header("Idempotency-Key", idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn();
    }

    /** Books a trade, asserts it was booked, drains the outbox and returns the trade id. */
    protected long bookAndDrain(String body) throws Exception {
        MvcResult result = book(body);
        if (result.getResponse().getStatus() != 201) {
            throw new AssertionError("Booking failed: " + result.getResponse().getContentAsString());
        }
        drain();
        return body(result).path("tradeId").asLong();
    }

    protected MvcResult postJson(String path, String body, String idempotencyKey) throws Exception {
        var request = post(path).contentType(MediaType.APPLICATION_JSON).content(body);
        if (idempotencyKey != null) {
            request.header("Idempotency-Key", idempotencyKey);
        }
        return mvc.perform(request).andReturn();
    }

    protected JsonNode getJson(String path) throws Exception {
        return body(mvc.perform(get(path)).andReturn());
    }

    protected JsonNode history(long tradeId) throws Exception {
        return getJson("/trades/" + tradeId + "/history");
    }

    protected JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString());
    }

    protected long count(String sql, Object... params) {
        var spec = jdbc.sql(sql);
        for (int i = 0; i < params.length; i++) {
            spec = spec.param(i + 1, params[i]);
        }
        return spec.query(Long.class).single();
    }
}
