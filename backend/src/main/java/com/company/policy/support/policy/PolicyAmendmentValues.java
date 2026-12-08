package com.company.policy.support.policy;

import static com.company.policy.support.policy.PolicyFormValidation.entries;
import static com.company.policy.support.policy.PolicyFormValidation.invalid;

import com.company.policy.dto.PolicyAmendmentRequest;
import com.company.policy.dto.PolicyAmendmentRequest.Edit;
import com.company.policy.dto.PolicyDraftRequest;
import com.company.policy.dto.PolicyDraftRequest.Card;
import com.company.policy.dto.PolicyDraftRequest.GoodsForm;
import com.company.policy.dto.PolicyDraftRequest.PlatformAssignment;
import com.company.policy.dto.PolicyDraftRequest.SubsidyPlan;
import com.company.policy.dto.PolicyDraftRequest.Target;
import com.company.policy.vo.ApplicantCatalogResponse;
import com.company.policy.vo.PolicyAmendmentResponse.FieldChange;
import com.company.policy.vo.PolicyResponse.Snapshot;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/** 按已批轮次的原卡和方案更新执行值，同时生成逐字段、逐方案的修改记录。 */
public final class PolicyAmendmentValues {
    private static final Set<String> FIXED_FIELDS = Set.of("fixedAmount");
    private static final Set<String> RATIO_FIELDS =
            Set.of("ratio", "priceBase", "maxSubsidyAmount");

    private PolicyAmendmentValues() {}

    public record Result(Snapshot snapshot, List<FieldChange> changes, boolean timeChanged) {}

    private record PlanKey(String cardKey, String planKey) {}

    public static Result apply(
            Snapshot originalCurrent,
            String currentStart,
            String currentEnd,
            PolicyAmendmentRequest request) {
        if (request == null) throw invalid("请填写本次修改的内容。");
        String start = request.startTime() == null ? currentStart : request.startTime();
        String end = request.endTime() == null ? currentEnd : request.endTime();
        var changes = new ArrayList<FieldChange>();
        addTimeChange("startTime", currentStart, start, changes);
        addTimeChange("endTime", currentEnd, end, changes);
        boolean timeChanged = !changes.isEmpty();
        if (timeChanged) {
            var from = PolicyFormValidation.time(start);
            var through = PolicyFormValidation.time(end);
            if (from == null || through == null || !from.isBefore(through))
                throw invalid("政策开始时间须早于结束时间。");
        }

        var form = originalCurrent.form();
        var goodsForm = form.goodsForm();
        var pending = editsByPlan(request.subsidyEdits());
        if (!pending.isEmpty()) {
            var names = frozenNames(originalCurrent.goods());
            var cards =
                    goodsForm.cards().stream()
                            .map(card -> editCard(card, pending, names, changes))
                            .toList();
            if (!pending.isEmpty()) throw invalid("找不到本轮原卡片上的补贴方案。");
            goodsForm = new GoodsForm(cards, goodsForm.timeAdjustment());
        }
        if (changes.isEmpty()) throw invalid("请至少修改一个补贴值或政策起止时间。");
        var revised =
                new PolicyDraftRequest(
                        form.recordVersion(),
                        form.perspective(),
                        form.selectedPlatforms(),
                        form.verifyType(),
                        form.sceneTypes(),
                        form.estimated(),
                        form.contentScene(),
                        start,
                        end,
                        form.specialRemark(),
                        form.attachmentInfo(),
                        goodsForm);
        var snapshot =
                new Snapshot(
                        originalCurrent.id(),
                        originalCurrent.policyCode(),
                        originalCurrent.applicantId(),
                        originalCurrent.applicantName(),
                        originalCurrent.submissionVersion(),
                        revised,
                        originalCurrent.goods(),
                        originalCurrent.consent(),
                        originalCurrent.sourcePolicyCode(),
                        originalCurrent.wholeConfigurationSelection(),
                        originalCurrent.lateSubmission());
        return new Result(snapshot, List.copyOf(changes), timeChanged);
    }

    private static void addTimeChange(
            String field, String before, String after, List<FieldChange> changes) {
        if (!Objects.equals(before, after))
            changes.add(
                    new FieldChange(
                            field, null, null, before, after, List.of(), List.of(), List.of()));
    }

    private static Map<PlanKey, Map<String, String>> editsByPlan(List<Edit> edits) {
        var pending = new HashMap<PlanKey, Map<String, String>>();
        for (var edit : entries(edits)) {
            if (edit.cardKey() == null
                    || edit.planKey() == null
                    || edit.field() == null
                    || edit.value() == null) throw invalid("每项补贴修改须提供卡片、方案、字段和新值。");
            var fields =
                    pending.computeIfAbsent(
                            new PlanKey(edit.cardKey(), edit.planKey()),
                            ignored -> new TreeMap<>());
            if (fields.putIfAbsent(edit.field(), edit.value()) != null)
                throw invalid("同一卡片和方案上的补贴字段只能修改一次。");
        }
        return pending;
    }

    private static Map<String, String> frozenNames(List<ApplicantCatalogResponse> goods) {
        var names = new HashMap<String, String>();
        for (var good : entries(goods)) {
            if (good.goodsName() != null && !good.goodsName().isBlank())
                names.put(good.goodsId(), good.goodsName());
        }
        return names;
    }

    private static Card editCard(
            Card card,
            Map<PlanKey, Map<String, String>> pending,
            Map<String, String> names,
            List<FieldChange> changes) {
        var plans = new ArrayList<>(card.subsidyPlans());
        var goodsIds = card.targets().stream().map(Target::goodsId).toList();
        var goodsNames = goodsIds.stream().map(id -> names.getOrDefault(id, "商品 " + id)).toList();
        for (int i = 0; i < plans.size(); i++) {
            var plan = plans.get(i);
            var fields = pending.remove(new PlanKey(card.key(), plan.key()));
            if (fields == null) continue;
            var platforms =
                    card.platformAssignments().stream()
                            .filter(assignment -> plan.key().equals(assignment.planKey()))
                            .map(PlatformAssignment::platformCode)
                            .toList();
            if (platforms.isEmpty()) throw invalid("只能修改原卡片已分配平台的补贴方案。");
            var allowed = "FIXED".equals(plan.subsidyMode()) ? FIXED_FIELDS : RATIO_FIELDS;
            if (!allowed.containsAll(fields.keySet())) throw invalid("本次修改包含原补贴方式不允许的字段。");
            PolicyFormValidation.validatePlan(withValues(plan, fields), true, true);
            for (var edit : fields.entrySet()) {
                var field = edit.getKey();
                var before =
                        switch (field) {
                            case "fixedAmount" -> plan.fixedAmount();
                            case "ratio" -> plan.ratio();
                            case "priceBase" -> plan.priceBase();
                            case "maxSubsidyAmount" -> plan.maxSubsidyAmount();
                            default -> throw new IllegalStateException("补贴字段未识别。");
                        };
                var after = edit.getValue();
                if (!"priceBase".equals(field)) {
                    var number = new BigDecimal(after);
                    if (number.compareTo(new BigDecimal(before)) == 0) {
                        edit.setValue(before);
                        continue;
                    }
                    after = number.stripTrailingZeros().toPlainString();
                }
                if (!before.equals(after))
                    changes.add(
                            new FieldChange(
                                    field,
                                    card.key(),
                                    plan.key(),
                                    before,
                                    after,
                                    platforms,
                                    goodsNames,
                                    goodsIds));
                edit.setValue(after);
            }
            plans.set(i, withValues(plan, fields));
        }
        return new Card(
                card.key(),
                card.cardType(),
                card.followsOrderPlatforms(),
                card.targets(),
                List.copyOf(plans),
                card.platformAssignments());
    }

    private static SubsidyPlan withValues(SubsidyPlan plan, Map<String, String> values) {
        return new SubsidyPlan(
                plan.key(),
                plan.subsidyMode(),
                values.getOrDefault("fixedAmount", plan.fixedAmount()),
                values.getOrDefault("maxSubsidyAmount", plan.maxSubsidyAmount()),
                values.getOrDefault("ratio", plan.ratio()),
                values.getOrDefault("priceBase", plan.priceBase()));
    }
}
