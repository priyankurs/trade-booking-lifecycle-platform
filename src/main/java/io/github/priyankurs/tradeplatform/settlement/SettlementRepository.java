package io.github.priyankurs.tradeplatform.settlement;

import io.github.priyankurs.tradeplatform.cashflow.Leg;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

@Repository
public class SettlementRepository {

    private final JdbcClient jdbc;

    public SettlementRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** One settlement per cashflow; a redelivered event finds the existing row and inserts nothing. */
    public boolean insertIfAbsent(long cashflowId, long versionId, LocalDate date, BigDecimal amount, String currency,
                                  Leg direction, String type, String accountRef, Instant now) {
        return jdbc.sql("""
                        INSERT INTO settlement (cashflow_id, trade_version_id, settlement_date, amount, currency,
                            direction, settlement_type, counterparty_account_ref, status, created_at, updated_at)
                        VALUES (:cashflowId, :versionId, :date, :amount, :currency, :direction, :type, :account,
                            'PENDING', :now, :now)
                        ON CONFLICT (cashflow_id) DO NOTHING
                        """)
                .param("cashflowId", cashflowId)
                .param("versionId", versionId)
                .param("date", date)
                .param("amount", amount)
                .param("currency", currency)
                .param("direction", direction.name())
                .param("type", type)
                .param("account", accountRef)
                .param("now", Timestamp.from(now))
                .update() == 1;
    }

    public Optional<Settlement> find(long settlementId) {
        return jdbc.sql("SELECT * FROM settlement WHERE settlement_id = :id")
                .param("id", settlementId)
                .query(this::map)
                .optional();
    }

    public Optional<Settlement> findByCashflow(long cashflowId) {
        return jdbc.sql("SELECT * FROM settlement WHERE cashflow_id = :id")
                .param("id", cashflowId)
                .query(this::map)
                .optional();
    }

    public List<Settlement> findByTrade(long tradeId) {
        return jdbc.sql("""
                        SELECT s.* FROM settlement s JOIN trade_version v ON v.trade_version_id = s.trade_version_id
                        WHERE v.trade_id = :tradeId ORDER BY s.settlement_date, s.settlement_id
                        """)
                .param("tradeId", tradeId)
                .query(this::map)
                .list();
    }

    public boolean transition(long settlementId, SettlementStatus from, SettlementStatus to, String failureReason,
                              Instant now) {
        return jdbc.sql("""
                        UPDATE settlement SET status = :to, failure_reason = :reason, updated_at = :now
                        WHERE settlement_id = :id AND status = :from
                        """)
                .param("to", to.name())
                .param("reason", failureReason)
                .param("now", Timestamp.from(now))
                .param("id", settlementId)
                .param("from", from.name())
                .update() == 1;
    }

    private Settlement map(ResultSet rs, int rowNum) throws SQLException {
        return new Settlement(
                rs.getLong("settlement_id"),
                rs.getLong("cashflow_id"),
                rs.getLong("trade_version_id"),
                rs.getObject("settlement_date", LocalDate.class),
                rs.getBigDecimal("amount"),
                rs.getString("currency"),
                Leg.valueOf(rs.getString("direction")),
                rs.getString("settlement_type"),
                rs.getString("counterparty_account_ref"),
                SettlementStatus.valueOf(rs.getString("status")),
                rs.getString("failure_reason"));
    }
}
