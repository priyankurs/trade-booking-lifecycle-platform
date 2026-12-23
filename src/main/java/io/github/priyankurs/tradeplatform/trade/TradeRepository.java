package io.github.priyankurs.tradeplatform.trade;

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
public class TradeRepository {

    private static final String VERSION_COLUMNS = """
            v.trade_version_id, v.trade_id, v.version_number, v.previous_version_id, v.status, v.is_latest,
            v.counterparty, v.direction, v.trade_date, v.value_date, v.currency, v.notional, v.created_by,
            v.created_at, t.product_type
            """;

    private final JdbcClient jdbc;

    public TradeRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------------------------------------- writes

    public long insertTrade(ProductType productType, String externalReference, Instant now) {
        return jdbc.sql("""
                        INSERT INTO trade (product_type, external_reference, created_at)
                        VALUES (:productType, :externalReference, :now)
                        RETURNING trade_id
                        """)
                .param("productType", productType.name())
                .param("externalReference", externalReference)
                .param("now", Timestamp.from(now))
                .query(Long.class)
                .single();
    }

    public record NewVersion(
            long tradeId,
            int versionNumber,
            Long previousVersionId,
            VersionStatus status,
            String counterparty,
            Direction direction,
            LocalDate tradeDate,
            LocalDate valueDate,
            String currency,
            BigDecimal notional,
            String idempotencyKey,
            String requestHash,
            String createdBy) {
    }

    /** Versions are always inserted with is_latest = false; {@link #moveLatest} flips the flag atomically. */
    public long insertVersion(NewVersion v, Instant now) {
        return jdbc.sql("""
                        INSERT INTO trade_version (trade_id, version_number, previous_version_id, status, is_latest,
                            counterparty, direction, trade_date, value_date, currency, notional,
                            idempotency_key, request_hash, created_by, created_at)
                        VALUES (:tradeId, :versionNumber, :previousVersionId, :status, FALSE,
                            :counterparty, :direction, :tradeDate, :valueDate, :currency, :notional,
                            :idempotencyKey, :requestHash, :createdBy, :now)
                        RETURNING trade_version_id
                        """)
                .param("tradeId", v.tradeId())
                .param("versionNumber", v.versionNumber())
                .param("previousVersionId", v.previousVersionId())
                .param("status", v.status().name())
                .param("counterparty", v.counterparty())
                .param("direction", v.direction().name())
                .param("tradeDate", v.tradeDate())
                .param("valueDate", v.valueDate())
                .param("currency", v.currency())
                .param("notional", v.notional())
                .param("idempotencyKey", v.idempotencyKey())
                .param("requestHash", v.requestHash())
                .param("createdBy", v.createdBy())
                .param("now", Timestamp.from(now))
                .query(Long.class)
                .single();
    }

    public void insertTerms(long versionId, ProductTerms terms) {
        switch (terms) {
            case FcnTerms fcn -> insertFcn(versionId, fcn);
            case BondTerms bond -> insertBond(versionId, bond);
        }
    }

    private void insertFcn(long versionId, FcnTerms fcn) {
        jdbc.sql("""
                        INSERT INTO fcn_terms (trade_version_id, basket_type, coupon_rate, day_count, ko_observation,
                            payout_frequency, maturity_date, settlement_currency)
                        VALUES (:id, :basketType, :couponRate, :dayCount, :koObservation, :payoutFrequency,
                            :maturityDate, :settlementCurrency)
                        """)
                .param("id", versionId)
                .param("basketType", fcn.basketType().name())
                .param("couponRate", fcn.couponRate())
                .param("dayCount", fcn.dayCount().name())
                .param("koObservation", fcn.koObservation().name())
                .param("payoutFrequency", fcn.payoutFrequency().name())
                .param("maturityDate", fcn.maturityDate())
                .param("settlementCurrency", fcn.settlementCurrency())
                .update();
        int position = 0;
        for (Underlying u : fcn.underlyings()) {
            jdbc.sql("""
                            INSERT INTO fcn_underlying (trade_version_id, position, symbol, spot, strike, knock_out)
                            VALUES (:id, :position, :symbol, :spot, :strike, :knockOut)
                            """)
                    .param("id", versionId)
                    .param("position", position++)
                    .param("symbol", u.symbol())
                    .param("spot", u.spot())
                    .param("strike", u.strike())
                    .param("knockOut", u.knockOut())
                    .update();
        }
    }

    private void insertBond(long versionId, BondTerms bond) {
        jdbc.sql("""
                        INSERT INTO bond_terms (trade_version_id, isin, issuer, security_description, coupon_rate,
                            coupon_frequency, bond_maturity, price, consideration, settlement_date)
                        VALUES (:id, :isin, :issuer, :description, :couponRate, :couponFrequency, :bondMaturity,
                            :price, :consideration, :settlementDate)
                        """)
                .param("id", versionId)
                .param("isin", bond.isin())
                .param("issuer", bond.issuer())
                .param("description", bond.securityDescription())
                .param("couponRate", bond.couponRate())
                .param("couponFrequency", bond.couponFrequency())
                .param("bondMaturity", bond.bondMaturity())
                .param("price", bond.price())
                .param("consideration", bond.consideration())
                .param("settlementDate", bond.settlementDate())
                .update();
    }

    public void updateStatus(long versionId, VersionStatus from, VersionStatus to) {
        if (!from.canTransitionTo(to)) {
            throw new IllegalStateException("Illegal transition " + from + " -> " + to);
        }
        int rows = jdbc.sql("UPDATE trade_version SET status = :to WHERE trade_version_id = :id AND status = :from")
                .param("to", to.name())
                .param("from", from.name())
                .param("id", versionId)
                .update();
        if (rows != 1) {
            throw new IllegalStateException("Version " + versionId + " was not in status " + from);
        }
    }

    /** Clears the old latest flag before setting the new one, so the partial unique index is never violated. */
    public void moveLatest(long tradeId, long newLatestVersionId) {
        jdbc.sql("UPDATE trade_version SET is_latest = FALSE WHERE trade_id = :tradeId AND is_latest")
                .param("tradeId", tradeId)
                .update();
        jdbc.sql("UPDATE trade_version SET is_latest = TRUE WHERE trade_version_id = :id")
                .param("id", newLatestVersionId)
                .update();
    }

    // ---------------------------------------------------------------------------------------------- reads

    public record IdempotencyRecord(long tradeId, long tradeVersionId, VersionStatus status, String requestHash) {
    }

    public Optional<IdempotencyRecord> findByIdempotencyKey(String key) {
        return jdbc.sql("""
                        SELECT trade_id, trade_version_id, status, request_hash
                        FROM trade_version WHERE idempotency_key = :key
                        """)
                .param("key", key)
                .query((rs, n) -> new IdempotencyRecord(rs.getLong("trade_id"), rs.getLong("trade_version_id"),
                        VersionStatus.valueOf(rs.getString("status")), rs.getString("request_hash")))
                .optional();
    }

    public Optional<TradeVersion> findLatest(long tradeId) {
        return jdbc.sql("SELECT " + VERSION_COLUMNS + """
                        FROM trade_version v JOIN trade t ON t.trade_id = v.trade_id
                        WHERE v.trade_id = :tradeId AND v.is_latest
                        """)
                .param("tradeId", tradeId)
                .query(this::mapVersionHeader)
                .optional()
                .map(this::withTerms);
    }

    /** Locks the latest version row for the rest of the transaction, serialising lifecycle events per trade. */
    public Optional<TradeVersion> lockLatest(long tradeId) {
        return jdbc.sql("SELECT " + VERSION_COLUMNS + """
                        FROM trade_version v JOIN trade t ON t.trade_id = v.trade_id
                        WHERE v.trade_id = :tradeId AND v.is_latest
                        FOR UPDATE OF v
                        """)
                .param("tradeId", tradeId)
                .query(this::mapVersionHeader)
                .optional()
                .map(this::withTerms);
    }

    public Optional<TradeVersion> findVersion(long versionId) {
        return jdbc.sql("SELECT " + VERSION_COLUMNS + """
                        FROM trade_version v JOIN trade t ON t.trade_id = v.trade_id
                        WHERE v.trade_version_id = :id
                        """)
                .param("id", versionId)
                .query(this::mapVersionHeader)
                .optional()
                .map(this::withTerms);
    }

    public List<TradeVersion> findVersions(long tradeId) {
        return jdbc.sql("SELECT " + VERSION_COLUMNS + """
                        FROM trade_version v JOIN trade t ON t.trade_id = v.trade_id
                        WHERE v.trade_id = :tradeId
                        ORDER BY v.version_number
                        """)
                .param("tradeId", tradeId)
                .query(this::mapVersionHeader)
                .list()
                .stream()
                .map(this::withTerms)
                .toList();
    }

    public boolean tradeExists(long tradeId) {
        return jdbc.sql("SELECT COUNT(*) FROM trade WHERE trade_id = :id")
                .param("id", tradeId)
                .query(Long.class)
                .single() > 0;
    }

    private TradeVersion mapVersionHeader(ResultSet rs, int rowNum) throws SQLException {
        long previous = rs.getLong("previous_version_id");
        Long previousVersionId = rs.wasNull() ? null : previous;
        return new TradeVersion(
                rs.getLong("trade_version_id"),
                rs.getLong("trade_id"),
                rs.getInt("version_number"),
                previousVersionId,
                VersionStatus.valueOf(rs.getString("status")),
                rs.getBoolean("is_latest"),
                rs.getString("counterparty"),
                Direction.valueOf(rs.getString("direction")),
                rs.getObject("trade_date", LocalDate.class),
                rs.getObject("value_date", LocalDate.class),
                rs.getString("currency"),
                rs.getBigDecimal("notional"),
                ProductType.valueOf(rs.getString("product_type")),
                null,
                rs.getString("created_by"),
                rs.getTimestamp("created_at").toInstant());
    }

    private TradeVersion withTerms(TradeVersion v) {
        ProductTerms terms = v.productType() == ProductType.FCN ? loadFcn(v.tradeVersionId()) : loadBond(v.tradeVersionId());
        return new TradeVersion(v.tradeVersionId(), v.tradeId(), v.versionNumber(), v.previousVersionId(), v.status(),
                v.latest(), v.counterparty(), v.direction(), v.tradeDate(), v.valueDate(), v.currency(), v.notional(),
                v.productType(), terms, v.createdBy(), v.createdAt());
    }

    private FcnTerms loadFcn(long versionId) {
        List<Underlying> basket = jdbc.sql("""
                        SELECT symbol, spot, strike, knock_out FROM fcn_underlying
                        WHERE trade_version_id = :id ORDER BY position
                        """)
                .param("id", versionId)
                .query((rs, n) -> new Underlying(rs.getString("symbol"), rs.getBigDecimal("spot"),
                        rs.getBigDecimal("strike"), rs.getBigDecimal("knock_out")))
                .list();
        return jdbc.sql("SELECT * FROM fcn_terms WHERE trade_version_id = :id")
                .param("id", versionId)
                .query((rs, n) -> new FcnTerms(
                        FcnTerms.BasketType.valueOf(rs.getString("basket_type")),
                        rs.getBigDecimal("coupon_rate"),
                        FcnTerms.DayCount.valueOf(rs.getString("day_count")),
                        FcnTerms.ObservationFrequency.valueOf(rs.getString("ko_observation")),
                        FcnTerms.PayoutFrequency.valueOf(rs.getString("payout_frequency")),
                        rs.getObject("maturity_date", LocalDate.class),
                        rs.getString("settlement_currency"),
                        basket))
                .single();
    }

    private BondTerms loadBond(long versionId) {
        return jdbc.sql("SELECT * FROM bond_terms WHERE trade_version_id = :id")
                .param("id", versionId)
                .query((rs, n) -> new BondTerms(
                        rs.getString("isin"),
                        rs.getString("issuer"),
                        rs.getString("security_description"),
                        rs.getBigDecimal("coupon_rate"),
                        rs.getInt("coupon_frequency"),
                        rs.getObject("bond_maturity", LocalDate.class),
                        rs.getBigDecimal("price"),
                        rs.getBigDecimal("consideration"),
                        rs.getObject("settlement_date", LocalDate.class)))
                .single();
    }
}
