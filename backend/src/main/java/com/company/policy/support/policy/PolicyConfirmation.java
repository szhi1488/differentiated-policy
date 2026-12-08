package com.company.policy.support.policy;

import com.company.policy.common.exception.ApiException;
import com.company.policy.dto.PolicyDraftRequest.Choice;
import com.company.policy.entity.PolicyConsent;
import com.company.policy.entity.PolicyConsent.ComparedRound;
import com.company.policy.entity.PolicyConsent.Decision;
import com.company.policy.vo.PolicyApplicability;
import com.company.policy.vo.PolicyApplicability.Action;
import com.company.policy.vo.PolicyApplicability.Group;
import com.company.policy.vo.PolicyApplicability.Scope;
import com.company.policy.vo.PolicyApplicability.Selection;
import com.company.policy.vo.PolicyApplicability.Status;
import com.company.policy.vo.PolicyResponse.Snapshot;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.HttpStatus;

/** 校验整单每个交叉时段的选择，审核时按本轮申报时段复核。 */
public final class PolicyConfirmation {
    private PolicyConfirmation() {}

    private record Key(Scope scope, String through) {}

    /** 确认凭证包含所见的业务边界、候选及允许的选择。 */
    public static List<List<Object>> tokenRanges(PolicyApplicability result) {
        var ranges = new ArrayList<List<Object>>();
        for (var scope : result.scopes()) {
            for (var segment : scope.segments()) {
                ranges.add(
                        List.of(
                                scope.scope(),
                                segment.from(),
                                segment.through(),
                                segment.action(),
                                segment.groups(),
                                segment.eligiblePolicyIds(),
                                segment.continuesPrevious()));
            }
        }
        return ranges;
    }

    public static String fingerprint(ObjectMapper json, Object contents) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(json.writeValueAsBytes(contents)));
        } catch (NoSuchAlgorithmException | JsonProcessingException error) {
            throw new IllegalStateException("无法生成政策核对凭证。", error);
        }
    }

    public static List<Decision> ranges(PolicyApplicability result) {
        var ranges = new ArrayList<Decision>();
        for (var scope : result.scopes()) {
            for (var segment : scope.segments()) {
                ranges.add(
                        new Decision(
                                scope.scope(),
                                segment.from(),
                                segment.through(),
                                segment.action(),
                                segment.groups(),
                                segment.eligiblePolicyIds(),
                                List.of()));
            }
        }
        return ranges;
    }

    public static List<ComparedRound> comparedRounds(PolicyApplicability result) {
        return result.scopes().stream()
                .flatMap(scope -> scope.policies().stream())
                .filter(p -> !p.proposed())
                .map(p -> new ComparedRound(p.policyId(), p.submissionVersion(), p.auditLogId()))
                .distinct()
                .sorted(Comparator.comparing(ComparedRound::policyId))
                .toList();
    }

    public static PolicyConsent confirm(PolicyApplicability result, List<Choice> input) {
        if (result.status() == Status.NO_EFFECTIVE_PERIOD)
            throw conflict("POLICY_NO_EFFECTIVE_PERIOD", "本次时段已无法办理，请核对申报起止时间及随单改期。");
        var choices = new HashMap<Key, Choice>();
        if (input != null) {
            for (var choice : input) {
                if (choice == null || choice.choice() == null) throw incomplete();
                if ("RETURN_TO_EDIT".equals(choice.choice()))
                    throw conflict("POLICY_RETURN_TO_EDIT", "已保留草稿和附件，请返回编辑。");
                if (choices.put(new Key(choice.scope(), choice.through()), choice) != null)
                    throw incomplete();
            }
        }
        var decisions = new ArrayList<Decision>();
        for (var range : ranges(result)) {
            var choice = choices.remove(new Key(range.scope(), range.through()));
            if (choice == null) throw incomplete();
            var selected =
                    "SELECT".equals(choice.choice())
                            ? selectedPolicies(range, choice)
                            : legacyBillionSelection(range, choice);
            decisions.add(
                    new Decision(
                            range.scope(),
                            range.from(),
                            range.through(),
                            range.action(),
                            range.groups(),
                            range.eligiblePolicyIds(),
                            selected));
        }
        if (!choices.isEmpty()) throw incomplete();
        return new PolicyConsent(2, comparedRounds(result), decisions);
    }

    private static List<String> selectedPolicies(Decision range, Choice choice) {
        if (choice.policyId() != null) throw incomplete();
        return selectedPolicies(
                range.eligiblePolicyIds(), range.groups(), choice.selectedPolicyIds());
    }

    static List<String> selectedPolicies(
            List<String> eligible, List<Group> groups, List<String> ids) {
        var selected = legalSelection(eligible, groups, ids);
        if (selected.isEmpty()) throw incomplete();
        return selected;
    }

    /** 可沿用的选单按候选顺序返回，空结果表示需要重新选择。 */
    static List<String> legalSelection(
            List<String> eligible, List<Group> groups, List<String> ids) {
        if (ids == null || ids.isEmpty()) return List.of();
        var selected = new HashSet<>(ids);
        if (selected.size() != ids.size() || !new HashSet<>(eligible).containsAll(selected))
            return List.of();
        for (var group : groups) {
            if (group.policyIds().stream().filter(selected::contains).limit(2).count() > 1)
                return List.of();
        }
        return eligible.stream().filter(selected::contains).toList();
    }

    // 旧百亿确认页可能仍按已取得的预览提交原有动作。
    private static List<String> legacyBillionSelection(Decision range, Choice choice) {
        if (range.action() != Action.STACK_OR_CHOOSE || choice.selectedPolicyIds() != null)
            throw incomplete();
        if ("STACK".equals(choice.choice()) && choice.policyId() == null)
            return range.eligiblePolicyIds();
        if ("CHOOSE_ONE".equals(choice.choice())
                && choice.policyId() != null
                && range.eligiblePolicyIds().contains(choice.policyId()))
            return List.of(choice.policyId());
        throw incomplete();
    }

    public static boolean requiresResubmission(PolicyConsent saved, PolicyApplicability current) {
        if (current.status() == Status.NO_EFFECTIVE_PERIOD) return true;
        if (saved == null || !saved.supported()) throw new IllegalStateException("无法识别该轮适用范围规则版本。");
        if (current.scopes().stream()
                        .flatMap(s -> s.segments().stream())
                        .anyMatch(segment -> segment.action() == Action.SELECT_RETAIL_POLICIES)
                && !new HashSet<>(saved.comparedRounds()).containsAll(comparedRounds(current)))
            return true;
        return !comparable(saved.decisions()).equals(comparable(ranges(current)));
    }

    private record Outcome(
            Action action, Map<GroupKey, List<String>> groups, List<String> eligible) {}

    private record GroupKey(List<String> scenes, String verification) {}

    private static Outcome outcome(Action action, List<Group> groups, List<String> eligible) {
        var grouped = new LinkedHashMap<GroupKey, List<String>>();
        for (var group : groups) {
            grouped.put(
                    new GroupKey(group.sceneTypes().stream().sorted().toList(), group.verifyType()),
                    group.policyIds().stream().sorted().toList());
        }
        return new Outcome(action, grouped, eligible.stream().sorted().toList());
    }

    /** 驳回轮次只提供可编辑的初值。每段须与本次预览的范围、候选轮次、条款及可执行时段相符。 */
    public static List<Choice> restore(
            Snapshot previous, Snapshot draft, PolicyApplicability current) {
        var consent = previous.consent();
        if (consent == null
                || !consent.supported()
                || consent.decisions().isEmpty()
                || !previous.id().equals(draft.id())
                || !previous.form().perspective().equals(draft.form().perspective()))
            return List.of();
        var decisions = new HashMap<Key, Decision>();
        for (var decision : consent.decisions())
            decisions.put(new Key(decision.scope(), decision.through()), decision);
        var rounds = new HashSet<>(consent.comparedRounds());
        var previousExtensions =
                PolicyReviewContinuations.adjustedCandidates(
                        previous.id(), PolicyWorkflowProposals.adjustments(previous));
        var currentExtensions =
                PolicyReviewContinuations.adjustedCandidates(
                        draft.id(), PolicyWorkflowProposals.adjustments(draft));
        var previousRows = PolicyApplicabilityEvaluator.submittedSelections(previous);
        var restored = new ArrayList<Choice>();
        for (var scope : current.scopes()) {
            var unchanged = new HashSet<String>();
            for (var policy : scope.policies()) {
                var id = policy.policyId();
                if (!policy.proposed()) {
                    if (rounds.contains(
                            new ComparedRound(id, policy.submissionVersion(), policy.auditLogId())))
                        unchanged.add(id);
                } else if (id.equals(draft.id())) {
                    if (Objects.equals(previous.form().estimated(), draft.form().estimated())
                            && productTerms(previousRows.getOrDefault(scope.scope(), List.of()))
                                    .equals(productTerms(policy.selections()))) unchanged.add(id);
                } else if (currentExtensions.containsKey(id)
                        && currentExtensions.get(id).equals(previousExtensions.get(id))) {
                    unchanged.add(id);
                }
            }
            for (var segment : scope.segments()) {
                var old = decisions.get(new Key(scope.scope(), segment.through()));
                if (old == null || !unchanged.containsAll(segment.eligiblePolicyIds())) continue;
                if (!old.from().equals(segment.from())) continue;
                if (!outcome(old.action(), old.groups(), old.eligiblePolicyIds())
                        .equals(
                                outcome(
                                        segment.action(),
                                        segment.groups(),
                                        segment.eligiblePolicyIds()))) continue;
                restored.add(
                        new Choice(
                                scope.scope(),
                                segment.through(),
                                "SELECT",
                                null,
                                old.selectedPolicyIds()));
            }
        }
        return restored;
    }

    private record Terms(
            String cardType,
            Integer count,
            Integer quantity,
            String mode,
            BigDecimal fixed,
            BigDecimal amountCap,
            BigDecimal ratio,
            String base) {}

    // 商品 ID、业务数值决定是否能沿用勾选。方案临时标识、商品名称或行顺序不影响补贴。
    private static Map<String, Terms> productTerms(List<Selection> selections) {
        var rows = new HashMap<String, Terms>();
        for (var selection : selections) {
            var plan = selection.subsidy();
            var terms =
                    new Terms(
                            selection.cardType(),
                            selection.wholeConfigurationGoodsCount(),
                            selection.quantity(),
                            plan.subsidyMode(),
                            decimal(plan.fixedAmount()),
                            decimal(plan.maxSubsidyAmount()),
                            decimal(plan.ratio()),
                            plan.priceBase());
            for (var product : selection.products()) rows.put(product.goodsId(), terms);
        }
        return rows;
    }

    private static BigDecimal decimal(String value) {
        return value == null ? null : new BigDecimal(value).stripTrailingZeros();
    }

    private record Interval(String from, String through, Outcome outcome) {}

    private static Map<Scope, List<Interval>> comparable(List<Decision> decisions) {
        var result = new HashMap<Scope, List<Interval>>();
        for (var decision : decisions) {
            var outcome =
                    outcome(decision.action(), decision.groups(), decision.eligiblePolicyIds());
            var from = decision.from();
            var intervals = result.computeIfAbsent(decision.scope(), unused -> new ArrayList<>());
            if (!intervals.isEmpty()) {
                var previous = intervals.get(intervals.size() - 1);
                if (outcome.equals(previous.outcome())
                        && PolicyFormValidation.time(previous.through())
                                .plusSeconds(1)
                                .equals(PolicyFormValidation.time(from))) {
                    from = previous.from();
                    intervals.remove(intervals.size() - 1);
                }
            }
            intervals.add(new Interval(from, decision.through(), outcome));
        }
        return result;
    }

    static ApiException incomplete() {
        return conflict("POLICY_CONFIRMATION_REQUIRED", "请重新预览并选择各交叉时段执行的政策，每段至少一张，零售同组最多一张。");
    }

    private static ApiException conflict(String code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message);
    }
}
