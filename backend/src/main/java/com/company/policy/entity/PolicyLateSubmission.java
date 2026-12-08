package com.company.policy.entity;

import java.time.LocalDateTime;

/** 正式提交当秒冻结的迟交说明及公司知会人。 */
public record PolicyLateSubmission(
        String reason,
        String submittedAt,
        String startTime,
        String recipientId,
        String recipientName) {
    public static boolean requiredAt(LocalDateTime at, LocalDateTime start) {
        return at.isAfter(start);
    }
}
