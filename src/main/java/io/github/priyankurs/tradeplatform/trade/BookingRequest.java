package io.github.priyankurs.tradeplatform.trade;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.time.LocalDate;

/** Common booking envelope plus a polymorphic product payload ({@code terms.productType} = FCN | BOND). */
public record BookingRequest(
        @NotBlank String counterparty,
        @NotNull Direction direction,
        @NotNull LocalDate tradeDate,
        @NotNull LocalDate valueDate,
        @NotBlank String currency,
        @NotNull BigDecimal notional,
        String externalReference,
        @NotNull @Valid ProductTerms terms) {
}
