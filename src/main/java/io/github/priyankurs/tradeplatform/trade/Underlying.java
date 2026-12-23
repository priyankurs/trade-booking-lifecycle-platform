package io.github.priyankurs.tradeplatform.trade;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;

/** One name in the FCN basket. Levels are absolute prices in the counter currency, fixed at booking. */
public record Underlying(
        @NotBlank String symbol,
        @NotNull BigDecimal spot,
        @NotNull BigDecimal strike,
        @NotNull BigDecimal knockOut) {
}
