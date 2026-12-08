package com.company.policy.support.policy;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class PolicyTimesTest {
    @Test
    void convertsTheInjectedInstantToBeijingAndDropsFractionalSeconds() {
        var clock =
                Clock.fixed(
                        Instant.parse("2026-12-02T16:00:00.999999999Z"),
                        ZoneId.of("America/New_York"));
        assertThat(new PolicyTimes(clock).now()).isEqualTo(LocalDateTime.of(2026, 12, 3, 0, 0));
    }
}
