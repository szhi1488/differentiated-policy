package com.company.policy.support.policy;

import com.company.policy.support.policy.PolicyApplicabilityEvaluator.Round;
import com.company.policy.support.policy.PolicyApplicabilityEvaluator.Window;
import com.company.policy.vo.PolicyApplicability.Policy;
import com.company.policy.vo.PolicyApplicability.Product;
import com.company.policy.vo.PolicyApplicability.Scope;
import com.company.policy.vo.PolicyClosurePreview.Impact;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/** 从同一批获批轮次逐段回放两次，保留各轮原有的选单和已执行的改期。 */
public record PolicyClosureProjection(LocalDateTime firstEffectiveAt, List<Impact> impacts) {
    record Event(List<Round> enter, List<Round> leave) {
        Event() {
            this(new ArrayList<>(), new ArrayList<>());
        }
    }

    static PolicyClosureProjection replay(
            PolicyApplicabilityEvaluator evaluator,
            PolicyApplicabilityEvaluator afterApproval,
            Map<Scope, List<Round>> scopes,
            Window requested,
            String policyId) {
        LocalDateTime first = null;
        var result = new ArrayList<Impact>();
        for (var item : scopes.entrySet()) {
            var rounds = item.getValue();
            var source =
                    rounds.stream()
                            .filter(r -> policyId.equals(r.id()) && !r.window().expired())
                            .toList();
            if (source.isEmpty()) throw PolicyWorkflowReplay.uncertain();
            var start =
                    source.stream()
                            .map(r -> r.window().from())
                            .min(LocalDateTime::compareTo)
                            .orElseThrow();
            if (first == null || start.isBefore(first)) first = start;
            var end =
                    source.stream()
                            .map(r -> r.window().through())
                            .max(LocalDateTime::compareTo)
                            .orElseThrow();
            var span = requested.intersect(new Window(start, end));
            var scope = item.getKey();
            var label = label(scope, source.get(0));
            var afterEvaluator = afterApproval == null ? evaluator : afterApproval;
            var afterRounds =
                    afterApproval == null
                            ? rounds.stream().filter(r -> !policyId.equals(r.id())).toList()
                            : afterApproval.roundsFor(scope);
            var events = events(evaluator, rounds, span);
            var afterEvents = events(afterEvaluator, afterRounds, span);
            var boundaries = new TreeSet<>(events.keySet());
            boundaries.addAll(afterEvents.keySet());
            var active = new TreeSet<>(PolicyApplicabilityEvaluator.NEWEST);
            var remaining = new TreeSet<>(PolicyApplicabilityEvaluator.NEWEST);
            var segments = new ArrayList<Impact>();
            boolean previousCovered = false;
            for (var from : boundaries) {
                var next = boundaries.higher(from);
                if (next == null) break;
                update(active, events.get(from));
                update(remaining, afterEvents.get(from));
                boolean covered = active.stream().anyMatch(r -> policyId.equals(r.id()));
                // 独立撤销要核对首尾之间已有的空档；随单改期仅核对本批办理触及的原单时段。
                if (!covered && afterApproval != null) continue;
                var before = codes(evaluator.effectivePolicies(active, from));
                var after = codes(afterEvaluator.effectivePolicies(remaining, from));
                append(
                        segments,
                        scope.platformCode(),
                        label,
                        from,
                        next.minusSeconds(1),
                        before,
                        after,
                        previousCovered == covered);
                previousCovered = covered;
            }
            result.addAll(segments);
        }
        return new PolicyClosureProjection(first, List.copyOf(result));
    }

    static void update(TreeSet<Round> active, Event event) {
        if (event == null) return;
        active.removeAll(event.leave());
        active.addAll(event.enter());
    }

    static TreeMap<LocalDateTime, Event> events(
            PolicyApplicabilityEvaluator evaluator, List<Round> rounds, Window requested) {
        var events = new TreeMap<LocalDateTime, Event>();
        for (var round : rounds) {
            var window = requested.intersect(round.window());
            if (window.expired()) continue;
            events.computeIfAbsent(window.from(), key -> new Event()).enter().add(round);
            events.computeIfAbsent(window.through().plusSeconds(1), key -> new Event())
                    .leave()
                    .add(round);
            for (var decision : round.decisions()) {
                var range =
                        new Window(
                                        PolicyFormValidation.time(decision.from()),
                                        PolicyFormValidation.time(decision.through()))
                                .intersect(window);
                if (range.expired()) continue;
                events.computeIfAbsent(range.from(), key -> new Event());
                events.computeIfAbsent(range.through().plusSeconds(1), key -> new Event());
                var expiry = evaluator.decisionExpires(decision);
                if (expiry != null
                        && expiry.isAfter(range.from())
                        && !expiry.isAfter(range.through()))
                    events.computeIfAbsent(expiry, key -> new Event());
            }
        }
        return events;
    }

    static String label(Scope scope, Round source) {
        var products =
                source.policy().selections().stream()
                        .flatMap(s -> s.products().stream())
                        .distinct()
                        .toList();
        var product = products.get(0);
        var model = product.modelName() == null ? "机型" : product.modelName();
        var configuration =
                model + "（#" + product.spuId() + "） " + product.ram() + " / " + product.rom();
        var names = products.stream().map(PolicyClosureProjection::goodsLabel).toList();
        return scope.goodsId() == null
                ? configuration + " · 原单商品 " + String.join("、", names)
                : names.get(0) + " · " + configuration;
    }

    private static String goodsLabel(Product product) {
        return (product.goodsName() == null ? "商品" : product.goodsName())
                + "（#"
                + product.goodsId()
                + "）";
    }

    private static List<String> codes(List<Policy> policies) {
        return policies.stream().map(Policy::policyCode).sorted().toList();
    }

    private static void append(
            List<Impact> rows,
            String platform,
            String label,
            LocalDateTime from,
            LocalDateTime through,
            List<String> before,
            List<String> after,
            boolean sameCoverage) {
        var start = PolicyTimes.formatTime(from);
        var end = PolicyTimes.formatTime(through);
        if (sameCoverage && !rows.isEmpty()) {
            int last = rows.size() - 1;
            var previous = rows.get(last);
            if (previous.through().equals(PolicyTimes.formatTime(from.minusSeconds(1)))
                    && previous.beforePolicyCodes().equals(before)
                    && previous.afterPolicyCodes().equals(after)) {
                rows.set(last, new Impact(platform, label, previous.from(), end, before, after));
                return;
            }
        }
        rows.add(new Impact(platform, label, start, end, before, after));
    }
}
