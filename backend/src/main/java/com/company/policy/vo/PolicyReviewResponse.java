package com.company.policy.vo;

import com.company.policy.entity.PolicyConsent;
import com.company.policy.vo.PolicyResponse.AuditSummary;
import com.company.policy.vo.PolicyResponse.Snapshot;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Map;

public final class PolicyReviewResponse {
    private PolicyReviewResponse() {}

    @Schema(name = "PolicyReviewSummary")
    public record Summary(
            String id,
            String policyCode,
            String applicant,
            String perspective,
            List<String> platforms,
            String verifyType,
            List<String> sceneTypes,
            String submittedAt,
            String status,
            Integer recordVersion,
            int submissionVersion,
            boolean reviewable,
            String reviewStage,
            String productReviewerName,
            String productReviewedAt,
            String executionStatus,
            String executionAction) {}

    @Schema(name = "PolicyReviewPage", description = "审核台账的当前页和状态计数")
    public record Page(
            List<Summary> items,
            @Schema(description = "当前状态页签和筛选范围内的记录总数") long total,
            int page,
            int pageSize,
            @Schema(description = "在可见范围及其他筛选条件下按状态统计，有记录的状态才返回") Map<String, Long> counts) {}

    @Schema(name = "PolicyReviewDetail")
    public record Detail(
            Summary policy,
            Snapshot snapshot,
            AuditSummary audit,
            PolicyResponse.TimeHistory timeHistory,
            PolicyResponse.ExecutionClosureRecord executionClosure,
            boolean canAmend,
            AmendmentPeriod amendmentPeriod) {}

    public record AmendmentPeriod(String startTime, String endTime) {}

    public record Review(
            String id,
            String status,
            int recordVersion,
            int submissionVersion,
            String reviewTime,
            String reviewStage) {}

    public record Winner(
            String id,
            String policyCode,
            String auditLogId,
            int submissionVersion,
            String submittedAt,
            String effectiveFrom) {}

    public record Applied(
            Winner winner, Snapshot snapshot, List<PolicyApplicability.Selection> selections) {}

    public record Effective(String at, List<Applied> policies) {}

    public record ExecutionClosure(
            String policyId,
            String policyCode,
            String reason,
            String action,
            String effectiveAt,
            List<PolicyClosurePreview.Impact> impacts) {}

    public record OverridePreview(
            PolicyApplicability applicability,
            PolicyConsent consent,
            boolean requiresResubmission,
            String nextAction,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<ExecutionClosure> executionClosures,
            @JsonInclude(JsonInclude.Include.NON_NULL) String closureConfirmationToken) {
        public OverridePreview(
                PolicyApplicability applicability,
                PolicyConsent consent,
                boolean requiresResubmission,
                String nextAction) {
            this(applicability, consent, requiresResubmission, nextAction, List.of(), null);
        }
    }
}
