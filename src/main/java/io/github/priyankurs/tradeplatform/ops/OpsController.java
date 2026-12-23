package io.github.priyankurs.tradeplatform.ops;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.priyankurs.tradeplatform.cashflow.CashflowActualisationJob;
import io.github.priyankurs.tradeplatform.common.BusinessRuleException;
import io.github.priyankurs.tradeplatform.common.NotFoundException;
import io.github.priyankurs.tradeplatform.confirmation.ConfirmationService;
import io.github.priyankurs.tradeplatform.messaging.EventDispatcher;
import io.github.priyankurs.tradeplatform.messaging.PlatformEvent;
import io.github.priyankurs.tradeplatform.ops.OperationalExceptionRepository.Category;
import io.github.priyankurs.tradeplatform.ops.OperationalExceptionRepository.OperationalException;
import io.github.priyankurs.tradeplatform.settlement.SsiDirectory;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Operations API: the exception queue, manual retry, monitoring reports and job triggers. */
@RestController
@RequestMapping("/ops")
public class OpsController {

    private final OperationalExceptionRepository exceptions;
    private final EventDispatcher dispatcher;
    private final CashflowActualisationJob actualisation;
    private final ConfirmationService confirmations;
    private final SsiDirectory ssis;
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public OpsController(OperationalExceptionRepository exceptions, EventDispatcher dispatcher,
                         CashflowActualisationJob actualisation, ConfirmationService confirmations, SsiDirectory ssis,
                         JdbcClient jdbc, ObjectMapper json) {
        this.exceptions = exceptions;
        this.dispatcher = dispatcher;
        this.actualisation = actualisation;
        this.confirmations = confirmations;
        this.ssis = ssis;
        this.jdbc = jdbc;
        this.json = json;
    }

    @GetMapping("/exceptions")
    public List<OperationalException> openExceptions(@RequestParam(required = false) Category category,
                                                     @RequestParam(required = false) Long tradeId) {
        return exceptions.findOpen(category, tradeId);
    }

    /** Replays a parked event to the consumer that failed it, e.g. after the missing SSI has been added. */
    @PostMapping("/exceptions/{exceptionId}/retry")
    public Map<String, Object> retry(@PathVariable long exceptionId) throws JsonProcessingException {
        OperationalException e = exceptions.find(exceptionId)
                .orElseThrow(() -> new NotFoundException("Open exception " + exceptionId + " not found"));
        if (e.category() != Category.EVENT_PROCESSING_FAILED || e.eventPayload() == null) {
            throw new BusinessRuleException("Only failed event deliveries can be replayed; resolve this one manually");
        }
        PlatformEvent event = json.readValue(e.eventPayload(), PlatformEvent.class);
        boolean ok = dispatcher.redeliver(e.consumer(), event);
        if (ok) {
            exceptions.resolve(exceptionId);
        } else {
            exceptions.incrementAttempts(exceptionId);
        }
        return Map.of("exceptionId", exceptionId, "succeeded", ok);
    }

    @PostMapping("/exceptions/{exceptionId}/resolve")
    public Map<String, Object> resolve(@PathVariable long exceptionId) {
        exceptions.resolve(exceptionId);
        return Map.of("exceptionId", exceptionId, "status", "RESOLVED");
    }

    @PutMapping("/ssi/{counterparty}")
    public Map<String, String> registerSsi(@PathVariable String counterparty, @RequestBody Map<String, String> body) {
        String account = body.get("accountRef");
        if (account == null || account.isBlank()) {
            throw new BusinessRuleException("accountRef is required");
        }
        ssis.register(counterparty, account);
        return Map.of("counterparty", counterparty, "accountRef", account);
    }

    @PostMapping("/jobs/actualise-cashflows")
    public Map<String, Object> actualise(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return Map.of("asOf", asOf, "actualised", actualisation.run(asOf));
    }

    @PostMapping("/jobs/retry-confirmations")
    public Map<String, Object> retryConfirmations() {
        return Map.of("retried", confirmations.retryOutstanding());
    }

    /** BOOKED trades with no cashflows yet: normal for a few seconds after booking, an alert after that. */
    @GetMapping("/reports/booked-without-cashflows")
    public List<Map<String, Object>> bookedWithoutCashflows() {
        return jdbc.sql("""
                        SELECT v.trade_id, v.trade_version_id, v.created_at FROM trade_version v
                        WHERE v.is_latest AND v.status = 'BOOKED'
                          AND NOT EXISTS (SELECT 1 FROM cashflow c WHERE c.trade_version_id = v.trade_version_id)
                        ORDER BY v.created_at
                        """)
                .query()
                .listOfRows();
    }

    /** Live versions whose confirmation has not been sent. */
    @GetMapping("/reports/unsent-confirmations")
    public List<Map<String, Object>> unsentConfirmations() {
        return jdbc.sql("""
                        SELECT v.trade_id, v.trade_version_id, c.status, c.retry_count, c.last_error
                        FROM trade_version v LEFT JOIN confirmation c ON c.trade_version_id = v.trade_version_id
                        WHERE v.is_latest AND v.status = 'BOOKED' AND (c.status IS NULL OR c.status <> 'SENT')
                        ORDER BY v.trade_id
                        """)
                .query()
                .listOfRows();
    }

    /** ACTUAL cashflows that have no settlement: settlement generation failed or is still running. */
    @GetMapping("/reports/orphaned-cashflows")
    public List<Map<String, Object>> orphanedCashflows() {
        return jdbc.sql("""
                        SELECT c.cashflow_id, v.trade_id, c.cashflow_type, c.due_date, c.actual_amount, c.currency
                        FROM cashflow c JOIN trade_version v ON v.trade_version_id = c.trade_version_id
                        WHERE c.status = 'ACTUAL'
                          AND NOT EXISTS (SELECT 1 FROM settlement s WHERE s.cashflow_id = c.cashflow_id)
                        ORDER BY c.due_date
                        """)
                .query()
                .listOfRows();
    }
}
