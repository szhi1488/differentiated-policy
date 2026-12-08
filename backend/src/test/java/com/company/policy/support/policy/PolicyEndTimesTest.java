package com.company.policy.support.policy;

import static com.company.policy.support.policy.PolicyTimes.formatTime;
import static org.assertj.core.api.Assertions.assertThat;

import com.company.policy.dto.PolicyDraftRequest;
import com.company.policy.entity.PolicyConsent;
import com.company.policy.entity.PolicyConsent.EndAdjustment;
import com.company.policy.entity.PolicyConsent.Target;
import com.company.policy.entity.PolicyLateSubmission;
import com.company.policy.vo.ApplicantCatalogResponse;
import com.company.policy.vo.PolicyApplicability.AdjustmentOption;
import com.company.policy.vo.PolicyApplicability.Status;
import com.company.policy.vo.PolicyResponse.Snapshot;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PolicyEndTimesTest {
    @ParameterizedTest
    @ValueSource(ints = {-86400, 0, 1})
    void overlappingTermsEndOnTheRequestedSecondEvenWhenReviewedLater(int offset) {
        var start = LocalDateTime.of(2026, 11, 1, 0, 0);
        var end = start.plusDays(10);
        var submission = start.plusDays(4);
        var cutoff = formatTime(submission.plusSeconds(offset));
        var target = new Target("1", "101", formatTime(end), 3);
        var option =
                new AdjustmentOption(
                        target,
                        "ZC-000001",
                        formatTime(start.minusSeconds(1)),
                        formatTime(end.minusSeconds(1)),
                        "BILLION");
        var change = new EndAdjustment(target, cutoff, "原活动提前结束");
        var goods =
                new ApplicantCatalogResponse(
                        "8", "1", "OPPO", "1", "Reno", "2", "Reno", "8GB", "128GB", "Reno 黑", "黑",
                        true);
        var card =
                new PolicyDraftRequest.Card(
                        "one",
                        "SPECIFIED",
                        true,
                        List.of(new PolicyDraftRequest.Target("2", "8GB", "128GB", "8")),
                        List.of(
                                new PolicyDraftRequest.SubsidyPlan(
                                        "fixed", "FIXED", "10.00", null, null, null)),
                        List.of(new PolicyDraftRequest.PlatformAssignment("PDD", "fixed", null)));
        var form =
                new PolicyDraftRequest(
                        null,
                        "BILLION",
                        List.of("PDD"),
                        null,
                        null,
                        null,
                        null,
                        formatTime(start),
                        formatTime(end),
                        null,
                        List.of(),
                        new PolicyDraftRequest.GoodsForm(List.of(card)));
        var original =
                new Snapshot(
                        "1",
                        "ZC-000001",
                        "8",
                        "运营",
                        1,
                        form,
                        List.of(goods),
                        new PolicyConsent(2, List.of(), List.of()));
        var late =
                new Snapshot(
                                "2",
                                "ZC-000002",
                                "8",
                                "运营",
                                1,
                                form,
                                List.of(goods),
                                new PolicyConsent(3, List.of(), List.of(), List.of(change)))
                        .withLateSubmission(
                                new PolicyLateSubmission(
                                        "补齐材料",
                                        formatTime(submission),
                                        formatTime(start),
                                        "9",
                                        "统筹人"));

        var evaluator = new PolicyApplicabilityEvaluator(late, submission);
        evaluator.include(original, 101, start.minusDays(2), start.minusDays(1));
        var preview = evaluator.result(Map.of(target, option));

        assertThat(preview.status()).isEqualTo(Status.NEEDS_CONFIRMATION);
        assertThat(preview.scopes().get(0).segments())
                .singleElement()
                .satisfies(
                        segment -> {
                            assertThat(segment.from()).isEqualTo(formatTime(start));
                            assertThat(segment.through()).isEqualTo(cutoff);
                            assertThat(segment.eligiblePolicyIds())
                                    .containsExactlyInAnyOrder("1", "2");
                        });
    }
}
