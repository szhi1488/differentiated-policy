package com.company.policy.support.policy;

import com.company.policy.entity.PolicyApply;
import java.time.LocalDateTime;

/** 已批准轮次的管理动作按北京时间闭区间判断，历史审批结果始终独立。 */
public final class PolicyExecutionState {
    private PolicyExecutionState() {}

    public static String action(
            LocalDateTime effectiveFrom,
            LocalDateTime currentEnd,
            String direction,
            LocalDateTime at) {
        return action(periodStatus(effectiveFrom, currentEnd, direction, at), direction);
    }

    public static String action(String periodStatus, String direction) {
        if (status(direction) != null) return null;
        return "SCHEDULED".equals(periodStatus)
                        || "IN_PERIOD".equals(periodStatus)
                        || "EXPIRED".equals(periodStatus)
                ? "CANCEL"
                : null;
    }

    public static String periodStatus(PolicyApply entry, LocalDateTime at) {
        if (!"APPROVED".equals(entry.getStatus())) return null;
        return periodStatus(
                entry.getExecutionFrom(), entry.getEndTime(), entry.getExecutionDirection(), at);
    }

    /** 时段状态独立于办理资格，具体商品、平台在某秒的执行名单仍由补贴查询判定。 */
    public static String periodStatus(
            LocalDateTime effectiveFrom,
            LocalDateTime currentEnd,
            String direction,
            LocalDateTime at) {
        String terminal = status(direction);
        if ("CANCELLED".equals(terminal)) return terminal;
        if (effectiveFrom == null || currentEnd == null || currentEnd.isBefore(effectiveFrom))
            return terminal;
        if (currentEnd.isBefore(at)) return terminal == null ? "EXPIRED" : terminal;
        return effectiveFrom.isAfter(at) ? "SCHEDULED" : "IN_PERIOD";
    }

    public static String status(String direction) {
        if ("CANCEL".equals(direction)) return "CANCELLED";
        if ("TERMINATE".equals(direction)) return "TERMINATED";
        return null;
    }
}
