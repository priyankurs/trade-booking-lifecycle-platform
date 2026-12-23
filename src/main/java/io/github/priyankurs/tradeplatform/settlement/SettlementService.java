package io.github.priyankurs.tradeplatform.settlement;

import io.github.priyankurs.tradeplatform.cashflow.Cashflow;
import io.github.priyankurs.tradeplatform.cashflow.CashflowRepository;
import io.github.priyankurs.tradeplatform.cashflow.CashflowStatus;
import io.github.priyankurs.tradeplatform.cashflow.CashflowType;
import io.github.priyankurs.tradeplatform.common.BusinessRuleException;
import io.github.priyankurs.tradeplatform.common.NotFoundException;
import io.github.priyankurs.tradeplatform.messaging.EventHandler;
import io.github.priyankurs.tradeplatform.messaging.PlatformEvent;
import io.github.priyankurs.tradeplatform.messaging.PlatformEvent.EventType;
import io.github.priyankurs.tradeplatform.ops.OperationalExceptionRepository;
import io.github.priyankurs.tradeplatform.ops.OperationalExceptionRepository.Category;
import io.github.priyankurs.tradeplatform.trade.TradeRepository;
import io.github.priyankurs.tradeplatform.trade.TradeVersion;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

/**
 * Settlement consumer. Exactly one settlement instruction per ACTUAL cashflow, created when the cashflow is
 * actualised; cancelled with its cashflow while still PENDING, or raised as a break once money is moving.
 */
@Service
public class SettlementService implements EventHandler {

    private final SettlementRepository settlements;
    private final CashflowRepository cashflows;
    private final TradeRepository trades;
    private final SsiDirectory ssis;
    private final OperationalExceptionRepository exceptions;
    private final Clock clock;

    public SettlementService(SettlementRepository settlements, CashflowRepository cashflows, TradeRepository trades,
                             SsiDirectory ssis, OperationalExceptionRepository exceptions, Clock clock) {
        this.settlements = settlements;
        this.cashflows = cashflows;
        this.trades = trades;
        this.ssis = ssis;
        this.exceptions = exceptions;
        this.clock = clock;
    }

    @Override
    public String consumerName() {
        return "settlement-service";
    }

    @Override
    public boolean supports(PlatformEvent event) {
        return event.eventType() == EventType.CASHFLOW_ACTUALISED || event.eventType() == EventType.CASHFLOW_CANCELLED;
    }

    @Override
    public void handle(PlatformEvent event) {
        Cashflow cashflow = cashflows.find(event.cashflowId())
                .orElseThrow(() -> new IllegalStateException("Cashflow " + event.cashflowId() + " not found"));
        if (event.eventType() == EventType.CASHFLOW_ACTUALISED) {
            create(event.tradeId(), cashflow);
        } else {
            cancel(event.tradeId(), cashflow);
        }
    }

    private void create(long tradeId, Cashflow cashflow) {
        if (cashflow.status() != CashflowStatus.ACTUAL) {
            return; // cancelled again before we got to it
        }
        TradeVersion version = trades.findVersion(cashflow.tradeVersionId()).orElseThrow();
        String account = ssis.accountFor(version.counterparty())
                .orElseThrow(() -> new MissingSsiException(version.counterparty()));
        String type = cashflow.cashflowType() == CashflowType.PHYSICAL_DELIVERY ? "SECURITY" : "CASH";
        settlements.insertIfAbsent(cashflow.cashflowId(), cashflow.tradeVersionId(), cashflow.dueDate(),
                cashflow.actualAmount(), cashflow.currency(), cashflow.leg(), type, account, clock.instant());
    }

    private void cancel(long tradeId, Cashflow cashflow) {
        settlements.findByCashflow(cashflow.cashflowId()).ifPresent(s -> {
            if (s.status() == SettlementStatus.PENDING) {
                settlements.transition(s.settlementId(), SettlementStatus.PENDING, SettlementStatus.CANCELLED,
                        null, clock.instant());
            } else if (s.status().moneyMoving()) {
                exceptions.record(Category.SETTLEMENT_BREAK, tradeId, "settlement " + s.settlementId(),
                        "cashflow cancelled but settlement is already " + s.status());
            }
        });
    }

    /** Status update from the custody / settlement integration. A FAILED settlement is raised to operations. */
    @Transactional
    public Settlement updateStatus(long settlementId, SettlementStatus target, String failureReason) {
        Settlement s = settlements.find(settlementId)
                .orElseThrow(() -> new NotFoundException("Settlement " + settlementId + " not found"));
        if (!s.status().canMoveTo(target)) {
            throw new BusinessRuleException("Settlement " + settlementId + " cannot move from " + s.status()
                    + " to " + target);
        }
        if (target == SettlementStatus.FAILED && (failureReason == null || failureReason.isBlank())) {
            throw new BusinessRuleException("A failure reason is required");
        }
        Instant now = clock.instant();
        settlements.transition(settlementId, s.status(), target, target == SettlementStatus.FAILED ? failureReason : null,
                now);
        if (target == SettlementStatus.FAILED) {
            long tradeId = trades.findVersion(s.tradeVersionId()).map(TradeVersion::tradeId).orElseThrow();
            exceptions.record(Category.SETTLEMENT_BREAK, tradeId, "settlement " + settlementId,
                    "settlement failed: " + failureReason);
        }
        return settlements.find(settlementId).orElseThrow();
    }

    public List<Settlement> forTrade(long tradeId) {
        return settlements.findByTrade(tradeId);
    }

    static class MissingSsiException extends RuntimeException {
        MissingSsiException(String counterparty) {
            super("No standard settlement instruction on file for " + counterparty);
        }
    }
}
