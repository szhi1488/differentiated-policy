package com.company.policy.support.policy;

import static com.company.policy.support.policy.PolicyFormValidation.invalid;

import com.company.policy.common.api.Pagination;
import java.util.Set;

/** 申请、审核和轮次记录查询共用的分页与筛选校验。 */
public final class PolicyQueryValidation {
    private PolicyQueryValidation() {}

    public static long offset(int page, int pageSize) {
        return Pagination.offset(page, pageSize, () -> invalid("页码须大于等于 1，每页条数须在 1 至 100 之间。"));
    }

    public static void validateFilter(String value, Set<String> allowed, String field) {
        if (value != null && !allowed.contains(value)) {
            throw invalid(field + "筛选值无效。");
        }
    }
}
