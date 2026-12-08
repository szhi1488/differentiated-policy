package com.company.policy.vo;

import static com.company.policy.support.policy.PolicyTimes.formatTime;

import com.company.policy.dto.PolicyDraftRequest;
import com.company.policy.entity.PolicyAuditLog;
import com.company.policy.entity.PolicyConsent;
import com.company.policy.entity.PolicyLateSubmission;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

public record PolicyResponse(
        String id,
        String policyCode,
        String status,
        int recordVersion,
        int submissionVersion,
        @JsonInclude(JsonInclude.Include.NON_NULL) String reviewStage) {
    public record Page<T>(List<T> items, long total, int page, int pageSize) {}

    public record AssignedPlatform(String perspective, String platformCode) {}

    @Schema(name = "PolicyApplicationSummary")
    public record Summary(
            String id,
            String policyCode,
            String status,
            int recordVersion,
            int submissionVersion,
            String perspective,
            List<String> selectedPlatforms,
            String createdAt,
            String updatedAt,
            String endTime,
            String reviewStage,
            boolean canWithdraw,
            String executionStatus) {}

    @Schema(name = "PolicyApplicationDetail")
    public record Detail(
            String id,
            String policyCode,
            String status,
            int recordVersion,
            int submissionVersion,
            String applicantName,
            PolicyDraftRequest form,
            List<ApplicantCatalogResponse> goods,
            List<PolicyConsent.EndAdjustment> endAdjustments,
            TimeHistory timeHistory,
            ExecutionClosureRecord executionClosure,
            String reviewStage,
            PolicyReviewRoundResponse.Progress reviewProgress,
            @JsonInclude(JsonInclude.Include.NON_NULL) PolicyLateSubmission lateSubmission,
            boolean canWithdraw,
            String executionStatus) {}

    public record TimeHistory(String initialEnd, String currentEnd, List<TimeChange> changes) {}

    public record ExecutionClosureRecord(
            String id,
            String action,
            String previousEnd,
            String effectiveAt,
            String handledAt,
            String actorName,
            String reason,
            String sourcePolicyCode,
            List<PolicyDraftRequest.Link> attachmentInfo) {}

    public record TimeChange(
            String id,
            String direction,
            String previousEnd,
            String requestedEnd,
            String actualEnd,
            String effectiveAt,
            String changedAt,
            String actorName,
            String reason,
            String sourcePolicyCode,
            List<PolicyDraftRequest.Link> attachmentInfo) {}

    public record Snapshot(
            String id,
            String policyCode,
            String applicantId,
            String applicantName,
            int submissionVersion,
            PolicyDraftRequest form,
            List<ApplicantCatalogResponse> goods,
            @JsonInclude(JsonInclude.Include.NON_NULL) PolicyConsent consent,
            @JsonInclude(JsonInclude.Include.NON_NULL) String sourcePolicyCode,
            @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean wholeConfigurationSelection,
            @JsonInclude(JsonInclude.Include.NON_NULL) PolicyLateSubmission lateSubmission) {
        public Snapshot(
                String id,
                String policyCode,
                String applicantId,
                String applicantName,
                int submissionVersion,
                PolicyDraftRequest form,
                List<ApplicantCatalogResponse> goods,
                PolicyConsent consent,
                String sourcePolicyCode,
                boolean wholeConfigurationSelection) {
            this(
                    id,
                    policyCode,
                    applicantId,
                    applicantName,
                    submissionVersion,
                    form,
                    goods,
                    consent,
                    sourcePolicyCode,
                    wholeConfigurationSelection,
                    null);
        }

        public Snapshot(
                String id,
                String policyCode,
                String applicantId,
                String applicantName,
                int submissionVersion,
                PolicyDraftRequest form,
                List<ApplicantCatalogResponse> goods) {
            this(
                    id,
                    policyCode,
                    applicantId,
                    applicantName,
                    submissionVersion,
                    form,
                    goods,
                    null,
                    null,
                    false);
        }

        public Snapshot(
                String id,
                String policyCode,
                String applicantId,
                String applicantName,
                int submissionVersion,
                PolicyDraftRequest form,
                List<ApplicantCatalogResponse> goods,
                PolicyConsent consent) {
            this(
                    id,
                    policyCode,
                    applicantId,
                    applicantName,
                    submissionVersion,
                    form,
                    goods,
                    consent,
                    null,
                    false);
        }

        public Snapshot withConsent(PolicyConsent value) {
            return new Snapshot(
                    id,
                    policyCode,
                    applicantId,
                    applicantName,
                    submissionVersion,
                    form,
                    goods,
                    value,
                    sourcePolicyCode,
                    wholeConfigurationSelection,
                    lateSubmission);
        }

        public Snapshot withPeriod(String start, String end) {
            if (java.util.Objects.equals(form.startTime(), start)
                    && java.util.Objects.equals(form.endTime(), end)) return this;
            var revised =
                    new PolicyDraftRequest(
                            form.recordVersion(),
                            form.perspective(),
                            form.selectedPlatforms(),
                            form.verifyType(),
                            form.sceneTypes(),
                            form.estimated(),
                            form.contentScene(),
                            start,
                            end,
                            form.specialRemark(),
                            form.attachmentInfo(),
                            form.goodsForm());
            return new Snapshot(
                    id,
                    policyCode,
                    applicantId,
                    applicantName,
                    submissionVersion,
                    revised,
                    goods,
                    consent,
                    sourcePolicyCode,
                    wholeConfigurationSelection,
                    lateSubmission);
        }

        public Snapshot withLateSubmission(PolicyLateSubmission late) {
            return new Snapshot(
                    id,
                    policyCode,
                    applicantId,
                    applicantName,
                    submissionVersion,
                    form,
                    goods,
                    consent,
                    sourcePolicyCode,
                    wholeConfigurationSelection,
                    late);
        }
    }

    public record SubmissionPreview(
            Snapshot snapshot,
            String confirmationToken,
            PolicyApplicability applicability,
            @JsonInclude(JsonInclude.Include.NON_NULL) LatePreview lateSubmission,
            @JsonInclude(JsonInclude.Include.NON_EMPTY)
                    List<PolicyDraftRequest.Choice> restoredDecisions) {}

    public record LatePreview(
            boolean required,
            boolean recipientConfigured,
            @Schema(description = "预览时已过本单申报截止秒，按原起止时间补交") boolean periodEnded) {}

    public record TimeAdjustmentPreview(
            String confirmationToken, PolicyApplicability applicability) {}

    public record AuditSummary(
            String id,
            int submissionVersion,
            String auditStatus,
            String auditorName,
            String auditComment,
            String auditTime,
            String submittedAt,
            String rejectedAtStage,
            String withdrawnByName,
            String withdrawnAt,
            String withdrawReason) {
        public static AuditSummary from(PolicyAuditLog log) {
            return new AuditSummary(
                    log.getId().toString(),
                    log.getVersion(),
                    log.getAuditStatus(),
                    log.getAuditorName(),
                    log.getAuditComment(),
                    formatTime(log.getAuditTime()),
                    formatTime(log.getCreatedAt()),
                    log.getRejectedAtStage(),
                    log.getWithdrawnByName(),
                    formatTime(log.getWithdrawnAt()),
                    log.getWithdrawReason());
        }
    }

    public record AuditDetail(
            AuditSummary log,
            Snapshot snapshot,
            PolicyReviewRoundResponse.Progress reviewProgress,
            TimeHistory timeHistory,
            ExecutionClosureRecord executionClosure) {}
}
