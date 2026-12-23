package io.github.priyankurs.tradeplatform;

import io.github.priyankurs.tradeplatform.trade.BondTerms;
import io.github.priyankurs.tradeplatform.trade.Direction;
import io.github.priyankurs.tradeplatform.trade.FcnTerms;
import io.github.priyankurs.tradeplatform.trade.ProductType;
import io.github.priyankurs.tradeplatform.trade.TradeVersion;
import io.github.priyankurs.tradeplatform.trade.Underlying;
import io.github.priyankurs.tradeplatform.trade.VersionStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** The two sample trades from the exercise, as domain objects and as booking JSON. */
public final class TestTrades {

    private TestTrades() {
    }

    public static final LocalDate FCN_VALUE_DATE = LocalDate.of(2026, 4, 12);
    public static final LocalDate FCN_MATURITY = LocalDate.of(2026, 10, 12);

    public static FcnTerms fcnTerms() {
        return new FcnTerms(FcnTerms.BasketType.WORST_OF, new BigDecimal("0.15"), FcnTerms.DayCount.ACT_365,
                FcnTerms.ObservationFrequency.MONTHLY, FcnTerms.PayoutFrequency.AT_MATURITY, FCN_MATURITY, "USDT",
                List.of(new Underlying("BTC", new BigDecimal("71000"), new BigDecimal("55000"), new BigDecimal("85000")),
                        new Underlying("ETH", new BigDecimal("2200"), new BigDecimal("1500"), new BigDecimal("2500"))));
    }

    public static BondTerms bondTerms() {
        return new BondTerms("US46647PFK75", "JPMorgan Chase & Co", "JPM 5.193 02/05/2037 Corp",
                new BigDecimal("0.05193"), 2, LocalDate.of(2037, 2, 5), new BigDecimal("99.83"),
                new BigDecimal("499149.63"), LocalDate.of(2026, 4, 5));
    }

    public static TradeVersion fcnVersion() {
        return new TradeVersion(1, 1, 1, null, VersionStatus.BOOKED, true, "CLIENT-B", Direction.BUY,
                FCN_VALUE_DATE, FCN_VALUE_DATE, "USDT", new BigDecimal("200000"), ProductType.FCN, fcnTerms(), "test",
                Instant.EPOCH);
    }

    public static TradeVersion bondVersion() {
        return new TradeVersion(2, 2, 1, null, VersionStatus.BOOKED, true, "CLIENT-A", Direction.BUY,
                LocalDate.of(2026, 4, 1), LocalDate.of(2026, 4, 1), "USD", new BigDecimal("500000"), ProductType.BOND,
                bondTerms(), "test", Instant.EPOCH);
    }

    public static String fcnJson() {
        return fcnJson("CLIENT-B", "200000");
    }

    public static String fcnJson(String counterparty, String notional) {
        return """
                {
                  "counterparty": "%s",
                  "direction": "BUY",
                  "tradeDate": "2026-04-12",
                  "valueDate": "2026-04-12",
                  "currency": "USDT",
                  "notional": %s,
                  "terms": {
                    "productType": "FCN",
                    "basketType": "WORST_OF",
                    "couponRate": 0.15,
                    "dayCount": "ACT_365",
                    "koObservation": "MONTHLY",
                    "payoutFrequency": "AT_MATURITY",
                    "maturityDate": "2026-10-12",
                    "settlementCurrency": "USDT",
                    "underlyings": [
                      { "symbol": "BTC", "spot": 71000, "strike": 55000, "knockOut": 85000 },
                      { "symbol": "ETH", "spot": 2200, "strike": 1500, "knockOut": 2500 }
                    ]
                  }
                }
                """.formatted(counterparty, notional);
    }

    public static String bondJson() {
        return bondJson("CLIENT-A");
    }

    public static String bondJson(String counterparty) {
        return """
                {
                  "counterparty": "%s",
                  "direction": "BUY",
                  "tradeDate": "2026-04-01",
                  "valueDate": "2026-04-01",
                  "currency": "USD",
                  "notional": 500000,
                  "externalReference": "OTC-20260401-0042",
                  "terms": {
                    "productType": "BOND",
                    "isin": "US46647PFK75",
                    "issuer": "JPMorgan Chase & Co",
                    "securityDescription": "JPM 5.193 02/05/2037 Corp",
                    "couponRate": 0.05193,
                    "couponFrequency": 2,
                    "bondMaturity": "2037-02-05",
                    "price": 99.83,
                    "consideration": 499149.63,
                    "settlementDate": "2026-04-05"
                  }
                }
                """.formatted(counterparty);
    }
}
