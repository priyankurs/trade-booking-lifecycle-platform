package io.github.priyankurs.tradeplatform.messaging;

/**
 * A downstream consumer (cashflow, settlement, confirmation). Handlers must be safe to call more than once for the
 * same event; {@link EventDispatcher} additionally de-duplicates by (consumer, eventId).
 */
public interface EventHandler {

    /** Stable consumer name, used as the de-duplication key and in operational exceptions. */
    String consumerName();

    boolean supports(PlatformEvent event);

    void handle(PlatformEvent event);
}
