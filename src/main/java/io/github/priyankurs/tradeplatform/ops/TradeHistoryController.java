package io.github.priyankurs.tradeplatform.ops;

import io.github.priyankurs.tradeplatform.cashflow.Cashflow;
import io.github.priyankurs.tradeplatform.cashflow.CashflowService;
import io.github.priyankurs.tradeplatform.common.NotFoundException;
import io.github.priyankurs.tradeplatform.confirmation.ConfirmationService;
import io.github.priyankurs.tradeplatform.lifecycle.LifecycleEventRepository;
import io.github.priyankurs.tradeplatform.lifecycle.LifecycleEventRepository.LifecycleEvent;
import io.github.priyankurs.tradeplatform.settlement.Settlement;
import io.github.priyankurs.tradeplatform.settlement.SettlementService;
import io.github.priyankurs.tradeplatform.trade.TradeRepository;
import io.github.priyankurs.tradeplatform.trade.TradeVersion;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Event lineage for one trade: every version, every lifecycle event (applied and rejected), and every cashflow,
 * settlement and confirmation with the version and event that produced it.
 */
@RestController
public class TradeHistoryController {

    public record TradeHistory(
            long tradeId,
            List<TradeVersion> versions,
            List<LifecycleEvent> lifecycleEvents,
            List<Cashflow> cashflows,
            List<Settlement> settlements,
            List<ConfirmationService.Confirmation> confirmations) {
    }

    private final TradeRepository trades;
    private final LifecycleEventRepository events;
    private final CashflowService cashflows;
    private final SettlementService settlements;
    private final ConfirmationService confirmations;

    public TradeHistoryController(TradeRepository trades, LifecycleEventRepository events, CashflowService cashflows,
                                  SettlementService settlements, ConfirmationService confirmations) {
        this.trades = trades;
        this.events = events;
        this.cashflows = cashflows;
        this.settlements = settlements;
        this.confirmations = confirmations;
    }

    @GetMapping("/trades/{tradeId}/history")
    public TradeHistory history(@PathVariable long tradeId) {
        if (!trades.tradeExists(tradeId)) {
            throw new NotFoundException("Trade " + tradeId + " not found");
        }
        return new TradeHistory(tradeId, trades.findVersions(tradeId), events.findForTrade(tradeId),
                cashflows.forTrade(tradeId), settlements.forTrade(tradeId), confirmations.forTrade(tradeId));
    }
}
