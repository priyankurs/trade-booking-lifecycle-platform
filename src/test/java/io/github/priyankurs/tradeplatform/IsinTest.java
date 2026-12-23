package io.github.priyankurs.tradeplatform;

import io.github.priyankurs.tradeplatform.trade.Isin;
import io.github.priyankurs.tradeplatform.trade.VersionStatus;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class IsinTest {

    @Test
    void validatesCheckDigit() {
        assertThat(Isin.isValid("US46647PFK75")).isTrue();
        assertThat(Isin.isValid("US0378331005")).isTrue();
        assertThat(Isin.isValid("US46647PFK76")).isFalse();
        assertThat(Isin.isValid("US46647PFK7")).isFalse();
    }

    @Test
    void bookedIsTheOnlyLiveStatus() {
        assertThat(VersionStatus.DRAFT.canTransitionTo(VersionStatus.BOOKED)).isTrue();
        assertThat(VersionStatus.BOOKED.canTransitionTo(VersionStatus.SUPERSEDED)).isTrue();
        assertThat(VersionStatus.CANCELLED.canTransitionTo(VersionStatus.BOOKED)).isFalse();
        assertThat(VersionStatus.SUPERSEDED.canTransitionTo(VersionStatus.CANCELLED)).isFalse();
    }
}
