package io.github.priyankurs.tradeplatform.settlement;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Stand-in for the custody / settlement system feeding status back. */
@RestController
@RequestMapping("/settlements")
public class SettlementController {

    public record StatusUpdate(@NotNull SettlementStatus status, String failureReason) {
    }

    private final SettlementService settlements;

    public SettlementController(SettlementService settlements) {
        this.settlements = settlements;
    }

    @PatchMapping("/{settlementId}")
    public Settlement update(@PathVariable long settlementId, @Valid @RequestBody StatusUpdate update) {
        return settlements.updateStatus(settlementId, update.status(), update.failureReason());
    }
}
