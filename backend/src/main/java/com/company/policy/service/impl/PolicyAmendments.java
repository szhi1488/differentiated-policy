package com.company.policy.service.impl;

import static com.company.policy.support.policy.PolicyFormValidation.invalid;
import static com.company.policy.support.policy.PolicyQueryValidation.offset;
import static com.company.policy.support.policy.PolicyTimes.formatTime;

import com.company.policy.common.exception.ApiException;
import com.company.policy.dto.PolicyAmendmentRequest;
import com.company.policy.entity.PolicyApply;
import com.company.policy.entity.PolicyTimeChange;
import com.company.policy.entity.UserInfo;
import com.company.policy.mapper.PolicyAmendmentMapper;
import com.company.policy.mapper.PolicyClosureMapper;
import com.company.policy.mapper.PolicyTimeChangeMapper;
import com.company.policy.mapper.UserManagementMapper;
import com.company.policy.service.CatalogAccess;
import com.company.policy.service.ExecutionNotices;
import com.company.policy.service.PolicyAmendmentService;
import com.company.policy.service.PolicyCoverageService;
import com.company.policy.service.PolicyExecutionAccess;
import com.company.policy.support.policy.PolicyAmendmentScope;
import com.company.policy.support.policy.PolicyAmendmentValues;
import com.company.policy.support.policy.PolicyConfirmation;
import com.company.policy.support.policy.PolicyFormValidation;
import com.company.policy.support.policy.PolicySnapshotCodec;
import com.company.policy.support.policy.PolicyTimes;
import com.company.policy.vo.CurrentUserResponse;
import com.company.policy.vo.PolicyAmendmentResponse.Confirmation;
import com.company.policy.vo.PolicyAmendmentResponse.FieldChange;
import com.company.policy.vo.PolicyAmendmentResponse.HistoryEntry;
import com.company.policy.vo.PolicyAmendmentResponse.Preview;
import com.company.policy.vo.PolicyAmendmentScopeView.Segment;
import com.company.policy.vo.PolicyResponse;
import com.company.policy.vo.PolicyResponse.Snapshot;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.util.ArrayList;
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
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
class PolicyAmendments implements PolicyAmendmentService {
    private final CatalogAccess accounts;
    private final FinancePolicyDetails finance;
    private final PolicyExecutionAccess access;
    private final UserManagementMapper users;
    private final PolicyClosureMapper policies;
    private final PolicyTimeChangeMapper times;
    private final PolicyAmendmentMapper amendments;
    private final PolicyExecutionHistory history;
    private final PolicyCoverageService coverage;
    private final PolicySnapshotCodec snapshots;
    private final ExecutionNotices notices;
    private final ObjectMapper json;
    private final PolicyTimes policyTimes;

    private record Edit(
            PolicyApply entry,
            Snapshot stored,
            Snapshot before,
            PolicyAmendmentValues.Result values,
            PolicyTimeChange terminal) {}

    private record Check(PolicyAmendmentScope scope, String token) {}

    @Override
    public Preview preview(
            CurrentUserResponse session, long id, PolicyAmendmentRequest body, String nonce) {
        var actor = admin(session, false);
        var edit = edit(actor, id, body, false);
        var at = policyTimes.now();
        var check = check(actor, edit, at, nonce);
        return new Preview(
                check.token(),
                formatTime(at),
                check.scope().segments(),
                check.scope().executionNotice());
    }

    @Override
    public Confirmation confirm(
            CurrentUserResponse session, long id, PolicyAmendmentRequest body, String nonce) {
        var actor = admin(session, false);
        var edit = edit(actor, id, body, false);
        var at = policyTimes.now();
        var check = check(actor, edit, at, nonce);
        var confirmed = select(check, body);
        return new Confirmation(
                finalToken(nonce, check, confirmed),
                formatTime(at),
                confirmed.segments(),
                check.scope().executionNotice());
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void save(
            CurrentUserResponse session,
            long id,
            PolicyAmendmentRequest body,
            String key,
            String nonce) {
        var actor = admin(session, true);
        validateKey(key);
        if (body == null) throw invalid("请填写修改内容。");
        var requestHash = PolicyConfirmation.fingerprint(json, List.of(id, body));
        var previous = times.byRequest(actor.getTenantKey(), actor.getId(), key);
        if (!previous.isEmpty()) {
            var saved = previous.get(0);
            if (previous.size() == 1
                    && "AMEND".equals(saved.getDirection())
                    && saved.getPolicyId() == id
                    && requestHash.equals(saved.getRequestHash())) return;
            throw conflict("POLICY_IDEMPOTENCY_CONFLICT", "该提交标识已用于另一笔修改。");
        }
        var edit = edit(actor, id, body, true);
        var at = policyTimes.now();
        PolicyAmendmentScope.Confirmed confirmed = null;
        if (edit.values().timeChanged()) {
            var check = check(actor, edit, at, nonce);
            confirmed = select(check, body);
            if (!finalToken(nonce, check, confirmed).equals(body.confirmationToken()))
                throw reconfirm();
        } else if (body.scopeToken() != null
                || body.confirmationToken() != null
                || (body.selections() != null && !body.selections().isEmpty())) {
            throw invalid("只调整补贴数据时请直接保存。");
        }
        var entry = edit.entry();
        var revised = edit.values().snapshot();
        var start = PolicyFormValidation.time(revised.form().startTime());
        var end = PolicyFormValidation.time(revised.form().endTime());
        boolean changeTime = confirmed != null;
        // 单改金额时沿用原执行快照的基础时段。独立延期的各段仍由该笔延期的选择决定。
        var stored =
                changeTime
                        ? revised
                        : revised.withPeriod(
                                edit.stored().form().startTime(), edit.stored().form().endTime());
        var tenant = actor.getTenantKey();
        var row =
                new PolicyAmendmentMapper.Write(
                        id,
                        tenant,
                        entry.getCurrentVersion(),
                        entry.getRecordVersion() + 1,
                        actor.getId(),
                        actor.getName(),
                        at,
                        key,
                        requestHash,
                        changeTime ? amendments.precedingExtension(tenant, at) : 0,
                        snapshots.write(stored),
                        encode(edit.values().changes()),
                        changeTime ? start : null,
                        changeTime ? end : null,
                        changeTime ? encode(confirmed.segments()) : "[]",
                        changeTime ? encode(confirmed.consent()) : null);
        // 名义起止保存在修改记录。主表表示实际执行，随单终止仍限制最后一秒。
        var actualStart = entry.getStartTime();
        var actualEnd = entry.getEndTime();
        var stop = edit.terminal();
        if (changeTime && (stop == null || "TERMINATE".equals(stop.getDirection()))) {
            actualEnd =
                    stop != null && stop.getActualEnd().isBefore(end) ? stop.getActualEnd() : end;
            actualStart = start.isAfter(actualEnd) ? actualEnd.plusSeconds(1) : start;
        }
        if (amendments.overwrite(
                                tenant,
                                id,
                                entry.getCurrentVersion(),
                                entry.getRecordVersion(),
                                actualStart,
                                actualEnd,
                                encode(revised.form().goodsForm()),
                                at)
                        != 1
                || amendments.insert(row) != 1) throw stale();
        finance.refresh(tenant, List.of(id), at);
        if (changeTime && stop == null) notices.policyAmended(tenant, id, at);
    }

    @Override
    public PolicyResponse.Page<HistoryEntry> records(
            CurrentUserResponse session, long id, int version, int page, int size) {
        var tenant = admin(session, false).getTenantKey();
        var offset = offset(page, size);
        if (policies.approvedRound(tenant, id, version) == null) throw missing();
        var total = amendments.count(tenant, id, version);
        var rows =
                offset >= total
                        ? List.<HistoryEntry>of()
                        : amendments.entries(tenant, id, version, size, offset).stream()
                                .map(
                                        r ->
                                                new HistoryEntry(
                                                        Long.toString(r.id()),
                                                        version,
                                                        r.actorName(),
                                                        formatTime(r.changedAt()),
                                                        readList(
                                                                r.changesJson(), FieldChange.class),
                                                        readList(r.segmentsJson(), Segment.class)))
                                .toList();
        return new PolicyResponse.Page<>(rows, total, page, size);
    }

    private UserInfo admin(CurrentUserResponse session, boolean lock) {
        var actor = accounts.requireActive(session);
        if (lock) {
            access.lockAssignments(actor);
            users.lockUser(actor.getTenantKey(), actor.getId());
            actor = accounts.requireActive(session);
        }
        if (!access.brands(actor).all())
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    "POLICY_AMENDMENT_FORBIDDEN",
                    "仅本企业有效的系统管理员可修改已批政策或查看修改记录。");
        return actor;
    }

    private Edit edit(UserInfo actor, long id, PolicyAmendmentRequest body, boolean lock) {
        if (body == null
                || body.recordVersion() == null
                || body.recordVersion() < 1
                || body.submissionVersion() == null
                || body.submissionVersion() < 1) throw invalid("请提供政策当前版本和审核轮次。");
        var tenant = actor.getTenantKey();
        var entry = policies.submitted(tenant, id);
        if (entry == null) throw missing();
        checkVersion(entry, body);
        var log = policies.approvedRound(tenant, id, entry.getCurrentVersion());
        if (log == null) throw stale();
        var stored = snapshots.read(log.getSnapshotData());
        if (!Long.toString(id).equals(stored.id())
                || stored.submissionVersion() != entry.getCurrentVersion()) throw stale();
        PolicySnapshotCodec.requireReplayableCards(stored);
        if (lock) {
            coverage.lockScope(entry, stored.form(), List.of());
            entry = times.original(tenant, id);
            checkVersion(entry, body);
        }
        var period =
                history.amendmentPeriod(
                        tenant, id, entry.getCurrentVersion(), stored, entry.getEndTime());
        var result =
                PolicyAmendmentValues.apply(stored, period.startTime(), period.endTime(), body);
        return new Edit(
                entry,
                stored,
                stored.withPeriod(period.startTime(), period.endTime()),
                result,
                times.closureForRound(tenant, id, entry.getCurrentVersion()));
    }

    private Check check(UserInfo actor, Edit edit, LocalDateTime at, String nonce) {
        if (!edit.values().timeChanged()) throw invalid("开始或截止时间发生变化时才需要核对叠加范围。");
        var stop = edit.terminal();
        var scope =
                coverage.amendmentScope(
                        edit.entry(),
                        edit.before(),
                        edit.values().snapshot(),
                        stop == null ? null : stop.getDirection(),
                        stop == null ? null : stop.getActualEnd(),
                        at);
        var ids =
                scope.comparedRounds().stream()
                        .map(r -> Long.valueOf(r.policyId()))
                        .distinct()
                        .sorted()
                        .toList();
        var versions = new ArrayList<PolicyAmendmentMapper.Version>();
        for (int i = 0; i < ids.size(); i += 500)
            versions.addAll(
                    amendments.versions(
                            actor.getTenantKey(), ids.subList(i, Math.min(ids.size(), i + 500))));
        var token =
                PolicyConfirmation.fingerprint(
                        json,
                        List.of(
                                "admin-amendment-scope",
                                nonce,
                                actor.getTenantKey(),
                                actor.getId(),
                                edit.entry().getId(),
                                edit.entry().getCurrentVersion(),
                                edit.entry().getRecordVersion(),
                                edit.values().changes(),
                                scope.segments(),
                                scope.comparedRounds(),
                                versions));
        return new Check(scope, token);
    }

    private PolicyAmendmentScope.Confirmed select(Check check, PolicyAmendmentRequest body) {
        if (!check.token().equals(body.scopeToken()) || body.selections() == null)
            throw reconfirm();
        var choices =
                body.selections().stream()
                        .map(
                                s -> {
                                    if (s == null) throw invalid("请核对每个时段的选择。");
                                    return new PolicyAmendmentScope.Choice(
                                            s.key(), s.selectedPolicyIds());
                                })
                        .toList();
        return check.scope().confirm(choices);
    }

    private String finalToken(String nonce, Check check, PolicyAmendmentScope.Confirmed confirmed) {
        return PolicyConfirmation.fingerprint(
                json, List.of("admin-amendment-final", nonce, check.token(), confirmed.consent()));
    }

    private String encode(Object value) {
        return json.valueToTree(value).toString();
    }

    private <T> List<T> readList(String value, Class<T> itemType) {
        try {
            return json.readerForListOf(itemType)
                    .without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .readValue(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法读取政策修改记录。", e);
        }
    }

    private static void validateKey(String key) {
        try {
            if (key != null && UUID.fromString(key).toString().equals(key)) return;
        } catch (IllegalArgumentException ignored) {
        }
        throw invalid("修改请求需要标准 UUID 提交标识。");
    }

    private static void checkVersion(PolicyApply entry, PolicyAmendmentRequest body) {
        if (entry == null
                || !"APPROVED".equals(entry.getStatus())
                || !Objects.equals(entry.getRecordVersion(), body.recordVersion())
                || !Objects.equals(entry.getCurrentVersion(), body.submissionVersion()))
            throw stale();
    }

    private static ApiException missing() {
        return new ApiException(HttpStatus.NOT_FOUND, "POLICY_NOT_FOUND", "未找到可查阅的已批政策。");
    }

    private static ApiException stale() {
        return conflict("POLICY_VERSION_CONFLICT", "政策状态或版本已变化，请保留输入并重新核对。");
    }

    private static ApiException reconfirm() {
        return conflict("POLICY_AMENDMENT_RECONFIRM", "请重新核对叠加范围，再确认覆盖原政策。");
    }

    private static ApiException conflict(String code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message);
    }
}
