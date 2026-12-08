package com.company.policy.vo;

import com.company.policy.vo.PolicyApplicability.Group;
import com.company.policy.vo.PolicyApplicability.Scope;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

public final class PolicyAmendmentScopeView {
    private PolicyAmendmentScopeView() {}

    public enum RangeKind {
        RETAINED,
        ADDED,
        REMOVED
    }

    @Schema(name = "PolicyAmendmentCandidate")
    public record Candidate(String id, String policyCode) {}

    @Schema(name = "PolicyAmendmentSegment", description = "修改前后有效时段并集中的一个闭区间。可选段的初始勾选为空时须明确选择。")
    public record Segment(
            String key,
            Scope scope,
            String platformCode,
            String scopeLabel,
            String from,
            String through,
            RangeKind rangeKind,
            List<String> beforePolicyCodes,
            List<String> afterPolicyCodes,
            boolean selectable,
            List<Candidate> candidates,
            List<String> selectedPolicyIds,
            List<Group> groups) {}
}
