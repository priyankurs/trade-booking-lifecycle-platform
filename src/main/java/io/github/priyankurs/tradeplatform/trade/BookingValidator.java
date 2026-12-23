package io.github.priyankurs.tradeplatform.trade;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Business validation of a booking. Shape and presence are checked by Bean Validation (HTTP 400); everything here
 * is a reason to persist the attempt as REJECTED so it is auditable.
 */
@Component
public class BookingValidator {

    public List<String> validate(BookingRequest r) {
        List<String> reasons = new ArrayList<>();
        if (r.notional().signum() <= 0) {
            reasons.add("notional must be positive");
        }
        if (r.valueDate().isBefore(r.tradeDate())) {
            reasons.add("value date is before trade date");
        }
        if (!r.currency().matches("[A-Z]{3,5}")) {
            reasons.add("currency '" + r.currency() + "' is not a currency or settlement asset code");
        }
        switch (r.terms()) {
            case FcnTerms fcn -> validateFcn(r, fcn, reasons);
            case BondTerms bond -> validateBond(r, bond, reasons);
        }
        return reasons;
    }

    private void validateFcn(BookingRequest r, FcnTerms fcn, List<String> reasons) {
        if (r.direction() != Direction.BUY) {
            reasons.add("FCNs are issued to clients: direction must be BUY");
        }
        if (!fcn.settlementCurrency().equals(r.currency())) {
            reasons.add("FCN settlement currency must equal the trade currency");
        }
        if (!fcn.maturityDate().isAfter(r.valueDate())) {
            reasons.add("FCN maturity must be after the value date");
        }
        if (fcn.couponRate().signum() <= 0 || fcn.couponRate().compareTo(BigDecimal.ONE) >= 0) {
            reasons.add("FCN coupon rate must be a positive annual fraction, e.g. 0.15 for 15%");
        }
        if (fcn.underlyings().size() < 2) {
            reasons.add("a worst-of basket needs at least two underlyings");
        }
        Set<String> seen = new HashSet<>();
        for (Underlying u : fcn.underlyings()) {
            if (!seen.add(u.symbol())) {
                reasons.add("underlying " + u.symbol() + " appears twice in the basket");
            }
            if (u.strike().compareTo(u.spot()) >= 0) {
                reasons.add(u.symbol() + ": strike must be below spot");
            }
            if (u.knockOut().compareTo(u.spot()) <= 0) {
                reasons.add(u.symbol() + ": knock-out must be above spot");
            }
        }
    }

    private void validateBond(BookingRequest r, BondTerms bond, List<String> reasons) {
        if (!Isin.isValid(bond.isin())) {
            reasons.add("ISIN '" + bond.isin() + "' is invalid");
        }
        if (bond.couponFrequency() != 1 && bond.couponFrequency() != 2 && bond.couponFrequency() != 4) {
            reasons.add("coupon frequency must be 1, 2 or 4 payments a year");
        }
        if (bond.settlementDate().isBefore(r.tradeDate())) {
            reasons.add("settlement date is before trade date");
        }
        if (!bond.bondMaturity().isAfter(bond.settlementDate())) {
            reasons.add("bond matures on or before settlement");
        }
        if (bond.price().signum() <= 0 || bond.consideration().signum() <= 0) {
            reasons.add("price and consideration must be positive");
        }
    }
}
