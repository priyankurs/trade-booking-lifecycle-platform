package io.github.priyankurs.tradeplatform.lifecycle;

import io.github.priyankurs.tradeplatform.common.ConflictException;
import io.github.priyankurs.tradeplatform.common.NotFoundException;
import io.github.priyankurs.tradeplatform.lifecycle.LifecycleEventRepository.LifecycleEvent;
import io.github.priyankurs.tradeplatform.lifecycle.LifecycleEventRepository.Outcome;
import io.github.priyankurs.tradeplatform.messaging.OutboxRepository;
import io.github.priyankurs.tradeplatform.messaging.PlatformEvent;
import io.github.priyankurs.tradeplatform.messaging.PlatformEvent.EventType;
import io.github.priyankurs.tradeplatform.trade.BondTerms;
import io.github.priyankurs.tradeplatform.trade.BookingRequest;
import io.github.priyankurs.tradeplatform.trade.BookingValidator;
import io.github.priyankurs.tradeplatform.trade.FcnTerms;
import io.github.priyankurs.tradeplatform.trade.ProductTerms;
import io.github.priyankurs.tradeplatform.trade.TradeRepository;
import io.github.priyankurs.tradeplatform.trade.TradeVersion;
import io.github.priyankurs.tradeplatform.trade.Underlying;
import io.github.priyankurs.tradeplatform.trade.VersionStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Amendment, cancellation and fixing. Each runs as one transaction that locks the latest version, validates against
 * it, applies the version/status change, writes the lifecycle event and the outbox event.
 *
 * <p>A request that fails business validation is still recorded, as a REJECTED lifecycle event, so the audit trail
 * shows every attempt. Requests are idempotent on their correlation id (the Idempotency-Key header, or for
 * fixings a key derived from trade and observation date).
 */
@Service
public class LifecycleService {

    private final TradeRepository trades;
    private final LifecycleEventRepository events;
    private final OutboxRepository outbox;
    private final BookingValidator validator;
    private final JdbcClient jdbc;
    private final Clock clock;

    public LifecycleService(TradeRepository trades, LifecycleEventRepository events, OutboxRepository outbox,
                            BookingValidator validator, JdbcClient jdbc, Clock clock) {
        this.trades = trades;
        this.events = events;
        this.outbox = outbox;
        this.validator = validator;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    // ================================================================================================ amendment

    @Transactional
    public LifecycleResult amend(long tradeId, LifecycleRequests.Amendment request, String correlationId, String user) {
        Optional<LifecycleResult> replay = replay(tradeId, correlationId);
        if (replay.isPresent()) {
            return replay.get();
        }
        TradeVersion current = lockLatest(tradeId);
        checkExpectedVersion(current, request.expectedVersion());
        Instant now = clock.instant();

        List<String> reasons = new ArrayList<>();
        if (current.status() != VersionStatus.BOOKED) {
            reasons.add("only BOOKED trades can be amended; trade is " + current.status());
        }
        if (settlementInFlight(current.tradeVersionId())) {
            reasons.add("a settlement for this version is already instructed or settled; cancel and rebook instead");
        }
        ProductTerms newTerms;
        try {
            newTerms = applyToTerms(current.terms(), request);
        } catch (IllegalArgumentException e) {
            reasons.add(e.getMessage());
            newTerms = current.terms();
        }
        BigDecimal newNotional = request.notional() != null ? request.notional() : current.notional();
        LocalDate newValueDate = request.valueDate() != null ? request.valueDate() : current.valueDate();
        BookingRequest amended = new BookingRequest(current.counterparty(), current.direction(), current.tradeDate(),
                newValueDate, current.currency(), newNotional, null, newTerms);
        Map<String, Map<String, Object>> diff = diff(current, amended);
        if (diff.isEmpty()) {
            reasons.add("amendment changes nothing");
        }
        reasons.addAll(validator.validate(amended));

        if (!reasons.isEmpty()) {
            return reject(current, LifecycleEventType.AMENDMENT, correlationId, reasons, user, now);
        }

        long newVersionId = trades.insertVersion(new TradeRepository.NewVersion(
                tradeId, current.versionNumber() + 1, current.tradeVersionId(), VersionStatus.DRAFT,
                current.counterparty(), current.direction(), current.tradeDate(), newValueDate, current.currency(),
                newNotional, null, null, user), now);
        trades.insertTerms(newVersionId, newTerms);
        trades.updateStatus(newVersionId, VersionStatus.DRAFT, VersionStatus.BOOKED);
        trades.updateStatus(current.tradeVersionId(), VersionStatus.BOOKED, VersionStatus.SUPERSEDED);
        trades.moveLatest(tradeId, newVersionId);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("reason", request.reason());
        payload.put("changes", diff);
        long eventId = events.insert(tradeId, LifecycleEventType.AMENDMENT, Outcome.APPLIED,
                current.tradeVersionId(), newVersionId, correlationId, payload, user, now);
        outbox.append(PlatformEvent.trade(EventType.TRADE_AMENDED, tradeId, newVersionId, current.tradeVersionId(),
                eventId, now));
        return new LifecycleResult(tradeId, eventId, LifecycleEventType.AMENDMENT, Outcome.APPLIED, newVersionId,
                VersionStatus.BOOKED, List.of(), payload, false);
    }

    private ProductTerms applyToTerms(ProductTerms terms, LifecycleRequests.Amendment r) {
        return switch (terms) {
            case FcnTerms fcn -> {
                if (r.settlementDate() != null || r.price() != null || r.consideration() != null) {
                    throw new IllegalArgumentException("settlementDate, price and consideration apply to bonds only");
                }
                FcnTerms updated = fcn;
                if (r.couponRate() != null) {
                    updated = updated.withCouponRate(r.couponRate());
                }
                if (r.maturityDate() != null) {
                    updated = updated.withMaturityDate(r.maturityDate());
                }
                yield updated;
            }
            case BondTerms bond -> {
                if (r.couponRate() != null || r.maturityDate() != null) {
                    throw new IllegalArgumentException("couponRate and maturityDate apply to FCNs only");
                }
                if ((r.price() == null) != (r.consideration() == null)) {
                    throw new IllegalArgumentException("price and consideration must be amended together");
                }
                BondTerms updated = bond;
                if (r.settlementDate() != null) {
                    updated = updated.withSettlementDate(r.settlementDate());
                }
                if (r.price() != null) {
                    updated = updated.withPriceAndConsideration(r.price(), r.consideration());
                }
                yield updated;
            }
        };
    }

    /** Field-level diff stored on the AMENDMENT event: {field: {from, to}}. */
    private Map<String, Map<String, Object>> diff(TradeVersion current, BookingRequest amended) {
        Map<String, Map<String, Object>> diff = new LinkedHashMap<>();
        put(diff, "notional", current.notional(), amended.notional());
        put(diff, "valueDate", current.valueDate(), amended.valueDate());
        if (current.terms() instanceof FcnTerms before && amended.terms() instanceof FcnTerms after) {
            put(diff, "couponRate", before.couponRate(), after.couponRate());
            put(diff, "maturityDate", before.maturityDate(), after.maturityDate());
        } else if (current.terms() instanceof BondTerms before && amended.terms() instanceof BondTerms after) {
            put(diff, "settlementDate", before.settlementDate(), after.settlementDate());
            put(diff, "price", before.price(), after.price());
            put(diff, "consideration", before.consideration(), after.consideration());
        }
        return diff;
    }

    private static void put(Map<String, Map<String, Object>> diff, String field, Object from, Object to) {
        boolean same = from instanceof BigDecimal a && to instanceof BigDecimal b
                ? a.compareTo(b) == 0
                : Objects.equals(from, to);
        if (!same) {
            Map<String, Object> change = new LinkedHashMap<>();
            change.put("from", from);
            change.put("to", to);
            diff.put(field, change);
        }
    }

    private boolean settlementInFlight(long versionId) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM settlement
                        WHERE trade_version_id = :id AND status IN ('INSTRUCTED', 'MATCHED', 'SETTLED')
                        """)
                .param("id", versionId)
                .query(Long.class)
                .single() > 0;
    }

    // ============================================================================================= cancellation

    @Transactional
    public LifecycleResult cancel(long tradeId, LifecycleRequests.Cancellation request, String correlationId,
                                  String user) {
        Optional<LifecycleResult> replay = replay(tradeId, correlationId);
        if (replay.isPresent()) {
            return replay.get();
        }
        TradeVersion current = lockLatest(tradeId);
        checkExpectedVersion(current, request.expectedVersion());
        Instant now = clock.instant();

        if (current.status() != VersionStatus.BOOKED) {
            return reject(current, LifecycleEventType.CANCELLATION, correlationId,
                    List.of("only BOOKED trades can be cancelled; trade is " + current.status()), user, now);
        }
        // Cancellation does not create a version: the latest version moves to CANCELLED in place.
        trades.updateStatus(current.tradeVersionId(), VersionStatus.BOOKED, VersionStatus.CANCELLED);
        Map<String, Object> payload = Map.of("reason", request.reason());
        long eventId = events.insert(tradeId, LifecycleEventType.CANCELLATION, Outcome.APPLIED,
                current.tradeVersionId(), current.tradeVersionId(), correlationId, payload, user, now);
        outbox.append(PlatformEvent.trade(EventType.TRADE_CANCELLED, tradeId, current.tradeVersionId(), null,
                eventId, now));
        return new LifecycleResult(tradeId, eventId, LifecycleEventType.CANCELLATION, Outcome.APPLIED,
                current.tradeVersionId(), VersionStatus.CANCELLED, List.of(), payload, false);
    }

    // ================================================================================================== fixing

    /** Correlation id used when a market-data feed does not supply one: one fixing per trade per date. */
    public static String defaultFixingCorrelation(long tradeId, LocalDate observationDate) {
        return "FIXING-" + tradeId + "-" + observationDate;
    }

    @Transactional
    public LifecycleResult fix(long tradeId, LifecycleRequests.Fixing request, String correlationId, String user) {
        String correlation = correlationId != null ? correlationId
                : defaultFixingCorrelation(tradeId, request.observationDate());
        // A rejection only claims a key the caller chose. With the derived key, a corrected resend for the same date
        // must not replay the earlier rejection.
        String rejectionCorrelation = correlationId;
        Optional<LifecycleResult> replay = replay(tradeId, correlation);
        if (replay.isPresent()) {
            return replay.get();
        }
        TradeVersion current = lockLatest(tradeId);
        Instant now = clock.instant();
        LocalDate date = request.observationDate();

        List<String> reasons = new ArrayList<>();
        if (!(current.terms() instanceof FcnTerms fcn)) {
            return reject(current, LifecycleEventType.FIXING, rejectionCorrelation,
                    List.of("fixings apply to FCN trades only"), user, now);
        }
        if (current.status() != VersionStatus.BOOKED) {
            reasons.add("trade is " + current.status() + "; no further fixings are accepted");
        }
        if (!FixingEvaluator.observationSchedule(current.valueDate(), fcn.maturityDate()).contains(date)) {
            reasons.add(date + " is not a scheduled observation date");
        }
        for (Underlying u : fcn.underlyings()) {
            BigDecimal price = request.prices().get(u.symbol());
            if (price == null || price.signum() <= 0) {
                reasons.add("missing or non-positive price for " + u.symbol());
            }
        }
        if (alreadyFixed(current.tradeVersionId(), date)) {
            reasons.add("observation " + date + " has already been processed");
        }
        if (!reasons.isEmpty()) {
            return reject(current, LifecycleEventType.FIXING, rejectionCorrelation, reasons, user, now);
        }

        FixingEvaluator.Outcome outcome = FixingEvaluator.evaluate(fcn, current.notional(), current.valueDate(), date,
                request.prices());
        VersionStatus resultingStatus = switch (outcome.kind()) {
            case NO_EVENT -> VersionStatus.BOOKED;
            case KNOCKED_OUT -> VersionStatus.TERMINATED_EARLY;
            case MATURED_AT_PAR, MATURED_WITH_CONVERSION -> VersionStatus.MATURED;
        };
        if (resultingStatus != VersionStatus.BOOKED) {
            trades.updateStatus(current.tradeVersionId(), VersionStatus.BOOKED, resultingStatus);
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("observationDate", date);
        payload.put("outcome", outcome);
        long eventId = events.insert(tradeId, LifecycleEventType.FIXING, Outcome.APPLIED, current.tradeVersionId(),
                current.tradeVersionId(), correlation, payload, user, now);
        for (FixingEvaluator.Observation o : outcome.observations()) {
            jdbc.sql("""
                            INSERT INTO fixing_observation (lifecycle_event_id, trade_version_id, observation_date,
                                underlying_symbol, observed_price, knock_out_level_reached, below_strike)
                            VALUES (:eventId, :versionId, :date, :symbol, :price, :ko, :belowStrike)
                            """)
                    .param("eventId", eventId)
                    .param("versionId", current.tradeVersionId())
                    .param("date", date)
                    .param("symbol", o.symbol())
                    .param("price", o.price())
                    .param("ko", o.knockOutReached())
                    .param("belowStrike", o.belowStrike())
                    .update();
        }
        outbox.append(PlatformEvent.trade(EventType.FIXING_APPLIED, tradeId, current.tradeVersionId(), null, eventId,
                now));
        return new LifecycleResult(tradeId, eventId, LifecycleEventType.FIXING, Outcome.APPLIED,
                current.tradeVersionId(), resultingStatus, List.of(), payload, false);
    }

    private boolean alreadyFixed(long versionId, LocalDate date) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM fixing_observation
                        WHERE trade_version_id = :id AND observation_date = :date
                        """)
                .param("id", versionId)
                .param("date", date)
                .query(Long.class)
                .single() > 0;
    }

    // ================================================================================================= helpers

    private TradeVersion lockLatest(long tradeId) {
        return trades.lockLatest(tradeId)
                .orElseThrow(() -> new NotFoundException("Trade " + tradeId + " not found or was never booked"));
    }

    private static void checkExpectedVersion(TradeVersion current, int expected) {
        if (current.versionNumber() != expected) {
            throw new ConflictException("Trade " + current.tradeId() + " is at version " + current.versionNumber()
                    + ", not " + expected + "; reload and retry");
        }
    }

    private LifecycleResult reject(TradeVersion current, LifecycleEventType type, String correlationId,
                                   List<String> reasons, String user, Instant now) {
        long eventId = events.insert(current.tradeId(), type, Outcome.REJECTED, current.tradeVersionId(), null,
                correlationId, Map.of("reasons", reasons), user, now);
        return new LifecycleResult(current.tradeId(), eventId, type, Outcome.REJECTED, current.tradeVersionId(),
                current.status(), reasons, null, false);
    }

    private Optional<LifecycleResult> replay(long tradeId, String correlationId) {
        if (correlationId == null) {
            return Optional.empty();
        }
        return events.findByCorrelationId(correlationId).map(e -> {
            if (e.tradeId() != tradeId) {
                throw new ConflictException("Idempotency-Key " + correlationId + " belongs to another trade");
            }
            return toReplay(e);
        });
    }

    private LifecycleResult toReplay(LifecycleEvent e) {
        List<String> reasons = new ArrayList<>();
        e.payload().path("reasons").forEach(n -> reasons.add(n.asText()));
        Long versionId = e.resultingVersionId() != null ? e.resultingVersionId() : e.previousVersionId();
        VersionStatus status = versionId == null ? null
                : trades.findVersion(versionId).map(TradeVersion::status).orElse(null);
        return new LifecycleResult(e.tradeId(), e.lifecycleEventId(), e.eventType(), e.status(), versionId, status,
                reasons, e.payload(), true);
    }
}
