package com.company.policy.service.impl;

import static com.company.policy.support.policy.PolicyFormValidation.entries;
import static com.company.policy.support.policy.PolicyTimes.formatTime;

import com.company.policy.common.exception.ApiException;
import com.company.policy.dto.PolicyDraftRequest;
import com.company.policy.dto.PolicyListQuery;
import com.company.policy.entity.PolicyApply;
import com.company.policy.entity.PolicyConsent.EndAdjustment;
import com.company.policy.entity.PolicyLateSubmission;
import com.company.policy.mapper.PlatformPolicyMapper;
import com.company.policy.mapper.PolicyApplyMapper;
import com.company.policy.service.CatalogAccess;
import com.company.policy.service.PolicyApplyQueryService;
import com.company.policy.support.policy.PolicyExecutionState;
import com.company.policy.support.policy.PolicyNumber;
import com.company.policy.support.policy.PolicyQueryValidation;
import com.company.policy.support.policy.PolicySnapshotCodec;
import com.company.policy.support.policy.PolicyTimes;
import com.company.policy.vo.ApplicantCatalogResponse;
import com.company.policy.vo.CurrentUserResponse;
import com.company.policy.vo.PolicyResponse.AuditDetail;
import com.company.policy.vo.PolicyResponse.AuditSummary;
import com.company.policy.vo.PolicyResponse.Detail;
import com.company.policy.vo.PolicyResponse.Page;
import com.company.policy.vo.PolicyResponse.Summary;
import java.time.LocalDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
class PolicyApplyQueryServiceImpl implements PolicyApplyQueryService {
    private final CatalogAccess access;
    private final PolicyApplyMapper policies;
    private final PlatformPolicyMapper sharedPolicies;
    private final PolicyDraftReader drafts;
    private final PolicySnapshotCodec snapshots;
    private final PolicyExecutionHistory history;
    private final PolicyReviewProgressReader progress;
    private final PolicyTimes policyTimes;

    @Override
    public Detail detail(CurrentUserResponse session, long id) {
        var entry = drafts.owned(access.requireApplicant(session), id);
        PolicyDraftRequest form;
        PolicyDraftRequest filed;
        List<ApplicantCatalogResponse> goods;
        List<EndAdjustment> endAdjustments = List.of();
        PolicyLateSubmission late = null;
        if (PolicyDraftReader.editable(entry)) {
            form = drafts.readForm(entry);
            filed = form;
            if (entry.getCurrentVersion() > 0) {
                var last =
                        snapshots.read(
                                policies.findSnapshot(
                                        id, entry.getTenantKey(), entry.getCurrentVersion()));
                if (last.consent() != null) endAdjustments = last.consent().endAdjustments();
                late = last.lateSubmission();
            }
            var ids = PolicyDraftReader.targetIds(form);
            var current = drafts.readGoods(ids);
            goods = ids.stream().filter(current::containsKey).map(current::get).toList();
        } else {
            var signed =
                    snapshots.read(
                            policies.findSnapshot(
                                    id, entry.getTenantKey(), entry.getCurrentVersion()));
            filed = signed.form();
            var snapshot =
                    "APPROVED".equals(entry.getStatus())
                            ? history.executionSnapshot(
                                    entry.getTenantKey(), id, entry.getCurrentVersion(), signed)
                            : signed;
            if (snapshot.consent() != null) endAdjustments = snapshot.consent().endAdjustments();
            late = snapshot.lateSubmission();
            form = snapshot.form();
            goods = snapshot.goods();
        }
        var execution =
                history.read(
                        entry.getTenantKey(),
                        id,
                        entry.getCurrentVersion(),
                        entry.getStatus(),
                        filed);
        return new Detail(
                Long.toString(id),
                PolicyNumber.format(entry.getId()),
                entry.getStatus(),
                entry.getRecordVersion(),
                entry.getCurrentVersion(),
                entry.getApplicantName(),
                form,
                goods,
                endAdjustments,
                execution.timeHistory(),
                execution.executionClosure(),
                entry.getReviewStage(),
                entry.getCurrentVersion() > 0
                        ? progress.read(entry.getTenantKey(), id, entry.getCurrentVersion())
                        : null,
                late,
                entry.isCanWithdraw(),
                PolicyExecutionState.periodStatus(entry, policyTimes.now()));
    }

    @Override
    public Page<Summary> mine(CurrentUserResponse session, PolicyListQuery query) {
        var owner = access.requireApplicant(session);
        long offset = query.validatedOffset();
        var asOf = policyTimes.now();
        long total = policies.countMine(owner.getTenantKey(), owner.getId(), query);
        var items =
                offset >= total
                        ? List.<Summary>of()
                        : policies
                                .listMine(owner.getTenantKey(), owner.getId(), query, offset)
                                .stream()
                                .map(entry -> summary(entry, asOf))
                                .toList();
        return new Page<>(items, total, query.page(), query.pageSize());
    }

    @Override
    public Page<AuditSummary> auditLogs(
            CurrentUserResponse session, long id, int page, int pageSize) {
        var entry = drafts.owned(access.requireApplicant(session), id);
        long offset = PolicyQueryValidation.offset(page, pageSize);
        long total = policies.countAuditLogs(id, entry.getTenantKey());
        var items =
                offset >= total
                        ? List.<AuditSummary>of()
                        : policies
                                .listAuditLogs(id, entry.getTenantKey(), pageSize, offset)
                                .stream()
                                .map(AuditSummary::from)
                                .toList();
        return new Page<>(items, total, page, pageSize);
    }

    @Override
    public AuditDetail auditDetail(CurrentUserResponse session, long id, long logId) {
        var entry = drafts.owned(access.requireApplicant(session), id);
        var log = policies.findAuditLog(id, entry.getTenantKey(), logId);
        if (log == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "POLICY_AUDIT_NOT_FOUND", "未找到该轮提交记录。");
        }
        var snapshot = snapshots.read(log.getSnapshotData());
        var execution =
                history.read(
                        entry.getTenantKey(),
                        id,
                        log.getVersion(),
                        log.getAuditStatus(),
                        snapshot.form());
        return new AuditDetail(
                AuditSummary.from(log),
                snapshot,
                progress.read(entry.getTenantKey(), id, log.getVersion()),
                execution.timeHistory(),
                execution.executionClosure());
    }

    private Summary summary(PolicyApply entry, LocalDateTime asOf) {
        return new Summary(
                entry.getId().toString(),
                PolicyNumber.format(entry.getId()),
                entry.getStatus(),
                entry.getRecordVersion(),
                entry.getCurrentVersion(),
                entry.getChannelType(),
                entries(drafts.platforms(entry.getPlatforms())),
                formatTime(entry.getCreatedAt()),
                formatTime(entry.getUpdatedAt()),
                formatTime(entry.getEndTime()),
                entry.getReviewStage(),
                entry.isCanWithdraw(),
                PolicyExecutionState.periodStatus(entry, asOf));
    }

    @Override
    public Page<Summary> shared(CurrentUserResponse session, PolicyListQuery query) {
        var reader = access.requirePermission(session, "policy.read.platform_submitted");
        long offset = query.validatedOffset();
        var tenant = reader.getTenantKey();
        var asOf = policyTimes.now();
        long total = sharedPolicies.count(tenant, reader.getId(), query);
        var items =
                offset >= total
                        ? List.<Summary>of()
                        : sharedPolicies.list(tenant, reader.getId(), query, offset).stream()
                                .map(row -> sharedSummary(row, asOf))
                                .toList();
        return new Page<>(items, total, query.page(), query.pageSize());
    }

    private Summary sharedSummary(PlatformPolicyMapper.ListRow row, LocalDateTime asOf) {
        return new Summary(
                Long.toString(row.id()),
                PolicyNumber.format(row.id()),
                row.status(),
                row.recordVersion(),
                row.version(),
                row.perspective(),
                drafts.platforms(row.platforms()),
                formatTime(row.createdAt()),
                formatTime(row.updatedAt()),
                row.effectiveEnd() == null ? row.submittedEnd() : formatTime(row.effectiveEnd()),
                row.stage(),
                false,
                PolicyExecutionState.periodStatus(
                        row.executionFrom(), row.effectiveEnd(), row.executionDirection(), asOf));
    }

    @Override
    public Detail sharedDetail(CurrentUserResponse session, long id) {
        var reader = access.requirePermission(session, "policy.read.platform_submitted");
        var row = sharedPolicies.current(reader.getTenantKey(), reader.getId(), id);
        if (row == null)
            throw new ApiException(HttpStatus.NOT_FOUND, "POLICY_NOT_FOUND", "未找到可查阅的平台政策。");
        var signed = snapshots.read(row.snapshotData());
        var snapshot =
                "APPROVED".equals(row.status())
                        ? history.executionSnapshot(
                                reader.getTenantKey(), id, row.version(), signed)
                        : signed;
        var execution =
                history.read(reader.getTenantKey(), id, row.version(), row.status(), signed.form());
        return new Detail(
                snapshot.id(),
                snapshot.policyCode(),
                row.status(),
                row.recordVersion(),
                row.version(),
                snapshot.applicantName(),
                snapshot.form(),
                snapshot.goods(),
                snapshot.consent() == null ? List.of() : snapshot.consent().endAdjustments(),
                execution.timeHistory(),
                execution.executionClosure(),
                row.stage(),
                progress.read(reader.getTenantKey(), id, row.version()),
                snapshot.lateSubmission(),
                false,
                PolicyExecutionState.periodStatus(
                        row.executionFrom(),
                        row.effectiveEnd(),
                        row.executionDirection(),
                        policyTimes.now()));
    }
}
