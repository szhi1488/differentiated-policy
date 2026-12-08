package com.company.policy.support.policy;

import com.company.policy.entity.PolicyConsent;
import com.company.policy.entity.PolicyConsent.ComparedRound;
import com.company.policy.entity.PolicyConsent.Decision;
import com.company.policy.support.policy.PolicyApplicabilityEvaluator.Round;
import com.company.policy.support.policy.PolicyApplicabilityEvaluator.Window;
import com.company.policy.vo.PolicyAmendmentScopeView.Candidate;
import com.company.policy.vo.PolicyAmendmentScopeView.RangeKind;
import com.company.policy.vo.PolicyAmendmentScopeView.Segment;
import com.company.policy.vo.PolicyApplicability.Action;
import com.company.policy.vo.PolicyApplicability.Group;
import com.company.policy.vo.PolicyApplicability.Policy;
import com.company.policy.vo.PolicyApplicability.Scope;
import com.company.policy.vo.PolicyResponse.Snapshot;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/** 管理员改动已批政策的执行时间时，在原单的实际平台和商品上逐秒分段。 */
public record PolicyAmendmentScope(
        List<Segment> segments, List<ComparedRound> comparedRounds, String executionNotice) {
    public record Choice(String key, List<String> selectedPolicyIds) {}

    public record Confirmed(List<Segment> segments, PolicyConsent consent) {}

    private record Outcome(
            RangeKind kind,
            List<String> before,
            List<String> after,
            List<Candidate> candidates,
            List<String> selected,
            List<Group> groups) {}

    public static PolicyAmendmentScope calculate(
            PolicyApplicabilityEvaluator history,
            Snapshot beforeEdit,
            Snapshot proposed,
            String terminalDirection,
            LocalDateTime terminalEnd) {
        if ("CANCEL".equals(terminalDirection))
            return new PolicyAmendmentScope(List.of(), List.of(), "本轮已整轮撤销，本次修改没有可执行时段。");
        if (!beforeEdit.id().equals(proposed.id())
                || !beforeEdit.form().perspective().equals(proposed.form().perspective()))
            throw PolicyWorkflowReplay.uncertain();
        var oldWindow = Window.of(beforeEdit);
        var newWindow = Window.of(proposed);
        String notice = null;
        if ("TERMINATE".equals(terminalDirection)) {
            if (terminalEnd == null) throw PolicyWorkflowReplay.uncertain();
            oldWindow = clip(oldWindow, terminalEnd);
            newWindow = clip(newWindow, terminalEnd);
            notice = "本轮已终止，仅核对至 " + PolicyTimes.formatTime(terminalEnd) + "（含）为止的执行时段。";
        }
        var proposal = new PolicyApplicabilityEvaluator(proposed, newWindow.from());
        if (!Set.copyOf(proposal.scopes()).equals(Set.copyOf(history.scopes())))
            throw PolicyWorkflowReplay.uncertain();
        var references =
                new TreeSet<>(
                        Comparator.comparing(ComparedRound::policyId)
                                .thenComparingInt(ComparedRound::submissionVersion)
                                .thenComparing(ComparedRound::auditLogId));
        var segments = new ArrayList<Segment>();
        for (var scope : history.scopes()) {
            var target = proposal.roundsFor(scope).get(0);
            projectScope(history, scope, target, oldWindow, newWindow, references, segments);
        }
        return new PolicyAmendmentScope(List.copyOf(segments), List.copyOf(references), notice);
    }

    private static Window clip(Window window, LocalDateTime end) {
        return new Window(window.from(), window.through().isAfter(end) ? end : window.through());
    }

    private static void projectScope(
            PolicyApplicabilityEvaluator history,
            Scope scope,
            Round target,
            Window oldWindow,
            Window newWindow,
            Set<ComparedRound> references,
            List<Segment> result) {
        var rounds = history.roundsFor(scope);
        if (!oldWindow.expired() && rounds.stream().noneMatch(r -> r.id().equals(target.id())))
            throw PolicyWorkflowReplay.uncertain();
        var span =
                new Window(
                        oldWindow.from().isBefore(newWindow.from())
                                ? oldWindow.from()
                                : newWindow.from(),
                        oldWindow.through().isAfter(newWindow.through())
                                ? oldWindow.through()
                                : newWindow.through());
        // 复用执行回放的全部边界，包含选单本身的起止、被选单原截止后的第一秒以及各次改期。
        var events = PolicyClosureProjection.events(history, rounds, span);
        for (var window : List.of(oldWindow, newWindow)) {
            if (window.expired()) continue;
            events.computeIfAbsent(window.from(), key -> new PolicyClosureProjection.Event());
            events.computeIfAbsent(
                    window.through().plusSeconds(1), key -> new PolicyClosureProjection.Event());
        }
        var active = new TreeSet<>(PolicyApplicabilityEvaluator.NEWEST);
        var label = PolicyClosureProjection.label(scope, target);
        Outcome previous = null;
        LocalDateTime since = null;
        for (var entry : events.entrySet()) {
            var from = entry.getKey();
            PolicyClosureProjection.update(active, entry.getValue());
            var next = events.higherKey(from);
            boolean old =
                    contains(oldWindow, from)
                            && active.stream().anyMatch(r -> r.id().equals(target.id()));
            boolean proposed = contains(newWindow, from);
            Outcome current = null;
            if (next != null && (old || proposed)) {
                active.forEach(r -> references.add(r.reference()));
                current =
                        outcome(history, target, from, next.minusSeconds(1), active, old, proposed);
            }
            if (!Objects.equals(current, previous)) {
                if (previous != null)
                    result.add(segment(scope, label, since, from.minusSeconds(1), previous));
                previous = current;
                since = from;
            }
        }
    }

    private static boolean contains(Window window, LocalDateTime at) {
        return !at.isBefore(window.from()) && !at.isAfter(window.through());
    }

    private static Outcome outcome(
            PolicyApplicabilityEvaluator history,
            Round target,
            LocalDateTime from,
            LocalDateTime through,
            TreeSet<Round> active,
            boolean old,
            boolean proposed) {
        var others = new TreeSet<>(PolicyApplicabilityEvaluator.NEWEST);
        active.stream().filter(r -> !r.id().equals(target.id())).forEach(others::add);
        var before = history.effectivePolicies(old ? active : others, from);
        var beforeCodes = codes(before);
        if (!proposed) {
            var remaining = history.effectivePolicies(others, from);
            return new Outcome(
                    RangeKind.REMOVED,
                    beforeCodes,
                    codes(remaining),
                    List.of(),
                    remaining.stream().map(Policy::policyId).toList(),
                    List.of());
        }
        // 本单作为本次提议，参与比较的其他单保留原来的签署顺序和有效决定。
        var available =
                new TreeSet<>(
                        Comparator.comparing((Round r) -> !r.policy().proposed())
                                .thenComparing(PolicyApplicabilityEvaluator.NEWEST));
        available.add(target);
        available.addAll(others);
        var options = history.options(from, through, available);
        var groups = options.groups();
        var eligibleSet = Set.copyOf(options.eligiblePolicyIds());
        // 已被旧决定排除的本单可借本次改期重新选择，其余候选仍沿用该商品的既有决定。
        var candidates =
                available.stream()
                        .filter(r -> r.policy().proposed() || eligibleSet.contains(r.id()))
                        .map(r -> new Candidate(r.id(), r.policy().policyCode()))
                        .toList();
        var eligible = candidates.stream().map(Candidate::id).toList();
        List<String> selected = List.of();
        if (eligible.size() == 1) {
            selected = eligible;
        } else if (old) {
            var prior = before.stream().map(Policy::policyId).toList();
            selected = PolicyConfirmation.legalSelection(eligible, groups, prior);
        }
        return new Outcome(
                old ? RangeKind.RETAINED : RangeKind.ADDED,
                beforeCodes,
                selectedCodes(candidates, selected),
                candidates,
                selected,
                groups);
    }

    private static List<String> codes(List<Policy> policies) {
        return policies.stream().map(Policy::policyCode).sorted().toList();
    }

    private static List<String> selectedCodes(List<Candidate> candidates, List<String> selected) {
        var ids = Set.copyOf(selected);
        return candidates.stream()
                .filter(c -> ids.contains(c.id()))
                .map(Candidate::policyCode)
                .sorted()
                .toList();
    }

    private static Segment segment(
            Scope scope, String label, LocalDateTime from, LocalDateTime through, Outcome item) {
        var start = PolicyTimes.formatTime(from);
        var end = PolicyTimes.formatTime(through);
        var product = "GOODS|" + scope.goodsId();
        var key = String.join("|", scope.platformCode(), product, item.kind().name(), start, end);
        return new Segment(
                key,
                scope,
                scope.platformCode(),
                label,
                start,
                end,
                item.kind(),
                item.before(),
                item.after(),
                item.candidates().size() > 1,
                item.candidates(),
                item.selected(),
                item.groups());
    }

    public Confirmed confirm(List<Choice> input) {
        var choices = new HashMap<String, Choice>();
        if (input != null) {
            for (var choice : input) {
                if (choice == null
                        || choice.key() == null
                        || choices.put(choice.key(), choice) != null)
                    throw PolicyConfirmation.incomplete();
            }
        }
        var confirmed = new ArrayList<Segment>();
        var decisions = new ArrayList<Decision>();
        for (var row : segments) {
            if (row.rangeKind() == RangeKind.REMOVED) {
                confirmed.add(row);
                continue;
            }
            var selected = row.selectedPolicyIds();
            var eligible = row.candidates().stream().map(Candidate::id).toList();
            var action =
                    row.groups().isEmpty() ? Action.STACK_OR_CHOOSE : Action.SELECT_RETAIL_POLICIES;
            if (row.selectable()) {
                var choice = choices.remove(row.key());
                if (choice == null) throw PolicyConfirmation.incomplete();
                selected =
                        PolicyConfirmation.selectedPolicies(
                                eligible, row.groups(), choice.selectedPolicyIds());
            }
            decisions.add(
                    new Decision(
                            row.scope(),
                            row.from(),
                            row.through(),
                            action,
                            row.groups(),
                            eligible,
                            selected));
            confirmed.add(
                    new Segment(
                            row.key(),
                            row.scope(),
                            row.platformCode(),
                            row.scopeLabel(),
                            row.from(),
                            row.through(),
                            row.rangeKind(),
                            row.beforePolicyCodes(),
                            selectedCodes(row.candidates(), selected),
                            row.selectable(),
                            row.candidates(),
                            selected,
                            row.groups()));
        }
        if (!choices.isEmpty()) throw PolicyConfirmation.incomplete();
        return new Confirmed(
                List.copyOf(confirmed),
                new PolicyConsent(4, comparedRounds, List.copyOf(decisions)));
    }
}
