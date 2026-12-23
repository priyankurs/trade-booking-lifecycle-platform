package io.github.priyankurs.tradeplatform.pretrade;

import io.github.priyankurs.tradeplatform.trade.ProductType;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * Pre-trade check configuration.
 *
 * @param maxNotional       maximum single-trade notional per currency; currencies not listed are not limited
 * @param defaultCreditLimit credit line for counterparties without an explicit one
 * @param creditLimits      counterparty → credit line (aggregate notional of live trades)
 * @param restrictedProducts counterparty → products it may not trade
 */
@ConfigurationProperties("platform.pretrade")
public record PreTradeProperties(
        Map<String, BigDecimal> maxNotional,
        BigDecimal defaultCreditLimit,
        Map<String, BigDecimal> creditLimits,
        Map<String, List<ProductType>> restrictedProducts) {

    public PreTradeProperties {
        maxNotional = maxNotional == null ? Map.of() : Map.copyOf(maxNotional);
        defaultCreditLimit = defaultCreditLimit == null ? new BigDecimal("50000000") : defaultCreditLimit;
        creditLimits = creditLimits == null ? Map.of() : Map.copyOf(creditLimits);
        restrictedProducts = restrictedProducts == null ? Map.of() : Map.copyOf(restrictedProducts);
    }
}
