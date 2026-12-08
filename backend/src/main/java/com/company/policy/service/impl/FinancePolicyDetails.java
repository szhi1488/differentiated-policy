package com.company.policy.service.impl;

import com.company.policy.common.exception.ApiException;
import com.company.policy.mapper.FinancePolicyMapper;
import com.company.policy.mapper.FinancePolicyMapper.Approved;
import com.company.policy.mapper.PolicyReviewMapper;
import com.company.policy.service.PolicyCoverageService;
import com.company.policy.support.policy.FinanceDetailsChanged;
import com.company.policy.support.policy.FinancePolicyProjection;
import com.company.policy.support.policy.FinancePolicyRow;
import com.company.policy.support.policy.PolicyFormValidation;
import com.company.policy.support.policy.PolicyNumber;
import com.company.policy.support.policy.PolicySnapshotCodec;
import com.company.policy.vo.PolicyApplicability.Scope;
import com.company.policy.vo.PolicyResponse.Snapshot;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 调用方已持有企业审核设置锁。终审和后续执行变更在同一业务事务中发布完整的实际采用时段。 */
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
class FinancePolicyDetails {
    private static final int BATCH = 250;
    private static final TypeReference<Map<String, String>> NAMES = new TypeReference<>() {};
    private final FinancePolicyMapper finance;
    private final PolicyReviewMapper reviews;
    private final PolicySnapshotCodec snapshots;
    private final PolicyCoverageService coverage;
    private final ObjectMapper json;
    private final ApplicationEventPublisher events;

    void freezeNames(String tenant, long id, int version, Snapshot snapshot) {
        var ids = PolicyDraftReader.targetIds(snapshot.form());
        var names = new LinkedHashMap<String, String>();
        for (int i = 0; i < ids.size(); i += BATCH) {
            var batch = ids.subList(i, Math.min(i + BATCH, ids.size()));
            for (var goods : finance.lockNames(batch)) {
                if (goods.policyName() == null || goods.policyName().isBlank())
                    throw missingName(goods.id());
                names.put(Long.toString(goods.id()), goods.policyName());
            }
            for (long goodsId : batch)
                if (!names.containsKey(Long.toString(goodsId))) throw missingName(goodsId);
        }
        try {
            String evidence = finance.approvalEvidence(tenant, id, version);
            if (evidence == null || !(json.readTree(evidence) instanceof ObjectNode route))
                throw invalidRound();
            route.set("financePolicyNames", json.valueToTree(names));
            if (finance.freezeNames(tenant, id, version, json.writeValueAsString(route)) != 1)
                throw invalidRound();
        } catch (JsonProcessingException e) {
            throw invalidRound();
        }
    }

    void refresh(String tenant, Collection<Long> changed, LocalDateTime at) {
        if (changed.isEmpty()) return;
        // 同商品、平台、渠道上的旧单也可能被替换或恢复。计算它们的其他商品时再带入相交单，但只重写受影响单号。
        var affected = new LinkedHashSet<>(withNeighbours(tenant, changed));
        var context = withNeighbours(tenant, affected);
        var rounds = new ArrayList<Approved>();
        for (int i = 0; i < context.size(); i += BATCH)
            rounds.addAll(
                    finance.approved(
                            tenant, context.subList(i, Math.min(i + BATCH, context.size()))));
        if (rounds.size() != context.size()) throw invalidRound();
        var targets = rounds.stream().filter(r -> affected.contains(r.policyId())).toList();
        var source = targetSnapshots(tenant, targets, at);
        var tracks =
                coverage.financeTracks(
                        tenant,
                        scopesOf(source.values()),
                        rounds.stream().map(Approved::auditId).toList(),
                        at);
        var rows = FinancePolicyProjection.rows(tracks, source, frozenNames(targets), at);
        replace(targets, rows);
        events.publishEvent(
                new FinanceDetailsChanged(
                        tenant, targets.stream().map(Approved::policyId).toList()));
    }

    private Map<String, Snapshot> targetSnapshots(
            String tenant, List<Approved> targets, LocalDateTime at) {
        var auditIds = targets.stream().map(Approved::auditId).toList();
        var source = new LinkedHashMap<String, Snapshot>();
        for (int i = 0; i < auditIds.size(); i += BATCH) {
            var batch = auditIds.subList(i, Math.min(i + BATCH, auditIds.size()));
            for (var log : reviews.coverageSnapshotsAt(tenant, batch, at)) {
                var snapshot = snapshots.read(log.getSnapshotData());
                if (!Long.toString(log.getPolicyId()).equals(snapshot.id())
                        || !PolicyNumber.format(log.getPolicyId()).equals(snapshot.policyCode())
                        || log.getVersion() != snapshot.submissionVersion()) throw invalidRound();
                source.put(log.getId().toString(), snapshot);
            }
        }
        if (source.size() != targets.size()) throw invalidRound();
        return source;
    }

    private static List<Scope> scopesOf(Collection<Snapshot> source) {
        var scopes = new LinkedHashSet<Scope>();
        for (var snapshot : source)
            for (var card : snapshot.form().goodsForm().cards())
                for (var assignment : card.platformAssignments())
                    for (var target : card.targets())
                        scopes.add(
                                Scope.forGoods(
                                        snapshot.form().perspective(),
                                        assignment.platformCode(),
                                        PolicyFormValidation.id(target.goodsId())));
        return List.copyOf(scopes);
    }

    private Map<String, Map<String, String>> frozenNames(List<Approved> targets) {
        var names = new LinkedHashMap<String, Map<String, String>>();
        for (var target : targets) {
            try {
                names.put(
                        Long.toString(target.auditId()),
                        target.namesJson() == null
                                ? Map.of()
                                : json.readValue(target.namesJson(), NAMES));
            } catch (JsonProcessingException e) {
                throw invalidRound();
            }
        }
        return names;
    }

    private void replace(List<Approved> targets, List<FinancePolicyRow> rows) {
        var codes = targets.stream().map(r -> PolicyNumber.format(r.policyId())).toList();
        for (int i = 0; i < codes.size(); i += BATCH)
            finance.deleteDetails(codes.subList(i, Math.min(i + BATCH, codes.size())));
        for (int i = 0; i < rows.size(); i += BATCH) {
            var batch = rows.subList(i, Math.min(i + BATCH, rows.size()));
            if (finance.insertDetails(batch) != batch.size()) throw invalidRound();
        }
    }

    private List<Long> withNeighbours(String tenant, Collection<Long> ids) {
        var sorted = List.copyOf(new TreeSet<>(ids));
        var result = new TreeSet<>(sorted);
        for (int i = 0; i < sorted.size(); i += BATCH)
            result.addAll(
                    finance.sharingGoods(
                            tenant, sorted.subList(i, Math.min(i + BATCH, sorted.size()))));
        return List.copyOf(result);
    }

    private static ApiException missingName(long id) {
        return new ApiException(
                HttpStatus.CONFLICT,
                "POLICY_FINANCE_NAME_MISSING",
                "商品 " + id + " 缺少财经政策名，请补齐商品目录后重新终审。");
    }

    private static ApiException invalidRound() {
        return new ApiException(
                HttpStatus.CONFLICT, "POLICY_FINANCE_ROUND_INVALID", "无法按该获批轮次生成财经明细，请核对政策与商品资料。");
    }
}
