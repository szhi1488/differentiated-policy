package com.company.policy.support.policy;

import com.company.policy.entity.PolicyConsent.ComparedRound;
import com.company.policy.entity.PolicyConsent.Decision;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** 按办理顺序将各笔已批改期的业务边界应用到同一原单。 */
public final class PolicyEffectivePeriods {
    private PolicyEffectivePeriods() {}

    public record Change(
            long extensionOrder,
            String direction,
            LocalDateTime effectiveAt,
            LocalDateTime actualEnd,
            LocalDateTime changedAt,
            List<Decision> decisions,
            Set<ComparedRound> comparedRounds,
            long amendmentOrder) {
        public Change(
                long extensionOrder,
                String direction,
                LocalDateTime effectiveAt,
                LocalDateTime actualEnd,
                LocalDateTime changedAt,
                List<Decision> decisions,
                Set<ComparedRound> comparedRounds) {
            this(
                    extensionOrder,
                    direction,
                    effectiveAt,
                    actualEnd,
                    changedAt,
                    decisions,
                    comparedRounds,
                    0);
        }

        public Change(
                long extensionOrder,
                String direction,
                LocalDateTime effectiveAt,
                LocalDateTime actualEnd,
                LocalDateTime changedAt,
                List<Decision> decisions) {
            this(extensionOrder, direction, effectiveAt, actualEnd, changedAt, decisions, Set.of());
        }

        boolean extension() {
            return "EXTEND".equals(direction);
        }
    }

    record Period(PolicyApplicabilityEvaluator.Window window, Change change) {}

    static List<Period> resolve(PolicyApplicabilityEvaluator.Window first, List<Change> changes) {
        var periods = new ArrayList<Period>();
        periods.add(new Period(first, null));
        LocalDateTime terminated = null;
        for (var change : changes) {
            // 整轮撤销覆盖申报时段及其全部延期。
            if ("CANCEL".equals(change.direction())) return List.of();
            if ("AMEND".equals(change.direction())) {
                periods.clear();
                var end =
                        terminated != null && terminated.isBefore(change.actualEnd())
                                ? terminated
                                : change.actualEnd();
                if (!change.effectiveAt().isAfter(end))
                    periods.add(
                            new Period(
                                    new PolicyApplicabilityEvaluator.Window(
                                            change.effectiveAt(), end),
                                    change));
            } else if (change.extension()) {
                periods.add(
                        new Period(
                                new PolicyApplicabilityEvaluator.Window(
                                        change.effectiveAt(), change.actualEnd()),
                                change));
            } else {
                // 新截止可以跨过多次延期，逐段移除或截短其后的时段。
                if ("TERMINATE".equals(change.direction())) terminated = change.actualEnd();
                periods.removeIf(period -> period.window().from().isAfter(change.actualEnd()));
                for (int i = 0; i < periods.size(); i++) {
                    var period = periods.get(i);
                    if (period.window().through().isAfter(change.actualEnd())) {
                        periods.set(
                                i,
                                new Period(
                                        new PolicyApplicabilityEvaluator.Window(
                                                period.window().from(), change.actualEnd()),
                                        period.change()));
                    }
                }
            }
        }
        return periods;
    }
}
