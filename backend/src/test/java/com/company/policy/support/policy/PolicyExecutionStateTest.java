package com.company.policy.support.policy;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

class PolicyExecutionStateTest {
    @Test
    void scheduledActiveAndNaturallyExpiredRoundsAllowWholeRoundCancellation() {
        var start = LocalDateTime.of(2026, 11, 28, 15, 0);
        var end = start.plusDays(1);
        assertThat(PolicyExecutionState.action(start, end, null, start.minusSeconds(1)))
                .isEqualTo("CANCEL");
        assertThat(PolicyExecutionState.action(start, end, null, start)).isEqualTo("CANCEL");
        assertThat(PolicyExecutionState.action(start, end, null, end)).isEqualTo("CANCEL");
        assertThat(PolicyExecutionState.action(start, end, null, end.plusSeconds(1)))
                .isEqualTo("CANCEL");
        assertThat(PolicyExecutionState.periodStatus(start, end, null, start.minusSeconds(1)))
                .isEqualTo("SCHEDULED");
        assertThat(PolicyExecutionState.periodStatus(start, end, null, end)).isEqualTo("IN_PERIOD");
        assertThat(PolicyExecutionState.periodStatus(start, end, null, end.plusSeconds(1)))
                .isEqualTo("EXPIRED");
        assertThat(PolicyExecutionState.action(start, end, "CANCEL", start.minusSeconds(2)))
                .isNull();
        assertThat(PolicyExecutionState.action(start, end, "TERMINATE", start)).isNull();
        assertThat(
                        PolicyExecutionState.action(
                                start, start.minusSeconds(1), null, start.minusDays(1)))
                .isNull();
        assertThat(PolicyExecutionState.status("SHORTEN")).isNull();
        assertThat(PolicyExecutionState.status("CANCEL")).isEqualTo("CANCELLED");
        assertThat(PolicyExecutionState.status("TERMINATE")).isEqualTo("TERMINATED");
    }

    @Test
    void terminatedRoundsRemainInPeriodThroughTheirLastSecondAndCannotBeClosedAgain() {
        var start = LocalDateTime.of(2026, 11, 28, 15, 0);
        var end = start.plusHours(1);
        assertThat(PolicyExecutionState.periodStatus(start, end, "TERMINATE", end))
                .isEqualTo("IN_PERIOD");
        assertThat(PolicyExecutionState.action(start, end, "TERMINATE", end)).isNull();
        assertThat(PolicyExecutionState.periodStatus(start, end, "TERMINATE", end.plusSeconds(1)))
                .isEqualTo("TERMINATED");
        assertThat(PolicyExecutionState.action(start, end, "TERMINATE", end.plusSeconds(1)))
                .isNull();
    }
}
