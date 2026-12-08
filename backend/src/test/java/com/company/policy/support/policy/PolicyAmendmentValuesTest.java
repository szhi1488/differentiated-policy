package com.company.policy.support.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.company.policy.common.exception.ApiException;
import com.company.policy.dto.PolicyAmendmentRequest;
import com.company.policy.dto.PolicyAmendmentRequest.Edit;
import com.company.policy.dto.PolicyDraftRequest;
import com.company.policy.dto.PolicyDraftRequest.Card;
import com.company.policy.dto.PolicyDraftRequest.GoodsForm;
import com.company.policy.dto.PolicyDraftRequest.Link;
import com.company.policy.dto.PolicyDraftRequest.PlatformAssignment;
import com.company.policy.dto.PolicyDraftRequest.SubsidyPlan;
import com.company.policy.dto.PolicyDraftRequest.Target;
import com.company.policy.entity.PolicyConsent;
import com.company.policy.entity.PolicyLateSubmission;
import com.company.policy.vo.ApplicantCatalogResponse;
import com.company.policy.vo.PolicyAmendmentResponse.FieldChange;
import com.company.policy.vo.PolicyResponse.Snapshot;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class PolicyAmendmentValuesTest {
    private static final String START = "2026-10-01T09:00:00+08:00";
    private static final String END = "2026-10-22T23:59:59+08:00";
    private static final String ACTUAL_START = "2026-10-05T00:00:00+08:00";
    private static final String ACTUAL_END = "2026-10-20T23:59:59+08:00";
    private static final JsonMapper JSON =
            JsonMapper.builder().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

    @Test
    void sharedPlanChangesOnlyTheAssignedPlatformsAndFrozenGoodsOfItsOwnCard() {
        var approved = original();
        var result =
                PolicyAmendmentValues.apply(
                        approved,
                        ACTUAL_START,
                        ACTUAL_END,
                        request(null, null, new Edit("common", "shared", "fixedAmount", "25.50")));

        assertThat(result.timeChanged()).isFalse();
        var change = result.changes().get(0);
        assertThat(result.changes()).hasSize(1);
        assertThat(change.field()).isEqualTo("fixedAmount");
        assertThat(change.cardKey()).isEqualTo("common");
        assertThat(change.planKey()).isEqualTo("shared");
        assertThat(change.after()).isEqualTo("25.5");
        assertThat(change.platformCodes()).containsExactly("JD", "PDD");
        assertThat(change.goodsNames()).containsExactly("提交时原名", "提交时原名");
        assertThat(change.goodsIds()).containsExactly("9007199254740994", "9007199254740993");
        var cards = result.snapshot().form().goodsForm().cards();
        var originalCards = approved.form().goodsForm().cards();
        assertThat(cards.get(0).subsidyPlans().get(0).fixedAmount()).isEqualTo("25.5");
        assertThat(originalCards.get(0).subsidyPlans().get(0).fixedAmount()).isEqualTo("10.00");
        assertThat(cards.get(0).platformAssignments())
                .isEqualTo(originalCards.get(0).platformAssignments());
        assertThat(cards.get(0).targets()).isEqualTo(originalCards.get(0).targets());
        assertThat(cards.get(0).subsidyPlans().subList(1, 3))
                .isEqualTo(originalCards.get(0).subsidyPlans().subList(1, 3));
        assertThat(cards.get(1)).isEqualTo(originalCards.get(1));
        assertThat(result.snapshot())
                .usingRecursiveComparison()
                .ignoringFields("form")
                .isEqualTo(approved);
        assertThat(result.snapshot().form())
                .usingRecursiveComparison()
                .ignoringFields("startTime", "endTime", "goodsForm.cards")
                .isEqualTo(approved.form());
        assertThat(result.snapshot().form().startTime()).isEqualTo(ACTUAL_START);
        assertThat(result.snapshot().form().endTime()).isEqualTo(ACTUAL_END);
        assertThat(approved.form().endTime()).isEqualTo(END);
    }

    @Test
    void ratioPriceBaseAndCapCanChangeTogetherWithoutChangingModeOrQuantity() {
        var result =
                PolicyAmendmentValues.apply(
                        original(),
                        START,
                        END,
                        request(
                                null,
                                null,
                                new Edit("common", "percent", "ratio", "999.99"),
                                new Edit("common", "percent", "priceBase", "LOCAL_ACTUAL"),
                                new Edit("common", "percent", "maxSubsidyAmount", "0.00")));
        assertThat(result.snapshot().form().goodsForm().cards().get(0).subsidyPlans().get(1))
                .isEqualTo(
                        new SubsidyPlan("percent", "RATIO", null, "0", "999.99", "LOCAL_ACTUAL"));
        assertThat(result.changes())
                .extracting(FieldChange::field)
                .containsExactlyInAnyOrder("ratio", "priceBase", "maxSubsidyAmount");
        assertThat(result.changes())
                .allSatisfy(change -> assertThat(change.platformCodes()).containsExactly("TMALL"));
    }

    @Test
    void mixedEditsKeepTheOriginalRepresentationOfANumericallyUnchangedValue() {
        var result =
                PolicyAmendmentValues.apply(
                        original(),
                        START,
                        END,
                        request(
                                null,
                                null,
                                new Edit("common", "percent", "ratio", "03.2"),
                                new Edit("common", "percent", "maxSubsidyAmount", "155.50")));
        assertThat(result.changes())
                .extracting(FieldChange::field)
                .containsExactly("maxSubsidyAmount");
        assertThat(
                        result.snapshot()
                                .form()
                                .goodsForm()
                                .cards()
                                .get(0)
                                .subsidyPlans()
                                .get(1)
                                .ratio())
                .isEqualTo("3.20");
    }

    @Test
    void datesAreComparedAgainstTheActualWindowAtSecondPrecision() {
        String next = "2026-10-20T23:59:58+08:00";
        var result =
                PolicyAmendmentValues.apply(
                        original(), ACTUAL_START, ACTUAL_END, request(next, null));
        assertThat(result.timeChanged()).isTrue();
        assertThat(result.changes())
                .containsExactly(
                        new FieldChange(
                                "startTime",
                                null,
                                null,
                                ACTUAL_START,
                                next,
                                List.of(),
                                List.of(),
                                List.of()));
        assertThat(result.snapshot().form().startTime()).isEqualTo(next);
        assertThat(result.snapshot().form().endTime()).isEqualTo(ACTUAL_END);

        var extend =
                PolicyAmendmentValues.apply(
                        result.snapshot(), next, ACTUAL_END, request(null, END));
        assertThat(extend.changes())
                .containsExactly(
                        new FieldChange(
                                "endTime",
                                null,
                                null,
                                ACTUAL_END,
                                END,
                                List.of(),
                                List.of(),
                                List.of()));
    }

    @Test
    void unchangedOrDuplicateEditsCannotProduceARecord() {
        var same = new Edit("common", "shared", "fixedAmount", "010.0");
        assertInvalid(request(ACTUAL_START, ACTUAL_END, same));
        assertInvalid(request(null, null));
        var real = new Edit("common", "shared", "fixedAmount", "20");
        assertInvalid(request(null, null, real, real));
        assertInvalid(request(null, null, same, real));
    }

    @ParameterizedTest
    @CsvSource({
        "missing, shared, fixedAmount, 15", "common, missing, fixedAmount, 15",
        "common, unused, fixedAmount, 15", "common, shared, ratio, 20",
        "common, percent, fixedAmount, 15", "common, shared, priceBase, RETAIL_PRICE",
        "common, shared, maxSubsidyAmount, 1", "common, percent, priceBase, UNRECOGNIZED",
        "common, shared, quantity, 5", "common, shared, subsidyMode, RATIO",
        "common, shared, fixedAmount, -1", "common, percent, ratio, 1000",
        "common, shared, fixedAmount, 100000000", "common, percent, maxSubsidyAmount, 0.001",
        "common, shared, fixedAmount, 1e2", "common, percent, ratio, ''"
    })
    void rejectsFieldsOutsideTheOriginalPlanAndValuesOutsideSubmissionBounds(
            String cardKey, String planKey, String field, String value) {
        assertInvalid(request(null, null, new Edit(cardKey, planKey, field, value)));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                ACTUAL_START,
                START,
                "2026-10-20T00:00:00Z",
                "2026-10-20T00:00:00.100+08:00",
                "2026-02-29T08:00:00+08:00",
                "2026-10-20T24:00:00+08:00",
                "0001-01-01T00:00:00+08:00"
            })
    void rejectsInvalidOrUnorderedAmendedDates(String end) {
        assertInvalid(request(null, end));
    }

    @Test
    void anAlreadyEmptyExecutionWindowStillAllowsEditingItsSignedSubsidy() {
        var result =
                PolicyAmendmentValues.apply(
                        original(),
                        ACTUAL_START,
                        START,
                        request(
                                null,
                                null,
                                new Edit("specified", "shared", "fixedAmount", "99999999.99")));
        assertThat(result.timeChanged()).isFalse();
        assertThat(result.snapshot().form().endTime()).isEqualTo(START);
        assertThat(result.changes().get(0).goodsIds()).containsExactly("3");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"goods\":[]}", "{\"subsidyEdits\":[{\"quantity\":1}]}",
                "{\"selections\":[{\"eligiblePolicyIds\":[]}]}", "{\"recordVersion\":\"1\"}",
                "{\"submissionVersion\":1.0}", "{\"subsidyEdits\":[{\"value\":12.5}]}",
                "{\"subsidyEdits\":[{\"planKey\":1}]}",
                        "{\"selections\":[{\"selectedPolicyIds\":[9007199254740993]}]}"
            })
    void rejectsForgedOrCoercedRequestFieldsEvenIfTheGlobalMapperIgnoresUnknownProperties(
            String body) {
        assertThatThrownBy(() -> JSON.readValue(body, PolicyAmendmentRequest.class))
                .isInstanceOf(JsonProcessingException.class);
    }

    @Test
    void readsOnlyTheDeclaredSparseRequestIncludingStringIds() throws Exception {
        var body =
                """
                {"recordVersion":4,"submissionVersion":2,"scopeToken":"scope", "confirmationToken":"done",
                 "subsidyEdits":[{"cardKey":"common","planKey":"shared","field":"fixedAmount","value":"10.00"}],
                 "selections":[{"key":"one","selectedPolicyIds":["9007199254740993"]}]}
                """;
        assertThat(JSON.readValue(body, PolicyAmendmentRequest.class))
                .isEqualTo(
                        new PolicyAmendmentRequest(
                                4,
                                2,
                                List.of(new Edit("common", "shared", "fixedAmount", "10.00")),
                                null,
                                null,
                                "scope",
                                List.of(
                                        new PolicyAmendmentRequest.Selection(
                                                "one", List.of("9007199254740993"))),
                                "done"));
    }

    private static PolicyAmendmentRequest request(String from, String through, Edit... edits) {
        return new PolicyAmendmentRequest(4, 2, List.of(edits), from, through, null, null, null);
    }

    private static void assertInvalid(PolicyAmendmentRequest request) {
        assertThatThrownBy(
                        () ->
                                PolicyAmendmentValues.apply(
                                        original(), ACTUAL_START, ACTUAL_END, request))
                .isInstanceOf(ApiException.class)
                .extracting("code")
                .isEqualTo("POLICY_VALIDATION_FAILED");
    }

    private static Snapshot original() {
        var shared = new SubsidyPlan("shared", "FIXED", "10.00", null, null, null);
        var common =
                new Card(
                        "common",
                        "COMMON",
                        true,
                        List.of(target("9007199254740994"), target("9007199254740993")),
                        List.of(
                                shared,
                                new SubsidyPlan(
                                        "percent", "RATIO", null, "100.00", "3.20", "POLICY_PRICE"),
                                new SubsidyPlan("unused", "FIXED", "2", null, null, null)),
                        List.of(
                                new PlatformAssignment("JD", "shared", null),
                                new PlatformAssignment("TMALL", "percent", null),
                                new PlatformAssignment("PDD", "shared", null)));
        var specified =
                new Card(
                        "specified",
                        "SPECIFIED",
                        false,
                        List.of(target("3")),
                        List.of(shared),
                        List.of(new PlatformAssignment("PDD", "shared", 0)));
        var form =
                new PolicyDraftRequest(
                        4,
                        "RETAIL",
                        List.of("JD", "TMALL", "PDD"),
                        "SALES",
                        List.of(),
                        false,
                        false,
                        START,
                        END,
                        "按签署条款",
                        List.of(new Link("FILE", null, "file-1", "凭证.pdf")),
                        new GoodsForm(List.of(common, specified)));
        return new Snapshot(
                "123",
                "ZC-000123",
                "7",
                "张三",
                2,
                form,
                List.of(
                        good("3", "其他卡商品", true),
                        good("9007199254740993", "提交时原名", true),
                        good("9007199254740994", "提交时原名", false)),
                new PolicyConsent(4, List.of(), List.of()),
                "ZC-000010",
                true,
                new PolicyLateSubmission("补提", START, START, "5", "李四"));
    }

    private static Target target(String id) {
        return new Target("19", "8GB", "256GB", id);
    }

    private static ApplicantCatalogResponse good(String id, String name, boolean onSale) {
        return new ApplicantCatalogResponse(
                id, "1", "品牌", "2", "系列", "19", "型号", "8GB", "256GB", name, "白", onSale);
    }
}
