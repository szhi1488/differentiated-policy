package com.company.policy.service.impl;

import static com.company.policy.support.policy.PolicyFormValidation.invalid;
import static com.company.policy.support.policy.PolicyTimes.formatTime;

import com.company.policy.common.exception.ApiException;
import com.company.policy.dto.PolicyClosureRequest;
import com.company.policy.entity.PolicyApply;
import com.company.policy.entity.PolicyAuditLog;
import com.company.policy.entity.PolicyConsent;
import com.company.policy.entity.PolicyTimeChange;
import com.company.policy.entity.UserInfo;
import com.company.policy.mapper.PolicyClosureMapper;
import com.company.policy.mapper.PolicyTimeChangeMapper;
import com.company.policy.service.CatalogAccess;
import com.company.policy.service.ExecutionNotices;
import com.company.policy.service.PolicyCoverageService;
import com.company.policy.service.PolicyExecutionAccess;
import com.company.policy.service.PolicyExecutionClosure;
import com.company.policy.support.policy.PolicyConfirmation;
import com.company.policy.support.policy.PolicyFormValidation;
import com.company.policy.support.policy.PolicySnapshotCodec;
import com.company.policy.support.policy.PolicyTimes;
import com.company.policy.vo.CurrentUserResponse;
import com.company.policy.vo.PolicyClosurePreview;
import com.company.policy.vo.PolicyResponse.Snapshot;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
class PolicyExecutionClosureImpl implements PolicyExecutionClosure {
    private final CatalogAccess accounts;
    private final PolicyExecutionAccess access;
    private final PolicyClosureMapper policies;
    private final PolicyTimeChangeMapper history;
    private final PolicySnapshotCodec snapshots;
    private final PolicyCoverageService coverage;
    private final ExecutionNotices notices;
    private final ObjectMapper json;
    private final PolicyTimes policyTimes;
    private final FinancePolicyDetails finance;

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PolicyClosurePreview preview(
            CurrentUserResponse session, long id, PolicyClosureRequest.Preview request) {
        var actor = accounts.requireActive(session);
        var entry = submitted(actor, id);
        if (!access.canManage(actor, entry.getBrandId())) throw PolicyExecutionAccess.forbidden();
        validateVersions(request.recordVersion(), request.submissionVersion());
        checkVersion(entry, request.recordVersion(), request.submissionVersion());
        var snapshot = approved(entry).snapshot();
        cancellableFrom(entry, snapshot);
        var projection = coverage.closure(entry, snapshot, policyTimes.now());
        if (projection.firstEffectiveAt() == null || projection.impacts().isEmpty())
            throw noPeriod();
        return new PolicyClosurePreview(
                "CANCEL",
                entry.getRecordVersion(),
                entry.getCurrentVersion(),
                formatTime(projection.firstEffectiveAt()),
                projection.impacts());
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void cancel(
            CurrentUserResponse session, long id, PolicyClosureRequest request, String key) {
        var initial = submitted(accounts.requireActive(session), id);
        access.requireAndLock(session, initial.getBrandId());
        var actor = accounts.requireActive(session);
        validateVersions(request.recordVersion(), request.submissionVersion());
        var reason = request.reason() == null ? "" : request.reason().strip();
        if (reason.isBlank() || reason.codePointCount(0, reason.length()) > 512)
            throw invalid("请填写 1 至 512 字的撤销原因。");
        validateKey(key);
        var hash =
                PolicyConfirmation.fingerprint(
                        json,
                        List.of(
                                "close-execution",
                                id,
                                request.recordVersion(),
                                request.submissionVersion(),
                                reason));
        var previous = history.byRequest(actor.getTenantKey(), actor.getId(), key);
        if (!previous.isEmpty()) {
            if (previous.size() == 1
                    && previous.get(0).getPolicyId() == id
                    && "CANCEL".equals(previous.get(0).getDirection())
                    && hash.equals(previous.get(0).getRequestHash())) return;
            throw new ApiException(
                    HttpStatus.CONFLICT, "POLICY_IDEMPOTENCY_CONFLICT", "该提交标识已用于其他办理请求。");
        }

        checkVersion(initial, request.recordVersion(), request.submissionVersion());
        var round = approved(initial);
        // 终审、独立改期与随单改期均先按机型 ID 加锁，再锁目标原单。
        coverage.lockScope(initial, round.snapshot().form(), List.of());
        var entry = history.original(actor.getTenantKey(), id);
        checkVersion(entry, request.recordVersion(), request.submissionVersion());
        if (!Objects.equals(entry.getBrandId(), initial.getBrandId())) throw changed();
        var effective = cancellableFrom(entry, round.snapshot());
        save(actor, entry, round.log(), effective, policyTimes.now(), reason, key, hash);
    }

    private PolicyApply submitted(UserInfo actor, long id) {
        var entry = policies.submitted(actor.getTenantKey(), id);
        if (entry == null || entry.getBrandId() == null)
            throw new ApiException(HttpStatus.NOT_FOUND, "POLICY_NOT_FOUND", "未找到本企业的正式提交记录。");
        return entry;
    }

    private record Approved(PolicyAuditLog log, Snapshot snapshot) {}

    private Approved approved(PolicyApply entry) {
        var log =
                policies.approvedRound(
                        entry.getTenantKey(), entry.getId(), entry.getCurrentVersion());
        if (log == null || log.getAuditTime() == null) throw versionConflict();
        try {
            var snapshot = snapshots.read(log.getSnapshotData());
            if (!entry.getId().toString().equals(snapshot.id())
                    || entry.getCurrentVersion() != snapshot.submissionVersion()
                    || !entry.getChannelType().equals(snapshot.form().perspective()))
                throw changed();
            PolicySnapshotCodec.requireReplayableCards(snapshot);
            return new Approved(log, snapshot);
        } catch (IllegalStateException | NullPointerException malformed) {
            throw changed();
        }
    }

    private LocalDateTime cancellableFrom(PolicyApply entry, Snapshot snapshot) {
        if (history.closed(entry.getTenantKey(), entry.getId(), entry.getCurrentVersion()))
            throw new ApiException(
                    HttpStatus.CONFLICT, "POLICY_EXECUTION_CLOSED", "这张政策已撤销或终止，请查看办理记录。");
        var start = PolicyFormValidation.time(snapshot.form().startTime());
        if (start == null || entry.getEndTime() == null || entry.getEndTime().isBefore(start))
            throw noPeriod();
        return start;
    }

    private void save(
            UserInfo actor,
            PolicyApply entry,
            PolicyAuditLog log,
            LocalDateTime effective,
            LocalDateTime confirmedAt,
            String reason,
            String key,
            String hash) {
        var end = effective.minusSeconds(1);
        var row = new PolicyTimeChange();
        row.setTenantKey(entry.getTenantKey());
        row.setPolicyId(entry.getId());
        row.setAuditLogId(log.getId());
        row.setPolicyVersion(entry.getCurrentVersion());
        row.setAfterRecordVersion(entry.getRecordVersion() + 1);
        row.setDirection("CANCEL");
        row.setPreviousEnd(entry.getEndTime());
        row.setRequestedEnd(end);
        row.setActualEnd(end);
        row.setEffectiveAt(effective);
        row.setChangedAt(confirmedAt);
        row.setReason(reason);
        row.setActorId(actor.getId());
        row.setActorName(actor.getName());
        row.setRequestKey(key);
        row.setRequestHash(hash);
        row.setAttachmentJson("[]");
        row.setConsentJson(json.valueToTree(new PolicyConsent(4, List.of(), List.of())).toString());
        if (history.updateEnd(
                                entry.getTenantKey(),
                                entry.getId(),
                                entry.getRecordVersion(),
                                entry.getEndTime(),
                                end,
                                confirmedAt)
                        != 1
                || history.insertClosure(row) != 1) throw versionConflict();
        finance.refresh(actor.getTenantKey(), List.of(entry.getId()), confirmedAt);
        notices.timeAdjusted(row);
    }

    private static void validateVersions(Integer record, Integer round) {
        if (record == null || record < 1 || round == null || round < 1)
            throw invalid("请提供有效的记录版本和提交轮次。");
    }

    private static void checkVersion(PolicyApply entry, int record, int round) {
        if (entry == null
                || !"APPROVED".equals(entry.getStatus())
                || entry.getRecordVersion() != record
                || entry.getCurrentVersion() != round) throw versionConflict();
    }

    private static void validateKey(String key) {
        try {
            if (key != null && UUID.fromString(key).toString().equals(key)) return;
        } catch (IllegalArgumentException invalidKey) {
            // 非标准 UUID 统一返回输入错误。
        }
        throw invalid("撤销的提交标识须为标准 UUID。");
    }

    private static ApiException versionConflict() {
        return new ApiException(
                HttpStatus.CONFLICT, "POLICY_VERSION_CONFLICT", "政策状态或版本已变化，请保留原因并重新核对。");
    }

    private static ApiException noPeriod() {
        return new ApiException(
                HttpStatus.CONFLICT, "POLICY_NO_EFFECTIVE_PERIOD", "这张政策没有可撤销的执行时段。");
    }

    private static ApiException changed() {
        return new ApiException(
                HttpStatus.CONFLICT, "POLICY_COVERAGE_CHANGED", "该轮政策的品牌或快照资料已变化，请保留原因并重新核对。");
    }
}
