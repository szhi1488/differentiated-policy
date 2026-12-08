package com.company.policy.dto;

import static com.company.policy.support.policy.PolicyQueryValidation.offset;
import static com.company.policy.support.policy.PolicyQueryValidation.validateFilter;

import com.company.policy.support.policy.PolicyFormValidation;
import java.util.Set;

public record PolicyListQuery(
        int page, int pageSize, String status, String perspective, String platformCode) {
    private static final Set<String> STATUSES =
            Set.of("DRAFT", "PENDING", "APPROVED", "REJECTED", "WITHDRAWN");
    private static final Set<String> PERSPECTIVES = Set.of("RETAIL", "BILLION");

    /** 服务核实查阅权限后校验分页和筛选条件，返回起始行。 */
    public long validatedOffset() {
        long start = offset(page, pageSize);
        validateFilter(status, STATUSES, "申请状态");
        validateFilter(perspective, PERSPECTIVES, "渠道");
        validateFilter(platformCode, PolicyFormValidation.RETAIL, "平台");
        return start;
    }
}
