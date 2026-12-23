package io.github.priyankurs.tradeplatform.lifecycle;

import io.github.priyankurs.tradeplatform.lifecycle.LifecycleEventRepository.Outcome;
import jakarta.validation.Valid;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.function.Supplier;

/**
 * Lifecycle event API. Responses: 200 when applied (or replayed), 422 when rejected by validation (the rejection is
 * stored as a REJECTED lifecycle event), 409 when {@code expectedVersion} is stale.
 */
@RestController
@RequestMapping("/trades/{tradeId}")
public class LifecycleController {

    private final LifecycleService lifecycle;

    public LifecycleController(LifecycleService lifecycle) {
        this.lifecycle = lifecycle;
    }

    @PostMapping("/amendments")
    public ResponseEntity<LifecycleResult> amend(@PathVariable long tradeId,
                                                 @RequestHeader("Idempotency-Key") String key,
                                                 @RequestHeader(value = "X-User", defaultValue = "api") String user,
                                                 @Valid @RequestBody LifecycleRequests.Amendment request) {
        return respond(() -> lifecycle.amend(tradeId, request, key, user));
    }

    @PostMapping("/cancellations")
    public ResponseEntity<LifecycleResult> cancel(@PathVariable long tradeId,
                                                  @RequestHeader("Idempotency-Key") String key,
                                                  @RequestHeader(value = "X-User", defaultValue = "api") String user,
                                                  @Valid @RequestBody LifecycleRequests.Cancellation request) {
        return respond(() -> lifecycle.cancel(tradeId, request, key, user));
    }

    /** Idempotency-Key is optional here: by default one fixing per trade per observation date is accepted. */
    @PostMapping("/fixings")
    public ResponseEntity<LifecycleResult> fix(@PathVariable long tradeId,
                                               @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                               @RequestHeader(value = "X-User", defaultValue = "market-data") String user,
                                               @Valid @RequestBody LifecycleRequests.Fixing request) {
        return respond(() -> lifecycle.fix(tradeId, request, key, user));
    }

    private static ResponseEntity<LifecycleResult> respond(Supplier<LifecycleResult> action) {
        LifecycleResult result;
        try {
            result = action.get();
        } catch (DuplicateKeyException race) {
            // Identical request committed concurrently; running it again now replays the committed result.
            result = action.get();
        }
        HttpStatus status = result.outcome() == Outcome.REJECTED
                ? HttpStatus.UNPROCESSABLE_ENTITY
                : HttpStatus.OK;
        return ResponseEntity.status(status).body(result);
    }
}
