package io.github.priyankurs.tradeplatform.cashflow;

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
public class CashflowRepository {

    private final JdbcClient jdbc;

    public CashflowRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public long insert(long versionId, Long lifecycleEventId, CashflowType type, Leg leg, LocalDate dueDate,
                       String currency, BigDecimal projected, BigDecimal actual, boolean conditional,
                       CashflowStatus status, Instant now) {
        return jdbc.sql("""
                        INSERT INTO cashflow (trade_version_id, lifecycle_event_id, cashflow_type, leg, due_date,
                            currency, projected_amount, actual_amount, is_conditional, status, created_at, updated_at)
                        VALUES (:versionId, :eventId, :type, :leg, :dueDate, :currency, :projected, :actual,
                            :conditional, :status, :now, :now)
                        RETURNING cashflow_id
                        """)
                .param("versionId", versionId)
                .param("eventId", lifecycleEventId)
                .param("type", type.name())
                .param("leg", leg.name())
                .param("dueDate", dueDate)
                .param("currency", currency)
                .param("projected", projected)
                .param("actual", actual)
                .param("conditional", conditional)
                .param("status", status.name())
                .param("now", Timestamp.from(now))
                .query(Long.class)
                .single();
    }

    public Optional<Cashflow> find(long cashflowId) {
        return jdbc.sql("SELECT * FROM cashflow WHERE cashflow_id = :id")
                .param("id", cashflowId)
                .query(this::map)
                .optional();
    }

    public List<Cashflow> findByVersion(long versionId) {
        return jdbc.sql("SELECT * FROM cashflow WHERE trade_version_id = :id ORDER BY due_date, cashflow_id")
                .param("id", versionId)
                .query(this::map)
                .list();
    }

    public List<Cashflow> findByTrade(long tradeId) {
        return jdbc.sql("""
                        SELECT c.* FROM cashflow c JOIN trade_version v ON v.trade_version_id = c.trade_version_id
                        WHERE v.trade_id = :tradeId ORDER BY c.trade_version_id, c.due_date, c.cashflow_id
                        """)
                .param("tradeId", tradeId)
                .query(this::map)
                .list();
    }

    /** Deterministic PROJECTED cashflows of live versions due on or before {@code horizon}. */
    public List<Cashflow> findDueForActualisation(LocalDate horizon) {
        return jdbc.sql("""
                        SELECT c.* FROM cashflow c JOIN trade_version v ON v.trade_version_id = c.trade_version_id
                        WHERE c.status = 'PROJECTED' AND NOT c.is_conditional AND c.due_date <= :horizon
                          AND v.status IN ('BOOKED', 'MATURED', 'TERMINATED_EARLY')
                        ORDER BY c.due_date, c.cashflow_id
                        FOR UPDATE OF c SKIP LOCKED
                        """)
                .param("horizon", horizon)
                .query(this::map)
                .list();
    }

    /** Conditional-safe status change: only moves the row if it is still in {@code from}. */
    public boolean transition(long cashflowId, CashflowStatus from, CashflowStatus to, BigDecimal actualAmount,
                              Long lifecycleEventId, Instant now) {
        return jdbc.sql("""
                        UPDATE cashflow
                        SET status = :to,
                            actual_amount = COALESCE(:actual, actual_amount),
                            lifecycle_event_id = COALESCE(:eventId, lifecycle_event_id),
                            updated_at = :now
                        WHERE cashflow_id = :id AND status = :from
                        """)
                .param("to", to.name())
                .param("actual", actualAmount)
                .param("eventId", lifecycleEventId)
                .param("now", Timestamp.from(now))
                .param("id", cashflowId)
                .param("from", from.name())
                .update() == 1;
    }

    private Cashflow map(ResultSet rs, int rowNum) throws SQLException {
        return new Cashflow(
                rs.getLong("cashflow_id"),
                rs.getLong("trade_version_id"),
                rs.getObject("lifecycle_event_id", Long.class),
                CashflowType.valueOf(rs.getString("cashflow_type")),
                Leg.valueOf(rs.getString("leg")),
                rs.getObject("due_date", LocalDate.class),
                rs.getString("currency"),
                rs.getBigDecimal("projected_amount"),
                rs.getBigDecimal("actual_amount"),
                rs.getBoolean("is_conditional"),
                CashflowStatus.valueOf(rs.getString("status")));
    }
}
