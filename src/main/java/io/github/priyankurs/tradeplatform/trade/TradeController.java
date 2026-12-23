package io.github.priyankurs.tradeplatform.trade;

import io.github.priyankurs.tradeplatform.common.NotFoundException;
import jakarta.validation.Valid;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/trades")
public class TradeController {

    static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    static final String USER = "X-User";

    private final BookingService booking;
    private final RequestHasher hasher;
    private final TradeRepository trades;

    public TradeController(BookingService booking, RequestHasher hasher, TradeRepository trades) {
        this.booking = booking;
        this.hasher = hasher;
        this.trades = trades;
    }

    /**
     * Books a trade. 201 when booked, 200 with {@code replayed=true} for a repeated Idempotency-Key, 422 when the
     * booking was rejected (the rejected attempt is still stored and auditable, and replays also return 422).
     */
    @PostMapping
    public ResponseEntity<BookingResult> book(@RequestHeader(IDEMPOTENCY_KEY) String idempotencyKey,
                                              @RequestHeader(value = USER, defaultValue = "api") String user,
                                              @Valid @RequestBody BookingRequest request) {
        String hash = hasher.hash(request);
        BookingResult result;
        try {
            result = booking.book(request, idempotencyKey, hash, user);
        } catch (DuplicateKeyException race) {
            // Two identical requests raced; the other one committed first. Replay its result.
            result = booking.replay(idempotencyKey, hash).orElseThrow(() -> race);
        }
        HttpStatus status = result.status() == VersionStatus.REJECTED ? HttpStatus.UNPROCESSABLE_ENTITY
                : result.replayed() ? HttpStatus.OK
                : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(result);
    }

    /** The latest version of a trade with its product terms. */
    @GetMapping("/{tradeId}")
    public TradeVersion latest(@PathVariable long tradeId) {
        return trades.findLatest(tradeId).orElseThrow(() -> new NotFoundException("Trade " + tradeId + " not found"));
    }

    /** Every version of a trade, oldest first, including superseded and rejected ones. */
    @GetMapping("/{tradeId}/versions")
    public List<TradeVersion> versions(@PathVariable long tradeId) {
        List<TradeVersion> versions = trades.findVersions(tradeId);
        if (versions.isEmpty()) {
            throw new NotFoundException("Trade " + tradeId + " not found");
        }
        return versions;
    }
}
