package com.company.policy.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.policy.support.policy.PolicyNumber;
import org.junit.jupiter.api.Test;

class PolicyNumberTest {
    @Test
    void padsSmallIdsAndKeepsLargeIdsWithoutTruncation() {
        assertThat(PolicyNumber.format(5)).isEqualTo("ZC-000005");
        assertThat(PolicyNumber.format(999999)).isEqualTo("ZC-999999");
        assertThat(PolicyNumber.format(1000000)).isEqualTo("ZC-1000000");
        assertThat(PolicyNumber.format(Long.MAX_VALUE)).isEqualTo("ZC-9223372036854775807");
    }
}
