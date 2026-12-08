package com.company.policy.service.impl;

import static com.company.policy.support.policy.PolicyTimes.formatTime;

import com.company.policy.dto.PolicyDraftRequest;
import com.company.policy.dto.PolicyDraftRequest.Link;
import com.company.policy.entity.PolicyTimeChange;
import com.company.policy.mapper.PolicyAmendmentMapper;
import com.company.policy.mapper.PolicyTimeChangeMapper;
import com.company.policy.support.policy.PolicyFormValidation;
import com.company.policy.support.policy.PolicyNumber;
import com.company.policy.support.policy.PolicySnapshotCodec;
import com.company.policy.vo.PolicyResponse.ExecutionClosureRecord;
import com.company.policy.vo.PolicyResponse.Snapshot;
import com.company.policy.vo.PolicyResponse.TimeChange;
import com.company.policy.vo.PolicyResponse.TimeHistory;
import com.company.policy.vo.PolicyReviewResponse.AmendmentPeriod;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
class PolicyExecutionHistory {
    private final PolicyTimeChangeMapper changes;
    private final PolicyAmendmentMapper amendments;
    private final PolicySnapshotCodec snapshots;
    private final ObjectMapper json;

    record History(TimeHistory timeHistory, ExecutionClosureRecord executionClosure) {}

    Snapshot executionSnapshot(String tenant, long id, int version, Snapshot signed) {
        var latest = amendments.latestSnapshot(tenant, id, version);
        return latest == null ? signed : snapshots.read(latest);
    }

    AmendmentPeriod amendmentPeriod(
            String tenant, long id, int version, Snapshot execution, LocalDateTime currentEnd) {
        var closure = changes.closureForRound(tenant, id, version);
        if (closure != null) {
            // 撤销或终止已截断主表截止；编辑显示办理前原定截止，之后改过时段则显示最新申报值。
            var period = amendments.lastPeriod(tenant, id, version);
            currentEnd =
                    period != null && period.afterRecordVersion() > closure.getAfterRecordVersion()
                            ? period.periodEnd()
                            : closure.getPreviousEnd();
        }
        return new AmendmentPeriod(execution.form().startTime(), formatTime(currentEnd));
    }

    /** 在详情的读事务内按获批轮次分别读取两类记录。终止当秒的前一秒是最后有效秒。 */
    History read(
            String tenant, long policyId, int version, String status, PolicyDraftRequest form) {
        if (!"APPROVED".equals(status)) return new History(null, null);
        var rows = changes.history(tenant, policyId, version);
        var latest = rows.isEmpty() ? null : rows.get(0);
        var period = amendments.lastPeriod(tenant, policyId, version);
        var end =
                latest == null ? PolicyFormValidation.time(form.endTime()) : latest.getActualEnd();
        if (period != null
                && (latest == null || period.afterRecordVersion() > latest.getAfterRecordVersion()))
            end = period.periodEnd();
        var closure = changes.closureForRound(tenant, policyId, version);
        if (closure != null
                && ("CANCEL".equals(closure.getDirection())
                        || closure.getActualEnd().isBefore(end))) end = closure.getActualEnd();
        return new History(
                new TimeHistory(
                        form.endTime(),
                        formatTime(end),
                        rows.stream().map(this::describe).toList()),
                closure == null ? null : describeClosure(closure));
    }

    private TimeChange describe(PolicyTimeChange row) {
        return new TimeChange(
                row.getId().toString(),
                row.getDirection(),
                formatTime(row.getPreviousEnd()),
                formatTime(row.getRequestedEnd()),
                formatTime(row.getActualEnd()),
                formatTime(row.getEffectiveAt()),
                formatTime(row.getChangedAt()),
                row.getActorName(),
                row.getReason(),
                sourcePolicyCode(row),
                files(row));
    }

    private ExecutionClosureRecord describeClosure(PolicyTimeChange row) {
        return new ExecutionClosureRecord(
                row.getId().toString(),
                row.getDirection(),
                formatTime(row.getPreviousEnd()),
                formatTime(row.getEffectiveAt()),
                formatTime(row.getChangedAt()),
                row.getActorName(),
                row.getReason(),
                sourcePolicyCode(row),
                files(row));
    }

    private String sourcePolicyCode(PolicyTimeChange row) {
        return row.getSourcePolicyId() == null
                ? null
                : PolicyNumber.format(row.getSourcePolicyId());
    }

    private List<Link> files(PolicyTimeChange row) {
        try {
            return json.readValue(row.getAttachmentJson(), new TypeReference<List<Link>>() {});
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法读取政策执行记录的证明文件。", e);
        }
    }
}
