package com.company.policy.service.impl;

import static com.company.policy.support.policy.PolicyChangeDescription.policyName;

import com.company.policy.entity.PolicyConsent.EndAdjustment;
import com.company.policy.support.policy.PolicyChangeDescription;
import com.company.policy.support.policy.PolicyExecutionChange;
import com.company.policy.support.policy.PolicyRouteSummary;
import com.company.policy.support.policy.PolicyWorkflowProposals.Adjustment;
import com.company.policy.vo.PolicyResponse.Snapshot;
import com.company.policy.vo.PolicyReviewRoundResponse.ProductAdjustment;
import com.company.policy.vo.PolicyReviewRoundResponse.ProductEvidence;
import com.company.policy.vo.PolicyReviewRoundResponse.ProductGroup;
import com.company.policy.vo.PolicyReviewRoundResponse.ProductTerms;
import java.util.List;
import java.util.Set;

/** 飞书初审卡与本人初审记录共用本轮冻结证据的展示口径。 */
final class PolicyProductReviewEvidence {
    private static final int PREVIEW_ITEMS = 3;
    private static final int MAX_POLICY_ROWS = 27;

    private PolicyProductReviewEvidence() {}

    static ProductEvidence preview(
            PolicyRouteSummary route, Snapshot snapshot, String policyId, int version) {
        var segments =
                route == null || route.changes() == null
                        ? List.<PolicyExecutionChange>of()
                        : route.changes().stream()
                                .filter(PolicyExecutionChange::requiresProductReview)
                                .toList();
        var groups = PolicyCardConfigurationGroups.group(segments);
        var ambiguousGoodsIds = PolicyChangeDescription.ambiguousCardGoodsIds(segments);
        var visible = groups.stream().limit(PREVIEW_ITEMS).toList();
        int maxPolicies = MAX_POLICY_ROWS / Math.max(1, visible.size());
        var groupPreview =
                visible.stream()
                        .map(
                                group ->
                                        describe(
                                                group,
                                                policyId,
                                                version,
                                                ambiguousGoodsIds,
                                                maxPolicies))
                        .toList();
        var adjustments =
                route == null || route.adjustments() == null
                        ? List.<Adjustment>of()
                        : route.adjustments();
        var submitted =
                snapshot.consent() == null
                        ? List.<EndAdjustment>of()
                        : snapshot.consent().endAdjustments();
        var adjustmentPreview =
                adjustments.stream()
                        .limit(PREVIEW_ITEMS)
                        .map(
                                adjustment ->
                                        new ProductAdjustment(
                                                adjustment.summary(),
                                                submitted.stream()
                                                        .filter(
                                                                item ->
                                                                        item.target()
                                                                                .equals(
                                                                                        adjustment
                                                                                                .target()))
                                                        .findFirst()
                                                        .map(EndAdjustment::reason)
                                                        .orElse(null)))
                        .toList();
        return new ProductEvidence(
                groupPreview,
                groups.size() - visible.size(),
                adjustmentPreview,
                adjustments.size() - adjustmentPreview.size());
    }

    private static ProductGroup describe(
            PolicyCardConfigurationGroups.Group group,
            String id,
            int version,
            Set<String> ambiguousGoodsIds,
            int maxPolicies) {
        var change = group.change();
        var versions = PolicyChangeDescription.policyVersions(change);
        var policies =
                change.after().stream()
                        .limit(maxPolicies)
                        .map(
                                policy -> {
                                    boolean current = policy.isRound(id, version);
                                    return new ProductTerms(
                                            policyName(policy, versions),
                                            current ? "本次申请" : policy.proposed() ? "本轮随单延期" : "原政策",
                                            PolicyChangeDescription.cardTerms(
                                                    policy,
                                                    "RETAIL".equals(change.perspective()),
                                                    group.wholeConfiguration(),
                                                    ambiguousGoodsIds),
                                            current);
                                })
                        .toList();
        return new ProductGroup(
                PolicyChangeDescription.cardDecision(change),
                change.after().stream().map(policy -> policyName(policy, versions)).toList(),
                PolicyChangeDescription.cardScope(
                        change, group.wholeConfiguration(), ambiguousGoodsIds),
                PolicyChangeDescription.cardPeriod(change, group.from(), group.through()),
                policies,
                change.after().stream().anyMatch(policy -> policy.isRound(id, version)),
                change.removed().stream().map(policy -> policyName(policy, versions)).toList());
    }
}
