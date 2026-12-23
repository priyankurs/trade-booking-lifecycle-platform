package io.github.priyankurs.tradeplatform.common;

/** Optimistic-concurrency or idempotency-key conflict. Maps to HTTP 409. */
public class ConflictException extends RuntimeException {
    public ConflictException(String message) {
        super(message);
    }
}
