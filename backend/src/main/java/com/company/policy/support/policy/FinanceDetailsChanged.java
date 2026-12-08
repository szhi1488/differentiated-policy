package com.company.policy.support.policy;

import java.util.List;

/** 本次事务重写的获批政策，包含恢复的旧单和撤销后已无明细的单号。 */
public record FinanceDetailsChanged(String tenant, List<Long> policyIds) {
    public FinanceDetailsChanged {
        policyIds = List.copyOf(policyIds);
    }
}
