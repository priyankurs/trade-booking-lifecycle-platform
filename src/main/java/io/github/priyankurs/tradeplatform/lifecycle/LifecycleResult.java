package io.github.priyankurs.tradeplatform.lifecycle;

import io.github.priyankurs.tradeplatform.lifecycle.LifecycleEventRepository.Outcome;
import io.github.priyankurs.tradeplatform.trade.VersionStatus;

import java.util.List;

public record LifecycleResult(
        long tradeId,
        long lifecycleEventId,
        LifecycleEventType eventType,
        Outcome outcome,
        Long tradeVersionId,
        VersionStatus versionStatus,
        List<String> rejectionReasons,
        Object detail,
        boolean replayed) {
}
