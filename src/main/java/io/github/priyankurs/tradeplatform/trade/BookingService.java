package io.github.priyankurs.tradeplatform.trade;

import io.github.priyankurs.tradeplatform.common.BusinessRuleException;
import io.github.priyankurs.tradeplatform.lifecycle.LifecycleEventRepository;
import io.github.priyankurs.tradeplatform.lifecycle.LifecycleEventRepository.Outcome;
import io.github.priyankurs.tradeplatform.lifecycle.LifecycleEventType;
import io.github.priyankurs.tradeplatform.messaging.OutboxRepository;
import io.github.priyankurs.tradeplatform.messaging.PlatformEvent;
import io.github.priyankurs.tradeplatform.pretrade.PreTradeChecks;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Trade capture and booking. One database transaction writes the trade, version 1, its product terms, the
 * pre-trade check results, the BOOKING lifecycle event and the outbox event: all of them or none.
 *
 * <p>Cashflows, settlements and the client confirmation are deliberately outside this transaction; they are
 * produced asynchronously from the TRADE_BOOKED event.
 */
@Service
public class BookingService {

    private final TradeRepository trades;
    private final LifecycleEventRepository lifecycleEvents;
    private final OutboxRepository outbox;
    private final BookingValidator validator;
    private final PreTradeChecks preTradeChecks;
    private final Clock clock;

    public BookingService(TradeRepository trades, LifecycleEventRepository lifecycleEvents, OutboxRepository outbox,
                          BookingValidator validator, PreTradeChecks preTradeChecks, Clock clock) {
        this.trades = trades;
        this.lifecycleEvents = lifecycleEvents;
        this.outbox = outbox;
        this.validator = validator;
        this.preTradeChecks = preTradeChecks;
        this.clock = clock;
    }

    @Transactional
    public BookingResult book(BookingRequest request, String idempotencyKey, String requestHash, String user) {
        Optional<BookingResult> replay = replay(idempotencyKey, requestHash);
        if (replay.isPresent()) {
            return replay.get();
        }

        Instant now = clock.instant();
        long tradeId = trades.insertTrade(request.terms().type(), request.externalReference(), now);
        long versionId = trades.insertVersion(new TradeRepository.NewVersion(
                tradeId, 1, null, VersionStatus.DRAFT, request.counterparty(), request.direction(),
                request.tradeDate(), request.valueDate(), request.currency(), request.notional(),
                idempotencyKey, requestHash, user), now);
        trades.insertTerms(versionId, request.terms());

        List<String> reasons = new ArrayList<>(validator.validate(request));
        if (reasons.isEmpty()) {
            preTradeChecks.run(request, versionId, now).stream()
                    .filter(c -> !c.passed())
                    .forEach(c -> reasons.add(c.check() + ": " + c.message()));
        }

        if (!reasons.isEmpty()) {
            // The rejected attempt is committed so it is auditable, but it never becomes the latest version and
            // publishes nothing downstream.
            trades.updateStatus(versionId, VersionStatus.DRAFT, VersionStatus.REJECTED);
            lifecycleEvents.insert(tradeId, LifecycleEventType.BOOKING, Outcome.REJECTED, null, versionId,
                    idempotencyKey, Map.of("reasons", reasons), user, now);
            return new BookingResult(tradeId, versionId, 1, VersionStatus.REJECTED, reasons, false);
        }

        trades.updateStatus(versionId, VersionStatus.DRAFT, VersionStatus.BOOKED);
        trades.moveLatest(tradeId, versionId);
        long eventId = lifecycleEvents.insert(tradeId, LifecycleEventType.BOOKING, Outcome.APPLIED, null, versionId,
                idempotencyKey, Map.of("productType", request.terms().type()), user, now);
        outbox.append(PlatformEvent.trade(PlatformEvent.EventType.TRADE_BOOKED, tradeId, versionId, null, eventId, now));
        return new BookingResult(tradeId, versionId, 1, VersionStatus.BOOKED, List.of(), false);
    }

    /** Looks up an earlier attempt with the same key. A different body under the same key is a client error. */
    @Transactional(readOnly = true)
    public Optional<BookingResult> replay(String idempotencyKey, String requestHash) {
        return trades.findByIdempotencyKey(idempotencyKey).map(existing -> {
            if (!existing.requestHash().equals(requestHash)) {
                throw new BusinessRuleException(
                        "Idempotency-Key " + idempotencyKey + " was already used for a different booking request");
            }
            List<String> reasons = existing.status() == VersionStatus.REJECTED
                    ? lifecycleEvents.findByCorrelationId(idempotencyKey)
                        .map(e -> {
                            List<String> r = new ArrayList<>();
                            e.payload().path("reasons").forEach(n -> r.add(n.asText()));
                            return r;
                        })
                        .orElse(List.of())
                    : List.of();
            return new BookingResult(existing.tradeId(), existing.tradeVersionId(), 1, existing.status(), reasons, true);
        });
    }
}
