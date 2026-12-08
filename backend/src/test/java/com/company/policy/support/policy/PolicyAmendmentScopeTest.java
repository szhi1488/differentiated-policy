package com.company.policy.support.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.company.policy.common.exception.ApiException;
import com.company.policy.dto.PolicyDraftRequest;
import com.company.policy.dto.PolicyDraftRequest.Card;
import com.company.policy.dto.PolicyDraftRequest.GoodsForm;
import com.company.policy.dto.PolicyDraftRequest.PlatformAssignment;
import com.company.policy.dto.PolicyDraftRequest.SubsidyPlan;
import com.company.policy.dto.PolicyDraftRequest.Target;
import com.company.policy.entity.PolicyConsent;
import com.company.policy.entity.PolicyConsent.ComparedRound;
import com.company.policy.entity.PolicyConsent.Decision;
import com.company.policy.support.policy.PolicyAmendmentScope.Choice;
import com.company.policy.vo.ApplicantCatalogResponse;
import com.company.policy.vo.PolicyAmendmentScopeView.Candidate;
import com.company.policy.vo.PolicyAmendmentScopeView.RangeKind;
import com.company.policy.vo.PolicyAmendmentScopeView.Segment;
import com.company.policy.vo.PolicyApplicability.Action;
import com.company.policy.vo.PolicyApplicability.Group;
import com.company.policy.vo.PolicyApplicability.Scope;
import com.company.policy.vo.PolicyResponse.Snapshot;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class PolicyAmendmentScopeTest {
    private static final LocalDateTime DAY = LocalDateTime.of(2026, 12, 1, 0, 0);
    private static final Scope RETAIL = Scope.forGoods("RETAIL", "PDD", 8001L);
    private static final Scope BILLION = Scope.forGoods("BILLION", "PDD", 8002L);
    private static final Target BLACK = new Target("81", "12GB", "256GB", "8001");
    private static final Target WHITE = new Target("81", "12GB", "256GB", "8002");
    private static final Target LARGE = new Target("81", "12GB", "512GB", "8003");
    private static final Card PDD = card(List.of("PDD"), BLACK);

    @Test
    void movesAWindowAcrossAnotherPolicyThenAGapWithOneRetainedSecond() {
        var other = policy("20", 0, 7, "SALES", PDD);
        var source =
                signed(
                        policy("10", 5, 10, "SALES", PDD),
                        decision(RETAIL, 5, 7, List.of("10", "20"), List.of("10")));
        var proposed = policy("10", 10, 20, "SALES", PDD);
        var history = history(source, source, other);
        var projection = calculate(history, source, proposed);

        assertThat(projection.segments())
                .extracting(
                        Segment::from,
                        Segment::through,
                        Segment::rangeKind,
                        Segment::beforePolicyCodes,
                        Segment::afterPolicyCodes,
                        Segment::selectable)
                .containsExactly(
                        tuple(
                                time(5),
                                time(7),
                                RangeKind.REMOVED,
                                List.of("ZC-10"),
                                List.of("ZC-20"),
                                false),
                        tuple(
                                time(8),
                                time(9),
                                RangeKind.REMOVED,
                                List.of("ZC-10"),
                                List.of(),
                                false),
                        tuple(
                                time(10),
                                time(10),
                                RangeKind.RETAINED,
                                List.of("ZC-10"),
                                List.of("ZC-10"),
                                false),
                        tuple(
                                time(11),
                                time(20),
                                RangeKind.ADDED,
                                List.of(),
                                List.of("ZC-10"),
                                false));
        assertThat(projection.segments())
                .allSatisfy(
                        row -> {
                            assertThat(row.scope()).isEqualTo(RETAIL);
                            assertThat(row.platformCode()).isEqualTo("PDD");
                            assertThat(row.scopeLabel()).contains("冻结商品8001", "12GB", "256GB");
                        });
        var stored = projection.confirm(List.of());
        assertThat(stored.segments()).isEqualTo(projection.segments());
        assertThat(stored.consent().decisions())
                .extracting(Decision::from, Decision::through, Decision::selectedPolicyIds)
                .containsExactly(
                        tuple(time(10), time(10), List.of("10")),
                        tuple(time(11), time(20), List.of("10")));
    }

    @Test
    void aDisjointMoveShowsOnlyTheUnionForEveryFiledPlatformAndFrozenColour() {
        var whole = card(List.of("JD", "PDD"), BLACK, WHITE);
        var source = policy("10", 5, 7, "SALES", whole);
        var proposed = policy("10", 15, 17, "SALES", whole);
        var history =
                history(source, source, policy("30", 0, 30, "SALES", card(List.of("PDD"), LARGE)));
        var first = calculate(history, source, proposed);

        assertThat(first.segments()).hasSize(8).extracting(Segment::key).doesNotHaveDuplicates();
        assertThat(first.segments())
                .extracting(Segment::scope)
                .containsOnly(
                        RETAIL,
                        Scope.forGoods("RETAIL", "PDD", 8002L),
                        Scope.forGoods("RETAIL", "JD", 8001L),
                        Scope.forGoods("RETAIL", "JD", 8002L));
        assertThat(first.segments())
                .extracting(Segment::from, Segment::through, Segment::rangeKind)
                .containsOnly(
                        tuple(time(5), time(7), RangeKind.REMOVED),
                        tuple(time(15), time(17), RangeKind.ADDED));
        assertThat(first.comparedRounds()).containsExactly(reference("10"));
        assertThat(calculate(history, source, proposed).segments()).isEqualTo(first.segments());
    }

    @Test
    void aRetainedRetailChoiceIsEditableAndAnAddedAmbiguousChoiceStartsBlank() {
        var other = policy("20", 0, 25, "SALES", PDD);
        var source =
                signed(
                        policy("10", 10, 15, "SALES", PDD),
                        decision(RETAIL, 10, 15, List.of("10", "20"), List.of("20")));
        var projection =
                calculate(
                        history(source, source, other), source, policy("10", 8, 15, "SALES", PDD));
        assertThat(projection.segments()).hasSize(2);
        var added = projection.segments().get(0);
        var retained = projection.segments().get(1);
        assertThat(added.selectable()).isTrue();
        assertThat(added.selectedPolicyIds()).isEmpty();
        assertThat(added.beforePolicyCodes()).containsExactly("ZC-20");
        assertThat(added.afterPolicyCodes()).isEmpty();
        assertThat(retained.selectable()).isTrue();
        assertThat(retained.beforePolicyCodes()).containsExactly("ZC-20");
        assertThat(retained.selectedPolicyIds()).containsExactly("20");
        assertThat(retained.afterPolicyCodes()).containsExactly("ZC-20");
        assertThat(retained.groups())
                .containsExactly(new Group(List.of(), "SALES", List.of("10", "20")));

        var choices =
                List.of(
                        new Choice(retained.key(), List.of("10")),
                        new Choice(added.key(), List.of("20")));
        var applied = projection.confirm(choices);
        assertThat(applied.segments())
                .extracting(Segment::afterPolicyCodes)
                .containsExactly(List.of("ZC-20"), List.of("ZC-10"));
        assertThat(applied.consent().decisions())
                .extracting(
                        Decision::scope,
                        Decision::from,
                        Decision::through,
                        Decision::action,
                        Decision::eligiblePolicyIds,
                        Decision::selectedPolicyIds)
                .containsExactly(
                        tuple(
                                RETAIL,
                                time(8),
                                time(9),
                                Action.SELECT_RETAIL_POLICIES,
                                List.of("10", "20"),
                                List.of("20")),
                        tuple(
                                RETAIL,
                                time(10),
                                time(15),
                                Action.SELECT_RETAIL_POLICIES,
                                List.of("10", "20"),
                                List.of("10")));
        assertThat(applied.consent().comparedRounds())
                .containsExactly(reference("10"), reference("20"));
        assertThat(retained.selectedPolicyIds()).containsExactly("20");
    }

    @Test
    void rejectsMissingForgedDuplicateStaleAndReadOnlyChoicesAndMultipleRetailPoliciesInOneGroup() {
        var source =
                signed(
                        policy("10", 10, 15, "SALES", PDD),
                        decision(RETAIL, 10, 12, List.of("10", "20"), List.of("10")));
        var other = policy("20", 5, 12, "SALES", PDD);
        var history = history(source, source, other);
        var projection = calculate(history, source, policy("10", 11, 16, "SALES", PDD));
        var row =
                projection.segments().stream()
                        .filter(Segment::selectable)
                        .findFirst()
                        .orElseThrow();
        var choice = new Choice(row.key(), List.of("10"));
        var removed = projection.segments().get(0);
        var stale = calculate(history, source, policy("10", 12, 16, "SALES", PDD));
        var invalid =
                List.of(
                        List.<Choice>of(),
                        List.of(new Choice(row.key(), List.of())),
                        List.of(new Choice(row.key(), List.of("10", "20"))),
                        List.of(new Choice(row.key(), List.of("10", "10"))),
                        List.of(new Choice(row.key(), List.of("300"))),
                        List.of(choice, choice),
                        List.of(choice, new Choice(removed.key(), List.of("20"))));
        for (var choices : invalid)
            assertThatThrownBy(() -> projection.confirm(choices)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> stale.confirm(List.of(choice))).isInstanceOf(ApiException.class);
    }

    @Test
    void billionUsesWhiteGoodsAndOnlyOffersCurrentlyEligiblePeersWhileKeepingAllComparedRounds() {
        var first = policy("10", 0, 30, null, card(List.of("PDD"), WHITE));
        var replacement =
                signed(
                        policy("20", 0, 30, null, card(List.of("PDD"), WHITE)),
                        billionDecision(BILLION, 0, 30, List.of("10", "20"), List.of("20")));
        var source =
                signed(
                        policy("30", 10, 15, null, card(List.of("PDD"), WHITE)),
                        billionDecision(BILLION, 10, 15, List.of("20", "30"), List.of("20", "30")));
        var proposed = policy("30", 10, 20, null, card(List.of("PDD"), WHITE));
        var history =
                history(
                        source,
                        first,
                        replacement,
                        source,
                        policy("40", 0, 30, null, card(List.of("PDD"), LARGE)));
        var projection = calculate(history, source, proposed);
        assertThat(projection.segments())
                .hasSize(2)
                .allSatisfy(
                        row -> {
                            assertThat(row.scope()).isEqualTo(BILLION);
                            assertThat(row.scopeLabel()).contains("冻结商品8002");
                            assertThat(row.candidates())
                                    .extracting(Candidate::id)
                                    .containsExactly("30", "20");
                            assertThat(row.groups()).isEmpty();
                        });
        var retained = projection.segments().get(0);
        var added = projection.segments().get(1);
        assertThat(retained.selectedPolicyIds()).containsExactly("30", "20");
        assertThat(added.selectedPolicyIds()).isEmpty();
        assertThat(projection.comparedRounds())
                .containsExactly(reference("10"), reference("20"), reference("30"));
        var keep = new Choice(retained.key(), List.of("30"));
        assertThatThrownBy(
                        () ->
                                projection.confirm(
                                        List.of(keep, new Choice(added.key(), List.of("10")))))
                .isInstanceOf(ApiException.class);
        var adopted =
                projection.confirm(List.of(keep, new Choice(added.key(), List.of("20", "30"))));
        assertThat(adopted.consent().decisions().get(1).selectedPolicyIds())
                .containsExactly("30", "20");
        assertThat(adopted.segments().get(1).afterPolicyCodes()).containsExactly("ZC-20", "ZC-30");
    }

    @Test
    void amendingTheGroupCanReadoptItAlongsideTheWhitePolicyWithoutChangingBlack() {
        var group = card(List.of("PDD"), BLACK, WHITE);
        var source = policy("10", 0, 20, null, group);
        var peer =
                signed(
                        policy("20", 5, 15, null, card(List.of("PDD"), WHITE)),
                        billionDecision(BILLION, 5, 15, List.of("10", "20"), List.of("20")));
        var proposed = policy("10", 0, 25, null, group);
        var projection = calculate(history(source, source, peer), source, proposed);
        var white = projection.segments().stream().filter(Segment::selectable).toList();
        assertThat(white)
                .singleElement()
                .satisfies(
                        row -> {
                            assertThat(row.scope()).isEqualTo(BILLION);
                            assertThat(row.rangeKind()).isEqualTo(RangeKind.RETAINED);
                            assertThat(row.from()).isEqualTo(time(5));
                            assertThat(row.through()).isEqualTo(time(15));
                            assertThat(row.selectedPolicyIds()).containsExactly("20");
                            assertThat(row.candidates())
                                    .extracting(Candidate::id)
                                    .containsExactlyInAnyOrder("10", "20");
                        });
        var recorded =
                projection.confirm(List.of(new Choice(white.get(0).key(), List.of("10", "20"))));
        var blackScope = Scope.forGoods("BILLION", "PDD", 8001L);
        for (var scope : List.of(blackScope, BILLION)) {
            var point = new PolicyApplicabilityEvaluator("BILLION", scope, DAY.plusSeconds(10));
            include(point, peer);
            point.include(
                    proposed.withConsent(recorded.consent()),
                    10,
                    DAY.plusHours(2),
                    DAY.plusHours(2));
            var expected = scope.equals(blackScope) ? List.of("10") : List.of("10", "20");
            assertThat(point.effectivePolicies(scope))
                    .extracting(p -> p.policyId())
                    .containsExactlyInAnyOrderElementsOf(expected);
        }
    }

    @Test
    void aRemainingPolicyCanStayExcludedByItsOwnDecisionAfterTheTargetLeaves() {
        var source = policy("10", 3, 15, "SALES", PDD);
        var other =
                signed(
                        policy("20", 5, 20, "SALES", PDD),
                        decision(RETAIL, 5, 15, List.of("10", "20"), List.of("10")));
        var projection =
                calculate(history(source, source, other), source, policy("10", 3, 7, "SALES", PDD));
        var removed =
                projection.segments().stream()
                        .filter(row -> row.rangeKind() == RangeKind.REMOVED)
                        .findFirst()
                        .orElseThrow();
        assertThat(removed.from()).isEqualTo(time(8));
        assertThat(removed.through()).isEqualTo(time(15));
        assertThat(removed.beforePolicyCodes()).containsExactly("ZC-10");
        assertThat(removed.afterPolicyCodes()).isEmpty();
        assertThat(removed.selectable()).isFalse();
    }

    @Test
    void
            theFiledEndOfAnAlreadyShortenedPolicySplitsThePreviewEvenWithoutAnyRoundEnteringOrLeaving() {
        var shortened = policy("30", 0, 12, "SALES", PDD);
        var source =
                signed(
                        policy("10", 8, 20, "SALES", PDD),
                        decision(RETAIL, 8, 20, List.of("10", "20"), List.of("10")));
        var peer =
                signed(
                        policy("20", 0, 25, "SALES", PDD),
                        decision(RETAIL, 8, 20, List.of("10", "20", "30"), List.of("30")));
        var history = history(source, source, peer);
        history.includeTimeChange(30, change("SHORTEN", 7));
        include(history, shortened);
        var scope = calculate(history, source, policy("10", 8, 21, "SALES", PDD));
        assertThat(scope.segments())
                .extracting(
                        Segment::from,
                        Segment::through,
                        Segment::beforePolicyCodes,
                        Segment::selectedPolicyIds)
                .containsExactly(
                        tuple(time(8), time(12), List.of(), List.of()),
                        tuple(time(13), time(20), List.of("ZC-10"), List.of("10")),
                        tuple(time(21), time(21), List.of("ZC-20"), List.of()));
    }

    @Test
    void aConfirmedCrossGroupRetailStackCanBeReplayedWithTheExistingPointQuery() {
        var target = policy("10", 10, 15, "SALES", PDD);
        var unrelatedGroup = policy("20", 0, 7, "ACTIVATION", PDD);
        var proposed = policy("10", 5, 15, "SALES", PDD);
        var projection = calculate(history(target, target, unrelatedGroup), target, proposed);
        var addedOverlap = projection.segments().get(0);
        var recorded =
                projection.confirm(List.of(new Choice(addedOverlap.key(), List.of("20", "10"))));
        assertThat(recorded.segments().get(0).afterPolicyCodes()).containsExactly("ZC-10", "ZC-20");
        var point = new PolicyApplicabilityEvaluator("RETAIL", RETAIL, DAY.plusSeconds(7));
        include(point, unrelatedGroup);
        point.include(
                proposed.withConsent(recorded.consent()), 10, DAY.plusDays(1), DAY.plusDays(1));
        assertThat(point.effectivePolicies(RETAIL))
                .extracting(p -> p.policyCode())
                .containsExactly("ZC-10", "ZC-20");
    }

    @Test
    void cancelledTargetStaysEmptyAndTerminationClipsTheProposedCoverageAtItsLastInclusiveSecond() {
        var original = policy("10", 10, 20, "SALES", PDD);
        var proposed = policy("10", 5, 25, "SALES", PDD);
        var cancellation =
                PolicyApplicabilityEvaluator.forClosure(original, DAY, DAY.plusMinutes(1));
        cancellation.includeTimeChange(10, change("CANCEL", 9));
        include(cancellation, original);
        var cancelled =
                PolicyAmendmentScope.calculate(
                        cancellation, original, proposed, "CANCEL", DAY.plusSeconds(9));
        assertThat(cancelled.segments()).isEmpty();
        assertThat(cancelled.executionNotice()).contains("撤销");
        assertThat(cancelled.confirm(List.of()).consent().decisions()).isEmpty();

        var termination =
                PolicyApplicabilityEvaluator.forClosure(original, DAY, DAY.plusMinutes(1));
        termination.includeTimeChange(10, change("TERMINATE", 14));
        include(termination, original);
        var limited =
                PolicyAmendmentScope.calculate(
                        termination, original, proposed, "TERMINATE", DAY.plusSeconds(14));
        assertThat(limited.executionNotice()).contains("终止", time(14));
        assertThat(limited.segments())
                .extracting(Segment::from, Segment::through, Segment::rangeKind)
                .containsExactly(
                        tuple(time(5), time(9), RangeKind.ADDED),
                        tuple(time(10), time(14), RangeKind.RETAINED));
    }

    private static PolicyEffectivePeriods.Change change(String direction, int lastSecond) {
        return new PolicyEffectivePeriods.Change(
                45,
                direction,
                DAY.plusSeconds(lastSecond + 1),
                DAY.plusSeconds(lastSecond),
                DAY.plusHours(2),
                List.of());
    }

    private static PolicyAmendmentScope calculate(
            PolicyApplicabilityEvaluator history, Snapshot source, Snapshot proposed) {
        return PolicyAmendmentScope.calculate(history, source, proposed, null, null);
    }

    private static PolicyApplicabilityEvaluator history(Snapshot target, Snapshot... approved) {
        var history = PolicyApplicabilityEvaluator.forClosure(target, DAY, DAY.plusMinutes(1));
        for (var item : approved) include(history, item);
        return history;
    }

    private static void include(PolicyApplicabilityEvaluator history, Snapshot item) {
        long id = Long.parseLong(item.id());
        history.include(item, id, DAY.minusDays(1).plusSeconds(id), DAY.minusHours(6));
    }

    private static ComparedRound reference(String id) {
        return new ComparedRound(id, 1, id);
    }

    private static Decision decision(
            Scope scope, int from, int through, List<String> eligible, List<String> selected) {
        return new Decision(
                scope,
                time(from),
                time(through),
                Action.SELECT_RETAIL_POLICIES,
                List.of(new Group(List.of(), "SALES", eligible)),
                eligible,
                selected);
    }

    private static Decision billionDecision(
            Scope scope, int from, int through, List<String> eligible, List<String> selected) {
        return new Decision(
                scope,
                time(from),
                time(through),
                Action.STACK_OR_CHOOSE,
                List.of(),
                eligible,
                selected);
    }

    private static Snapshot signed(Snapshot source, Decision decision) {
        return source.withConsent(new PolicyConsent(4, List.of(), List.of(decision)));
    }

    private static String time(int second) {
        return PolicyTimes.formatTime(DAY.plusSeconds(second));
    }

    private static Card card(List<String> platforms, Target... items) {
        return new Card(
                "card",
                "COMMON",
                false,
                List.of(items),
                List.of(new SubsidyPlan("one", "FIXED", "8.00", null, null, null)),
                platforms.stream()
                        .map(platform -> new PlatformAssignment(platform, "one", null))
                        .toList());
    }

    private static Snapshot policy(String id, int from, int through, String verify, Card card) {
        var platforms =
                card.platformAssignments().stream().map(PlatformAssignment::platformCode).toList();
        var form =
                new PolicyDraftRequest(
                        null,
                        verify == null ? "BILLION" : "RETAIL",
                        platforms,
                        verify,
                        verify == null ? null : List.of(),
                        verify == null ? null : false,
                        verify == null ? null : false,
                        time(from),
                        time(through),
                        null,
                        List.of(),
                        new GoodsForm(List.of(card)));
        var frozen = new ArrayList<ApplicantCatalogResponse>();
        for (var item : card.targets()) {
            frozen.add(
                    new ApplicantCatalogResponse(
                            item.goodsId(),
                            "1",
                            "品牌",
                            "2",
                            "系列",
                            item.spuId(),
                            "机型",
                            item.ram(),
                            item.rom(),
                            "冻结商品" + item.goodsId(),
                            "颜色",
                            false));
        }
        return new Snapshot(
                id,
                "ZC-" + id,
                "1",
                "运营",
                1,
                form,
                frozen,
                new PolicyConsent(4, List.of(), List.of()));
    }
}
