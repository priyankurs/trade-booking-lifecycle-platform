package io.github.priyankurs.tradeplatform.cashflow;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.priyankurs.tradeplatform.lifecycle.FixingEvaluator.OutcomeKind;
import io.github.priyankurs.tradeplatform.lifecycle.LifecycleEventRepository;
import io.github.priyankurs.tradeplatform.messaging.EventHandler;
import io.github.priyankurs.tradeplatform.messaging.OutboxRepository;
import io.github.priyankurs.tradeplatform.messaging.PlatformEvent;
import io.github.priyankurs.tradeplatform.messaging.PlatformEvent.EventType;
import io.github.priyankurs.tradeplatform.ops.OperationalExceptionRepository;
import io.github.priyankurs.tradeplatform.ops.OperationalExceptionRepository.Category;
import io.github.priyankurs.tradeplatform.trade.TradeRepository;
import io.github.priyankurs.tradeplatform.trade.TradeVersion;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Cashflow consumer. Lays down the initial schedule at booking, regenerates it for a new version after an
 * amendment, cancels it after a cancellation, and resolves the FCN payout after a fixing. Whenever a cashflow
 * becomes ACTUAL (or an ACTUAL one is cancelled) it publishes an event through the outbox for the settlement
 * consumer.
 */
@Service
public class CashflowService implements EventHandler {

    private static final Set<EventType> HANDLED = Set.of(EventType.TRADE_BOOKED, EventType.TRADE_AMENDED,
            EventType.TRADE_CANCELLED, EventType.FIXING_APPLIED);

    private final CashflowRepository cashflows;
    private final TradeRepository trades;
    private final LifecycleEventRepository lifecycleEvents;
    private final OutboxRepository outbox;
    private final OperationalExceptionRepository exceptions;
    private final JdbcClient jdbc;
    private final Clock clock;

    public CashflowService(CashflowRepository cashflows, TradeRepository trades,
                           LifecycleEventRepository lifecycleEvents, OutboxRepository outbox,
                           OperationalExceptionRepository exceptions, JdbcClient jdbc, Clock clock) {
        this.cashflows = cashflows;
        this.trades = trades;
        this.lifecycleEvents = lifecycleEvents;
        this.outbox = outbox;
        this.exceptions = exceptions;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public String consumerName() {
        return "cashflow-service";
    }

    @Override
    public boolean supports(PlatformEvent event) {
        return HANDLED.contains(event.eventType());
    }

    @Override
    public void handle(PlatformEvent event) {
        switch (event.eventType()) {
            case TRADE_BOOKED -> generate(event.tradeVersionId(), event.lifecycleEventId());
            case TRADE_AMENDED -> {
                retire(event.tradeId(), event.previousVersionId());
                generate(event.tradeVersionId(), event.lifecycleEventId());
            }
            case TRADE_CANCELLED -> retire(event.tradeId(), event.tradeVersionId());
            case FIXING_APPLIED -> resolveFixing(event);
            default -> throw new IllegalArgumentException("Unexpected event " + event.eventType());
        }
    }

    /** Creates the initial cashflow set for a version. A no-op if it already has cashflows. */
    void generate(long versionId, Long lifecycleEventId) {
        if (!cashflows.findByVersion(versionId).isEmpty()) {
            return;
        }
        TradeVersion version = trades.findVersion(versionId)
                .orElseThrow(() -> new IllegalStateException("Version " + versionId + " not found"));
        Instant now = clock.instant();
        for (CashflowGenerator.NewCashflow c : CashflowGenerator.generate(version)) {
            cashflows.insert(versionId, lifecycleEventId, c.type(), c.leg(), c.dueDate(), c.currency(),
                    c.projectedAmount(), null, c.conditional(), CashflowStatus.PROJECTED, now);
        }
    }

    /**
     * Cancels a version's cashflows after an amendment or cancellation. PROJECTED rows simply become CANCELLED. An
     * ACTUAL row is cancelled (and its pending settlement with it) unless money is already moving, in which case it
     * is left alone and raised as a settlement break for operations to unwind.
     */
    void retire(long tradeId, long versionId) {
        Instant now = clock.instant();
        for (Cashflow c : cashflows.findByVersion(versionId)) {
            switch (c.status()) {
                case PROJECTED -> cashflows.transition(c.cashflowId(), CashflowStatus.PROJECTED,
                        CashflowStatus.CANCELLED, null, null, now);
                case ACTUAL -> {
                    if (settlementInFlight(c.cashflowId())) {
                        exceptions.record(Category.SETTLEMENT_BREAK, tradeId, "cashflow " + c.cashflowId(),
                                c.cashflowType() + " " + c.actualAmount() + " " + c.currency()
                                        + " is already instructed or settled; needs a manual unwind");
                    } else if (cashflows.transition(c.cashflowId(), CashflowStatus.ACTUAL, CashflowStatus.CANCELLED,
                            null, null, now)) {
                        outbox.append(PlatformEvent.cashflow(EventType.CASHFLOW_CANCELLED, tradeId, versionId,
                                c.cashflowId(), now));
                    }
                }
                case CANCELLED -> {
                }
            }
        }
    }

    /** Applies a fixing outcome to the FCN payout placeholder. */
    void resolveFixing(PlatformEvent event) {
        JsonNode outcome = lifecycleEvents.find(event.lifecycleEventId())
                .orElseThrow(() -> new IllegalStateException("Lifecycle event " + event.lifecycleEventId() + " missing"))
                .payload()
                .path("outcome");
        OutcomeKind kind = OutcomeKind.valueOf(outcome.path("kind").asText());
        if (kind == OutcomeKind.NO_EVENT) {
            return;
        }
        long versionId = event.tradeVersionId();
        Instant now = clock.instant();
        Cashflow placeholder = findPlaceholder(versionId)
                .orElseThrow(() -> new IllegalStateException("No open maturity payout for version " + versionId));
        LocalDate paymentDate = LocalDate.parse(outcome.path("paymentDate").asText());
        BigDecimal cash = outcome.path("cashAmount").decimalValue();

        switch (kind) {
            case KNOCKED_OUT -> {
                cashflows.transition(placeholder.cashflowId(), CashflowStatus.PROJECTED, CashflowStatus.CANCELLED,
                        null, event.lifecycleEventId(), now);
                long id = cashflows.insert(versionId, event.lifecycleEventId(), CashflowType.EARLY_REDEMPTION,
                        Leg.RECEIVE, paymentDate, placeholder.currency(), cash, cash, false, CashflowStatus.ACTUAL,
                        now);
                actualised(event.tradeId(), versionId, id, now);
            }
            case MATURED_AT_PAR -> {
                cashflows.transition(placeholder.cashflowId(), CashflowStatus.PROJECTED, CashflowStatus.ACTUAL, cash,
                        event.lifecycleEventId(), now);
                actualised(event.tradeId(), versionId, placeholder.cashflowId(), now);
            }
            case MATURED_WITH_CONVERSION -> {
                // Coupon in cash on the placeholder row, plus delivery of the worst performer.
                cashflows.transition(placeholder.cashflowId(), CashflowStatus.PROJECTED, CashflowStatus.ACTUAL, cash,
                        event.lifecycleEventId(), now);
                actualised(event.tradeId(), versionId, placeholder.cashflowId(), now);
                BigDecimal quantity = outcome.path("deliveryQuantity").decimalValue();
                long id = cashflows.insert(versionId, event.lifecycleEventId(), CashflowType.PHYSICAL_DELIVERY,
                        Leg.RECEIVE, paymentDate, outcome.path("deliverySymbol").asText(), quantity, quantity, false,
                        CashflowStatus.ACTUAL, now);
                actualised(event.tradeId(), versionId, id, now);
            }
            default -> throw new IllegalStateException("Unhandled fixing outcome " + kind);
        }
    }

    /**
     * Moves deterministic cashflows that fall due within the horizon from PROJECTED to ACTUAL, which is what
     * triggers their settlement. Run daily; settlements are created shortly before they are needed rather than
     * years in advance.
     */
    public int actualiseDue(LocalDate asOf, int leadDays) {
        Instant now = clock.instant();
        int count = 0;
        for (Cashflow c : cashflows.findDueForActualisation(asOf.plusDays(leadDays))) {
            if (cashflows.transition(c.cashflowId(), CashflowStatus.PROJECTED, CashflowStatus.ACTUAL,
                    c.projectedAmount(), null, now)) {
                long tradeId = trades.findVersion(c.tradeVersionId()).map(TradeVersion::tradeId).orElseThrow();
                actualised(tradeId, c.tradeVersionId(), c.cashflowId(), now);
                count++;
            }
        }
        return count;
    }

    public List<Cashflow> forTrade(long tradeId) {
        return cashflows.findByTrade(tradeId);
    }

    private Optional<Cashflow> findPlaceholder(long versionId) {
        return cashflows.findByVersion(versionId).stream()
                .filter(c -> c.cashflowType() == CashflowType.MATURITY_PAYOUT && c.status() == CashflowStatus.PROJECTED)
                .findFirst();
    }

    private void actualised(long tradeId, long versionId, long cashflowId, Instant now) {
        outbox.append(PlatformEvent.cashflow(EventType.CASHFLOW_ACTUALISED, tradeId, versionId, cashflowId, now));
    }

    private boolean settlementInFlight(long cashflowId) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM settlement
                        WHERE cashflow_id = :id AND status IN ('INSTRUCTED', 'MATCHED', 'SETTLED')
                        """)
                .param("id", cashflowId)
                .query(Long.class)
                .single() > 0;
    }
}
