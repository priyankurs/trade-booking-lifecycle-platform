package io.github.priyankurs.tradeplatform.confirmation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.priyankurs.tradeplatform.lifecycle.FixingEvaluator;
import io.github.priyankurs.tradeplatform.trade.BondTerms;
import io.github.priyankurs.tradeplatform.trade.FcnTerms;
import io.github.priyankurs.tradeplatform.trade.TradeVersion;
import io.github.priyankurs.tradeplatform.trade.Underlying;
import org.springframework.stereotype.Component;

/**
 * Assembles the data a confirmation needs from the confirmed version. Layout and wording are out of scope; the
 * structured document is what a template engine would render.
 */
@Component
public class ConfirmationRenderer {

    private final ObjectMapper json;

    public ConfirmationRenderer(ObjectMapper json) {
        this.json = json;
    }

    public ObjectNode render(TradeVersion v, Long lifecycleEventId) {
        ObjectNode doc = json.createObjectNode();
        doc.put("tradeId", v.tradeId());
        doc.put("tradeVersionId", v.tradeVersionId());
        doc.put("versionNumber", v.versionNumber());
        doc.put("confirmationType", v.versionNumber() == 1 ? "NEW" : "AMENDED");
        if (lifecycleEventId != null) {
            doc.put("lifecycleEventId", lifecycleEventId);
        }
        doc.put("counterparty", v.counterparty());
        doc.put("product", v.productType().name());
        doc.put("direction", v.direction().name());
        doc.put("tradeDate", v.tradeDate().toString());
        doc.put("valueDate", v.valueDate().toString());
        doc.put("currency", v.currency());
        doc.put("notional", v.notional());

        ObjectNode terms = doc.putObject("terms");
        switch (v.terms()) {
            case FcnTerms fcn -> {
                terms.put("basketType", fcn.basketType().name());
                terms.put("couponRate", fcn.couponRate());
                terms.put("dayCount", fcn.dayCount().name());
                terms.put("knockOutObservation", fcn.koObservation().name());
                terms.put("payout", fcn.payoutFrequency().name());
                terms.put("maturityDate", fcn.maturityDate().toString());
                terms.put("settlementCurrency", fcn.settlementCurrency());
                ArrayNode basket = terms.putArray("basket");
                for (Underlying u : fcn.underlyings()) {
                    basket.addObject()
                            .put("symbol", u.symbol())
                            .put("initialSpot", u.spot())
                            .put("strike", u.strike())
                            .put("knockOut", u.knockOut());
                }
                ArrayNode schedule = terms.putArray("observationDates");
                FixingEvaluator.observationSchedule(v.valueDate(), fcn.maturityDate())
                        .forEach(d -> schedule.add(d.toString()));
            }
            case BondTerms bond -> {
                terms.put("isin", bond.isin());
                terms.put("issuer", bond.issuer());
                terms.put("security", bond.securityDescription());
                terms.put("couponRate", bond.couponRate());
                terms.put("couponFrequency", bond.couponFrequency());
                terms.put("maturity", bond.bondMaturity().toString());
                terms.put("price", bond.price());
                terms.put("consideration", bond.consideration());
                terms.put("settlementDate", bond.settlementDate().toString());
            }
        }
        return doc;
    }
}
