package io.github.priyankurs.tradeplatform.cashflow;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;

/** Daily job: deterministic cashflows due within the lead window become ACTUAL, which triggers settlement. */
@Component
public class CashflowActualisationJob {

    private static final Logger log = LoggerFactory.getLogger(CashflowActualisationJob.class);

    private final CashflowService cashflows;
    private final Clock clock;
    private final int leadDays;

    public CashflowActualisationJob(CashflowService cashflows, Clock clock,
                                    @Value("${platform.cashflow.actualisation-lead-days:2}") int leadDays) {
        this.cashflows = cashflows;
        this.clock = clock;
        this.leadDays = leadDays;
    }

    @Scheduled(cron = "${platform.cashflow.actualisation-cron:0 0 6 * * *}", zone = "UTC")
    public void runDaily() {
        run(LocalDate.now(clock));
    }

    @Transactional
    public int run(LocalDate asOf) {
        int count = cashflows.actualiseDue(asOf, leadDays);
        log.info("Actualised {} cashflows due by {} (+{} days)", count, asOf, leadDays);
        return count;
    }
}
