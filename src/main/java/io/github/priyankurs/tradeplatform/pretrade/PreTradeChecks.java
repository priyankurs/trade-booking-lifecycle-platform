package io.github.priyankurs.tradeplatform.pretrade;

import io.github.priyankurs.tradeplatform.trade.BookingRequest;
import io.github.priyankurs.tradeplatform.trade.ProductType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

/**
 * Synchronous gate run inside the booking transaction, before a version can become BOOKED: you cannot book past a
 * credit limit and reconcile later. Every result, pass or fail, is stored against the trade version.
 *
 * <p>Simplification: the credit check aggregates raw notionals and treats USD and USDT as equivalent. A real
 * implementation would use FX-converted exposure from the risk system.
 */
@Component
public class PreTradeChecks {

    public record CheckResult(String check, boolean passed, String evaluated, String threshold, String message) {
    }

    private final PreTradeProperties props;
    private final JdbcClient jdbc;

    public PreTradeChecks(PreTradeProperties props, JdbcClient jdbc) {
        this.props = props;
        this.jdbc = jdbc;
    }

    public List<CheckResult> run(BookingRequest request, long tradeVersionId, Instant now) {
        List<CheckResult> results = List.of(
                productEligibility(request),
                notionalThreshold(request),
                creditLimit(request));
        results.forEach(r -> store(tradeVersionId, r, now));
        return results;
    }

    private CheckResult productEligibility(BookingRequest r) {
        ProductType product = r.terms().type();
        boolean restricted = props.restrictedProducts().getOrDefault(r.counterparty(), List.of()).contains(product);
        return new CheckResult("PRODUCT_ELIGIBILITY", !restricted, product.name(), "not restricted",
                restricted ? r.counterparty() + " is not permitted to trade " + product : "eligible");
    }

    private CheckResult notionalThreshold(BookingRequest r) {
        BigDecimal max = props.maxNotional().get(r.currency());
        if (max == null) {
            return new CheckResult("NOTIONAL_THRESHOLD", true, r.notional().toPlainString(), "none",
                    "no threshold configured for " + r.currency());
        }
        boolean ok = r.notional().compareTo(max) <= 0;
        return new CheckResult("NOTIONAL_THRESHOLD", ok, r.notional().toPlainString(), max.toPlainString(),
                ok ? "within threshold" : "notional exceeds the " + r.currency() + " threshold");
    }

    private CheckResult creditLimit(BookingRequest r) {
        BigDecimal live = jdbc.sql("""
                        SELECT COALESCE(SUM(notional), 0) FROM trade_version
                        WHERE counterparty = :cpty AND is_latest AND status = 'BOOKED'
                        """)
                .param("cpty", r.counterparty())
                .query(BigDecimal.class)
                .single();
        BigDecimal limit = props.creditLimits().getOrDefault(r.counterparty(), props.defaultCreditLimit());
        BigDecimal exposure = live.add(r.notional());
        boolean ok = exposure.compareTo(limit) <= 0;
        return new CheckResult("CREDIT_LIMIT", ok, exposure.toPlainString(), limit.toPlainString(),
                ok ? "within credit line" : "aggregate exposure would exceed the credit line");
    }

    private void store(long versionId, CheckResult r, Instant now) {
        jdbc.sql("""
                        INSERT INTO pre_trade_check_result (trade_version_id, check_name, result, evaluated_value,
                            threshold, message, created_at)
                        VALUES (:id, :check, :result, :evaluated, :threshold, :message, :now)
                        """)
                .param("id", versionId)
                .param("check", r.check())
                .param("result", r.passed() ? "PASS" : "FAIL")
                .param("evaluated", r.evaluated())
                .param("threshold", r.threshold())
                .param("message", r.message())
                .param("now", Timestamp.from(now))
                .update();
    }
}
