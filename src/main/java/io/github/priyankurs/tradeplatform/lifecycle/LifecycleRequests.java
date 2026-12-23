package io.github.priyankurs.tradeplatform.lifecycle;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

public final class LifecycleRequests {

    private LifecycleRequests() {
    }

    /**
     * Economic amendment. {@code expectedVersion} gives optimistic concurrency: if someone amended the trade in
     * the meantime the request is rejected with 409. Basket changes are not amendments; cancel and rebook instead.
     */
    public record Amendment(
            @NotNull Integer expectedVersion,
            @NotBlank String reason,
            BigDecimal notional,
            LocalDate valueDate,
            BigDecimal couponRate,
            LocalDate maturityDate,
            LocalDate settlementDate,
            BigDecimal price,
            BigDecimal consideration) {
    }

    public record Cancellation(@NotNull Integer expectedVersion, @NotBlank String reason) {
    }

    /** Observed prices for one FCN observation date, keyed by underlying symbol. */
    public record Fixing(@NotNull LocalDate observationDate, @NotEmpty Map<String, BigDecimal> prices) {
    }
}
