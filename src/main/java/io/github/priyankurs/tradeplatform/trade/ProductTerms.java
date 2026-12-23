package io.github.priyankurs.tradeplatform.trade;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

/**
 * Product-specific terms. The common envelope (counterparty, dates, currency, notional) lives on the trade version;
 * everything whose shape differs per product lives here and in its own extension table.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "productType")
@JsonSubTypes({
        @JsonSubTypes.Type(value = FcnTerms.class, name = "FCN"),
        @JsonSubTypes.Type(value = BondTerms.class, name = "BOND")
})
public sealed interface ProductTerms permits FcnTerms, BondTerms {

    default ProductType type() {
        return switch (this) {
            case FcnTerms f -> ProductType.FCN;
            case BondTerms b -> ProductType.BOND;
        };
    }
}
