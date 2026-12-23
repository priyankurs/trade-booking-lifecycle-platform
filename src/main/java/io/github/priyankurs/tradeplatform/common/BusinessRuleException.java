package io.github.priyankurs.tradeplatform.common;

import java.util.List;

/** A request that is well-formed but not allowed in the trade's current state. Maps to HTTP 422. */
public class BusinessRuleException extends RuntimeException {

    private final List<String> reasons;

    public BusinessRuleException(String message) {
        this(message, List.of(message));
    }

    public BusinessRuleException(String message, List<String> reasons) {
        super(message);
        this.reasons = List.copyOf(reasons);
    }

    public List<String> reasons() {
        return reasons;
    }
}
