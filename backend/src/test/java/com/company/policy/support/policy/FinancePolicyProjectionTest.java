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
import com.company.policy.vo.ApplicantCatalogResponse;
import com.company.policy.vo.PolicyResponse.Snapshot;
import com.company.policy.vo.PolicySubsidyTimeline.Segment;
import com.company.policy.vo.PolicySubsidyTimeline.Track;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class FinancePolicyProjectionTest {
    private static final LocalDateTime START = LocalDateTime.parse("2026-12-01T00:00:00");
    private static final LocalDateTime AS_OF = START.plusSeconds(6);
    private static final SubsidyPlan FIXED =
            new SubsidyPlan("a", "FIXED", "99999999.99", null, null, null);
    private static final SubsidyPlan RATIO =
            new SubsidyPlan("b", "RATIO", null, "0.00", "0.01", "MERCHANT_CONTROL");
    private static final ApplicantCatalogResponse BLACK = goods("11", "黑色");
    private static final ApplicantCatalogResponse WHITE = goods("12", "白色");
    private static final List<ApplicantCatalogResponse> BOTH = List.of(BLACK, WHITE);

    @Test
    void coalescesAdoptionAcrossTheCutoffAndWritesExclusionsOnlyWhileAnotherMemberUsesThePolicy() {
        var source = retail(BOTH, List.of(card("COMMON", BOTH, FIXED, "PDD", null)));
        var black =
                track(
                        "RETAIL",
                        "PDD",
                        "11",
                        List.of(segment(0, 2, true), segment(2, 5, false), segment(5, null, true)),
                        List.of(segment(7, 10, true)));
        var white =
                track(
                        "RETAIL",
                        "PDD",
                        "12",
                        List.of(segment(0, 3, true), segment(3, 4, false), segment(4, null, true)),
                        List.of(segment(7, 10, true)));
        var rows = project(source, List.of(black, white), Map.of("11", "配置原名", "12", "配置原名"));
        assertThat(rows)
                .containsExactlyInAnyOrder(
                        retailCommon(0, 2), retailCommon(4, 9),
                        retailExclusion("黑色", 2, 2), retailExclusion("黑色", 4, 4));
    }

    @Test
    void specifiedUsesOnlyAdoptedSecondsAndKeepsBillionFieldsNullAndZeroQuantityExact() {
        var source =
                snapshot(
                        "BILLION",
                        BOTH,
                        List.of(card("SPECIFIED", List.of(WHITE), RATIO, "UNICOM", 0)));
        var track =
                track(
                        "BILLION",
                        "UNICOM",
                        "12",
                        List.of(segment(0, 2, false), segment(2, null, true)),
                        List.of());
        var rows = project(source, List.of(track), Map.of("12", "申报原名"));
        assertThat(rows)
                .containsExactly(
                        new FinancePolicyRow(
                                "ZC-000101",
                                "申报原名",
                                "白色",
                                "品牌",
                                "系列",
                                "机型",
                                "指定商品",
                                START.plusSeconds(2),
                                AS_OF,
                                "百亿补贴",
                                "联通",
                                null,
                                "比例",
                                null,
                                new BigDecimal("0.01"),
                                "商家配控",
                                new BigDecimal("0.00"),
                                null,
                                null,
                                null,
                                null,
                                0,
                                null));
    }

    @Test
    void missingNamesAndIncompatibleAdoptionForTheSameBiProductFailAtomically() {
        var goods = List.of(BLACK, goods("12", "黑色"));
        var source = retail(goods, List.of(card("COMMON", goods, FIXED, "PDD", null)));
        var tracks =
                List.of(
                        track("RETAIL", "PDD", "11", List.of(segment(0, 2, true)), List.of()),
                        track("RETAIL", "PDD", "12", List.of(segment(0, 2, false)), List.of()));
        assertThatThrownBy(() -> project(source, tracks, Map.of("11", "原名", "12", " ")))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("政策名");
        assertThatThrownBy(() -> project(source, tracks, Map.of("11", "原名", "12", "原名")))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("黑色");
    }

    @Test
    void usesEachPlatformAssignmentAndEachFrozenPolicyNameIndependently() {
        var targets =
                List.of(
                        new Target("3", "12GB", "256GB", "11"),
                        new Target("3", "12GB", "256GB", "12"));
        var card =
                new Card(
                        "two-platforms",
                        "COMMON",
                        true,
                        targets,
                        List.of(FIXED, RATIO),
                        List.of(
                                new PlatformAssignment("PDD", "a", null),
                                new PlatformAssignment("YUN_UNICOM", "b", null)));
        var form =
                new PolicyDraftRequest(
                        null,
                        "RETAIL",
                        List.of("PDD", "YUN_UNICOM"),
                        "SALES",
                        List.of("NATIONAL_SUB", "SELF_SUB"),
                        true,
                        false,
                        PolicyTimes.formatTime(START),
                        PolicyTimes.formatTime(START.plusDays(2)),
                        null,
                        List.of(),
                        new GoodsForm(List.of(card)));
        var source = new Snapshot("101", "ZC-000101", "1", "运营", 1, form, BOTH, null, null, true);
        var combined =
                new Track(
                        "RETAIL",
                        "PDD",
                        List.of("11", "12"),
                        List.of(),
                        List.of(segment(0, 2, true)),
                        List.of());
        var yunUnicom =
                track("RETAIL", "YUN_UNICOM", "12", List.of(segment(0, 2, true)), List.of());
        var rows = project(source, List.of(combined, yunUnicom), Map.of("11", "配置甲", "12", "配置乙"));
        assertThat(rows)
                .hasSize(3)
                .allSatisfy(
                        row -> {
                            assertThat(row.scope()).isEqualTo("配置通用");
                            assertThat(row.verificationType()).isEqualTo("销售");
                            assertThat(
                                            List.of(
                                                    row.nationalSubsidy(),
                                                    row.localSubsidy(),
                                                    row.selfSubsidy(),
                                                    row.estimated(),
                                                    row.contentScene()))
                                    .containsExactly(1, 0, 1, 1, 0);
                        });
        assertThat(rows)
                .filteredOn(row -> row.platformName().equals("拼多多"))
                .extracting(FinancePolicyRow::policyName)
                .containsExactlyInAnyOrder("配置甲", "配置乙");
        assertThat(rows)
                .filteredOn(row -> row.platformName().equals("云联通"))
                .singleElement()
                .satisfies(
                        row -> {
                            assertThat(row.policyName()).isEqualTo("配置乙");
                            assertThat(row.subsidyMethod()).isEqualTo("比例");
                            assertThat(row.subsidyRate()).isEqualByComparingTo("0.01");
                            assertThat(row.calculationBase()).isEqualTo("商家配控");
                            assertThat(row.maxSubsidyAmount()).isEqualByComparingTo("0.00");
                        });
    }

    @Test
    void aSelectedPriorPolicyMayRemainTheOnlyPayablePolicy() {
        var old = snapshot("BILLION", BOTH, List.of(card("COMMON", BOTH, FIXED, "PDD", null)));
        var laterWhite = frozenGoods("12", "新商品全名", "新品牌", "新系列", "新型号");
        var other =
                snapshot(
                        "BILLION",
                        List.of(laterWhite),
                        List.of(card("SPECIFIED", List.of(laterWhite), RATIO, "PDD", 1)));
        var newer =
                new Snapshot(
                        "102",
                        "ZC-000102",
                        other.applicantId(),
                        other.applicantName(),
                        other.submissionVersion(),
                        other.form(),
                        other.goods());
        var oldOnly =
                new Segment(
                        PolicyTimes.formatTime(START),
                        PolicyTimes.formatTime(START.plusSeconds(2)),
                        List.of("501"),
                        List.of("502"));
        var stack =
                new Segment(
                        PolicyTimes.formatTime(START.plusSeconds(2)),
                        PolicyTimes.formatTime(START.plusSeconds(4)),
                        List.of("501", "502"),
                        List.of());
        var tracks =
                List.of(
                        track("BILLION", "PDD", "11", List.of(segment(0, 4, true)), List.of()),
                        track("BILLION", "PDD", "12", List.of(oldOnly, stack), List.of()));
        var rows =
                FinancePolicyProjection.rows(
                        tracks,
                        Map.of("501", old, "502", newer),
                        Map.of("501", Map.of("11", "配置", "12", "配置"), "502", Map.of("12", "配置")),
                        AS_OF);
        assertThat(rows).hasSize(2);
        assertThat(rows)
                .filteredOn(row -> row.policyCode().equals("ZC-000101"))
                .singleElement()
                .satisfies(
                        row -> {
                            assertThat(row.scope()).isEqualTo("配置通用");
                            assertThat(row)
                                    .extracting(
                                            FinancePolicyRow::brandName,
                                            FinancePolicyRow::seriesName,
                                            FinancePolicyRow::modelName)
                                    .containsExactly("品牌", "系列", "机型");
                            assertThat(row.startAt()).isEqualTo(START);
                            assertThat(row.endAt()).isEqualTo(START.plusSeconds(3));
                        });
        assertThat(rows)
                .filteredOn(row -> row.policyCode().equals("ZC-000102"))
                .singleElement()
                .satisfies(
                        row -> {
                            assertThat(row.scope()).isEqualTo("指定商品");
                            assertThat(row)
                                    .extracting(
                                            FinancePolicyRow::brandName,
                                            FinancePolicyRow::seriesName,
                                            FinancePolicyRow::modelName,
                                            FinancePolicyRow::goodsName)
                                    .containsExactly("新品牌", "新系列", "新型号", "新商品全名");
                            assertThat(row.startAt()).isEqualTo(START.plusSeconds(2));
                        });
        // 单独刷新旧单时，回放带入新单，但无需读取新单的冻结名称。
        assertThat(project(old, tracks, Map.of("11", "配置", "12", "配置")))
                .extracting(FinancePolicyRow::policyCode)
                .containsExactly("ZC-000101");
    }

    @Test
    void sameNamedSpecifiedGoodsRequireIdenticalFinancialTerms() {
        var duplicate = goods("12", "黑色");
        var whole = List.of(BLACK, duplicate);
        var first = card("SPECIFIED", List.of(BLACK), RATIO, "PDD", 0);
        var capped = new SubsidyPlan("c", "RATIO", null, "200.00", "0.01", "MERCHANT_CONTROL");
        var second = card("SPECIFIED", List.of(duplicate), capped, "PDD", 0);
        var adopted =
                new Track(
                        "RETAIL",
                        "PDD",
                        List.of("11", "12"),
                        List.of(),
                        List.of(segment(0, 1, true)),
                        List.of());
        var names = Map.of("11", "同配置", "12", "同配置");
        assertThatThrownBy(
                        () ->
                                project(
                                        retail(whole, List.of(first, second)),
                                        List.of(adopted),
                                        names))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("黑色");
        var equalCap = new SubsidyPlan("d", "RATIO", null, "0", "0.01", "MERCHANT_CONTROL");
        var same = card("SPECIFIED", List.of(duplicate), equalCap, "PDD", 0);
        var rows = project(retail(whole, List.of(first, same)), List.of(adopted), names);
        assertThat(rows)
                .singleElement()
                .satisfies(
                        row -> {
                            assertThat(row.scope()).isEqualTo("指定商品");
                            assertThat(row.subsidyRate()).isEqualByComparingTo("0.01");
                        });
        var different = card("SPECIFIED", List.of(duplicate), FIXED, "PDD", 0);
        assertThatThrownBy(
                        () ->
                                project(
                                        retail(whole, List.of(first, different)),
                                        List.of(adopted),
                                        names))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("黑色");
        var differentQuantity = card("SPECIFIED", List.of(duplicate), RATIO, "PDD", 1);
        assertThatThrownBy(
                        () ->
                                project(
                                        retail(whole, List.of(first, differentQuantity)),
                                        List.of(adopted),
                                        names))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("黑色");
    }

    @ParameterizedTest
    @CsvSource({"品牌乙, 系列, 机型", "品牌, 系列乙, 机型", "品牌, 系列, 机型乙", "品牌, 系列, '机型　'"})
    void identicalPolicyAndGoodsNamesKeepPricesPerFrozenHierarchy(
            String brand, String series, String model) {
        var second = frozenGoods("12", "黑色", brand, series, model);
        var source =
                retail(
                        List.of(BLACK, second),
                        List.of(
                                card("SPECIFIED", List.of(BLACK), FIXED, "PDD", 1),
                                card("SPECIFIED", List.of(second), RATIO, "PDD", 0)));
        var track =
                new Track(
                        "RETAIL",
                        "PDD",
                        List.of("11", "12"),
                        List.of(),
                        List.of(segment(0, 2, true)),
                        List.of());
        var rows = project(source, List.of(track), Map.of("11", "同配置", "12", "同配置"));
        assertThat(rows)
                .extracting(
                        FinancePolicyRow::brandName,
                        FinancePolicyRow::seriesName,
                        FinancePolicyRow::modelName,
                        FinancePolicyRow::subsidyMethod,
                        FinancePolicyRow::declaredQuantity)
                .containsExactlyInAnyOrder(
                        tuple("品牌", "系列", "机型", "固定金额", 1), tuple(brand, series, model, "比例", 0));
    }

    @Test
    void genericAndExcludedGoodsMatchOnlyWithinTheirFrozenClassification() {
        var otherWhite = frozenGoods("13", "白色", "品牌", "系列", "另一型号");
        var otherBlack = frozenGoods("14", "黑色", "品牌", "系列", "另一型号");
        var source =
                retail(
                        List.of(BLACK, WHITE, otherWhite, otherBlack),
                        List.of(
                                card("COMMON", BOTH, FIXED, "PDD", null),
                                card("COMMON", List.of(otherWhite), RATIO, "PDD", null),
                                card("SPECIFIED", List.of(otherBlack), FIXED, "PDD", 0)));
        var adopted =
                new Track(
                        "RETAIL",
                        "PDD",
                        List.of("11", "13", "14"),
                        List.of(),
                        List.of(segment(0, 2, true)),
                        List.of());
        var excluded = track("RETAIL", "PDD", "12", List.of(segment(0, 2, false)), List.of());
        var rows =
                project(
                        source,
                        List.of(adopted, excluded),
                        Map.of("11", "配置原名", "12", "配置原名", "13", "配置原名", "14", "配置原名"));
        assertThat(rows)
                .extracting(
                        FinancePolicyRow::brandName,
                        FinancePolicyRow::seriesName,
                        FinancePolicyRow::modelName,
                        FinancePolicyRow::scope,
                        FinancePolicyRow::goodsName,
                        FinancePolicyRow::subsidyMethod)
                .containsExactlyInAnyOrder(
                        tuple("品牌", "系列", "机型", "配置通用", "", "固定金额"),
                        tuple("品牌", "系列", "机型", "通用排除", "白色", null),
                        tuple("品牌", "系列", "另一型号", "配置通用", "", "比例"),
                        tuple("品牌", "系列", "另一型号", "指定商品", "黑色", "固定金额"),
                        tuple("品牌", "系列", "另一型号", "通用排除", "黑色", null));
    }

    @Test
    void trailingAsciiSpacesInEachHierarchyNameCannotHideAConflict() {
        var padded = frozenGoods("12", "黑色 ", "品牌 ", "系列  ", "机型 ");
        var source =
                retail(
                        List.of(BLACK, padded),
                        List.of(
                                card("SPECIFIED", List.of(BLACK), FIXED, "PDD", 1),
                                card("SPECIFIED", List.of(padded), RATIO, "PDD", 0)));
        var track =
                new Track(
                        "RETAIL",
                        "PDD",
                        List.of("11", "12"),
                        List.of(),
                        List.of(segment(0, 2, true)),
                        List.of());
        assertThatThrownBy(() -> project(source, List.of(track), Map.of("11", "配置", "12", "配置 ")))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("黑色");
    }

    @ParameterizedTest
    @MethodSource("invalidHierarchyNames")
    void rejectsInvalidFrozenHierarchyEvenWhenTheGoodsWillHaveNoPayableRow(
            String brand, String series, String model, String field) {
        var chosen = List.of(frozenGoods("12", "名称齐全", brand, series, model));
        var source = retail(chosen, List.of(card("COMMON", chosen, FIXED, "PDD", null)));
        assertThatThrownBy(() -> project(source, List.of(), Map.of("12", "配置原名")))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("12")
                .hasMessageContaining(field);
    }

    private static Stream<Arguments> invalidHierarchyNames() {
        return Stream.of(
                Arguments.of(null, "系列", "机型", "品牌"),
                Arguments.of("品牌", "", "机型", "系列"),
                Arguments.of("品牌", "系列", "\u3000\t", "型号"),
                Arguments.of("\u00a0", "系列", "机型", "品牌"),
                Arguments.of("品牌", "\u2007\u202f", "机型", "系列"),
                Arguments.of("品牌", "系列", "\u0085", "型号"),
                Arguments.of("𠀀".repeat(51), "系列", "机型", "品牌"),
                Arguments.of("品牌", "𠀀".repeat(65), "机型", "系列"),
                Arguments.of("品牌", "系列", "𠀀".repeat(101), "型号"));
    }

    @Test
    void writesUnmodifiedFrozenNamesAtTheirCodePointLimits() {
        String brand = "𠀀".repeat(50);
        String series = "　Ａ" + "𠀀".repeat(60) + "乙 ";
        String model = "𠀀".repeat(96) + "（Ａ） ";
        var chosen = List.of(frozenGoods("12", "完整商品名", brand, series, model));
        var source = retail(chosen, List.of(card("SPECIFIED", chosen, FIXED, "PDD", 0)));
        var track = track("RETAIL", "PDD", "12", List.of(segment(0, 2, true)), List.of());
        assertThat(project(source, List.of(track), Map.of("12", "单独的政策名")))
                .singleElement()
                .extracting(
                        FinancePolicyRow::brandName,
                        FinancePolicyRow::seriesName,
                        FinancePolicyRow::modelName)
                .containsExactly(brand, series, model);
    }

    @Test
    void capAloneCanSeparateCommonPeriodsAndNamedTermsForDifferentFrozenGoods() {
        var larger =
                new ApplicantCatalogResponse(
                        "12", "1", "品牌", "2", "系列", "3", "机型", "16GB", "512GB", "白色大容量", "白色",
                        true);
        var capped = new SubsidyPlan("c", "RATIO", null, "150.25", "0.01", "MERCHANT_CONTROL");
        var source =
                retail(
                        List.of(BLACK, larger),
                        List.of(
                                card("COMMON", List.of(BLACK), RATIO, "PDD", null),
                                card("COMMON", List.of(larger), capped, "PDD", null)));
        var black =
                track(
                        "RETAIL",
                        "PDD",
                        "11",
                        List.of(segment(0, 2, true), segment(2, 4, false), segment(4, 5, true)),
                        List.of());
        var white =
                track(
                        "RETAIL",
                        "PDD",
                        "12",
                        List.of(segment(0, 1, false), segment(1, 4, true), segment(4, 5, false)),
                        List.of());
        var rows = project(source, List.of(black, white), Map.of("11", "相同分类", "12", "相同分类"));
        var generic = rows.stream().filter(row -> row.scope().equals("配置通用")).toList();
        assertThat(generic)
                .extracting(FinancePolicyRow::startAt)
                .containsExactly(START, START.plusSeconds(2), START.plusSeconds(4));
        assertThat(generic)
                .extracting(FinancePolicyRow::maxSubsidyAmount)
                .containsExactly(
                        new BigDecimal("0.00"), new BigDecimal("150.25"), new BigDecimal("0.00"));
        var named = rows.stream().filter(row -> row.scope().equals("指定商品")).toList();
        assertThat(named)
                .hasSize(2)
                .allSatisfy(
                        row -> {
                            assertThat(row.startAt()).isEqualTo(START.plusSeconds(1));
                            assertThat(row.endAt()).isEqualTo(row.startAt());
                        });
        assertThat(named)
                .filteredOn(row -> row.goodsName().equals("白色大容量"))
                .extracting(FinancePolicyRow::maxSubsidyAmount)
                .containsExactly(new BigDecimal("150.25"));
        assertThat(rows)
                .filteredOn(row -> row.scope().equals("通用排除"))
                .extracting(FinancePolicyRow::maxSubsidyAmount)
                .containsOnlyNulls();
    }

    @Test
    void specifiedMemberOfTheSameBiClassCannotAccidentallyMatchItsOwnGenericRow() {
        var source =
                snapshot(
                        "BILLION",
                        BOTH,
                        List.of(
                                card("COMMON", List.of(BLACK), FIXED, "PDD", null),
                                card("SPECIFIED", List.of(WHITE), RATIO, "PDD", 2)));
        var tracks =
                List.of(
                        track("BILLION", "PDD", "11", List.of(segment(0, 3, true)), List.of()),
                        track(
                                "BILLION",
                                "PDD",
                                "12",
                                List.of(segment(0, 1, false), segment(1, 3, true)),
                                List.of()));
        var rows = project(source, tracks, Map.of("11", "同配置", "12", "同配置"));
        assertThat(rows)
                .extracting(FinancePolicyRow::scope)
                .containsExactlyInAnyOrder("配置通用", "通用排除", "指定商品");
        assertThat(rows)
                .filteredOn(row -> row.scope().equals("通用排除"))
                .singleElement()
                .satisfies(
                        row -> {
                            assertThat(row.goodsName()).isEqualTo("白色");
                            assertThat(row.startAt()).isEqualTo(START);
                            assertThat(row.endAt()).isEqualTo(START.plusSeconds(2));
                            assertThat(row.verificationType()).isNull();
                            assertThat(row.contentScene()).isNull();
                        });
        assertThat(rows)
                .filteredOn(row -> row.scope().equals("指定商品"))
                .singleElement()
                .extracting(FinancePolicyRow::startAt)
                .isEqualTo(START.plusSeconds(1));
    }

    @Test
    void fallsBackToNamedGoodsOnlyDuringOverlappingDifferentCommonPrices() {
        var larger =
                new ApplicantCatalogResponse(
                        "12", "1", "品牌", "2", "系列", "3", "机型", "16GB", "512GB", "大容量白色", "白色",
                        true);
        var source =
                retail(
                        List.of(BLACK, larger),
                        List.of(
                                card("COMMON", List.of(BLACK), FIXED, "PDD", null),
                                card("COMMON", List.of(larger), RATIO, "PDD", null)));
        var tracks =
                List.of(
                        track("RETAIL", "PDD", "11", List.of(segment(0, 5, true)), List.of()),
                        track(
                                "RETAIL",
                                "PDD",
                                "12",
                                List.of(
                                        segment(0, 1, false),
                                        segment(1, 3, true),
                                        segment(3, 5, false)),
                                List.of()));
        var rows = project(source, tracks, Map.of("11", "配置原名", "12", "配置原名"));
        assertThat(rows)
                .hasSize(6)
                .contains(
                        retailCommon(0, 0),
                        retailCommon(3, 4),
                        retailExclusion("大容量白色", 0, 0),
                        retailExclusion("大容量白色", 3, 4));
        var individual = rows.stream().filter(row -> row.scope().equals("指定商品")).toList();
        assertThat(individual)
                .hasSize(2)
                .allSatisfy(
                        row -> {
                            assertThat(row.startAt()).isEqualTo(START.plusSeconds(1));
                            assertThat(row.endAt()).isEqualTo(START.plusSeconds(2));
                        });
        assertThat(individual)
                .filteredOn(row -> row.goodsName().equals("黑色"))
                .singleElement()
                .extracting(FinancePolicyRow::fixedAmount)
                .isEqualTo(new BigDecimal("99999999.99"));
        assertThat(individual)
                .filteredOn(row -> row.goodsName().equals("大容量白色"))
                .singleElement()
                .extracting(FinancePolicyRow::subsidyRate)
                .isEqualTo(new BigDecimal("0.01"));
    }

    @Test
    void namedAndCommonMembersWithIdenticalNamesAndChargesCanShareOneNamedRow() {
        var second = goods("12", "黑色");
        var source =
                retail(
                        List.of(BLACK, second),
                        List.of(
                                card("COMMON", List.of(BLACK), FIXED, "PDD", null),
                                card("SPECIFIED", List.of(second), FIXED, "PDD", null)));
        var tracks =
                List.of(
                        new Track(
                                "RETAIL",
                                "PDD",
                                List.of("11", "12"),
                                List.of(),
                                List.of(segment(0, 2, true)),
                                List.of()));
        assertThat(project(source, tracks, Map.of("11", "原名", "12", "原名")))
                .singleElement()
                .satisfies(
                        row -> {
                            assertThat(row.scope()).isEqualTo("指定商品");
                            assertThat(row.goodsName()).isEqualTo("黑色");
                            assertThat(row.fixedAmount()).isEqualByComparingTo("99999999.99");
                        });
    }

    @Test
    void rightOpenEndImmediatelyAfterMaximumMysqlSecondIsSupported() {
        var source = retail(BOTH, List.of(card("COMMON", BOTH, FIXED, "PDD", null)));
        var lastSecond =
                new Segment(
                        "9999-12-31T23:59:59+08:00",
                        "+10000-01-01T00:00:00+08:00",
                        List.of("501"),
                        List.of());
        var track =
                new Track(
                        "RETAIL",
                        "PDD",
                        List.of("11", "12"),
                        List.of(),
                        List.of(),
                        List.of(lastSecond));
        var rows = project(source, List.of(track), Map.of("11", "原名", "12", "原名"));
        assertThat(rows)
                .singleElement()
                .satisfies(
                        row -> {
                            assertThat(row.startAt())
                                    .isEqualTo(LocalDateTime.parse("9999-12-31T23:59:59"));
                            assertThat(row.endAt()).isEqualTo(row.startAt());
                        });
    }

    @Test
    void anUnverifiedCommonSelectionIsLimitedToItsFrozenAdoptedGoods() {
        var original = retail(BOTH, List.of(card("COMMON", BOTH, FIXED, "PDD", null)));
        var partial =
                new Snapshot(
                        original.id(),
                        original.policyCode(),
                        original.applicantId(),
                        original.applicantName(),
                        original.submissionVersion(),
                        original.form(),
                        original.goods());
        var tracks =
                List.of(
                        track("RETAIL", "PDD", "11", List.of(segment(0, 2, false)), List.of()),
                        track("RETAIL", "PDD", "12", List.of(segment(0, 2, true)), List.of()));
        assertThat(project(partial, tracks, Map.of("11", "原名", "12", "原名")))
                .singleElement()
                .satisfies(
                        row -> {
                            assertThat(row.scope()).isEqualTo("指定商品");
                            assertThat(row.goodsName()).isEqualTo("白色");
                            assertThat(row.declaredQuantity()).isNull();
                        });
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"100000000.00", "150.001", "-0.01"})
    void rejectsMissingNegativeOrUnrepresentableRatioCaps(String cap) {
        var plan = new SubsidyPlan("c", "RATIO", null, cap, "1.00", "POLICY_PRICE");
        var source = retail(BOTH, List.of(card("SPECIFIED", List.of(WHITE), plan, "PDD", null)));
        var track = track("RETAIL", "PDD", "12", List.of(segment(0, 1, true)), List.of());
        assertThatThrownBy(() -> project(source, List.of(track), Map.of("12", "原名")))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("每台补贴上限");
    }

    @ParameterizedTest
    @ValueSource(strings = {"100000000.00", "0.001", "-1.00", "1E+2"})
    void rejectsFixedAmountsOutsideTheDeclaredDecimalFormat(String amount) {
        var plan = new SubsidyPlan("bad", "FIXED", amount, null, null, null);
        var source = retail(BOTH, List.of(card("COMMON", BOTH, plan, "PDD", null)));
        var track = track("RETAIL", "PDD", "11", List.of(segment(0, 3, true)), List.of());
        assertThatThrownBy(() -> project(source, List.of(track), Map.of("11", "原名", "12", "原名")))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("固定补贴金额");
    }

    private static FinancePolicyRow retailCommon(int start, int end) {
        return new FinancePolicyRow(
                "ZC-000101",
                "配置原名",
                "",
                "品牌",
                "系列",
                "机型",
                "配置通用",
                START.plusSeconds(start),
                START.plusSeconds(end),
                "零售补贴",
                "拼多多",
                "激活",
                "固定金额",
                new BigDecimal("99999999.99"),
                null,
                null,
                null,
                0,
                0,
                0,
                0,
                null,
                1);
    }

    private static FinancePolicyRow retailExclusion(String name, int start, int end) {
        return new FinancePolicyRow(
                "ZC-000101",
                "配置原名",
                name,
                "品牌",
                "系列",
                "机型",
                "通用排除",
                START.plusSeconds(start),
                START.plusSeconds(end),
                "零售补贴",
                "拼多多",
                "激活",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                1);
    }

    private static List<FinancePolicyRow> project(
            Snapshot snapshot, List<Track> tracks, Map<String, String> names) {
        return FinancePolicyProjection.rows(
                tracks, Map.of("501", snapshot), Map.of("501", names), AS_OF);
    }

    private static Track track(
            String channel,
            String platform,
            String id,
            List<Segment> actual,
            List<Segment> planned) {
        return new Track(channel, platform, List.of(id), List.of(), actual, planned);
    }

    private static Segment segment(int start, Integer end, boolean adopted) {
        return new Segment(
                PolicyTimes.formatTime(START.plusSeconds(start)),
                end == null ? null : PolicyTimes.formatTime(START.plusSeconds(end)),
                adopted ? List.of("501") : List.of("700"),
                adopted ? List.of("700") : List.of("501"));
    }

    private static Snapshot retail(List<ApplicantCatalogResponse> goods, List<Card> cards) {
        return snapshot("RETAIL", goods, cards);
    }

    private static Snapshot snapshot(
            String channel, List<ApplicantCatalogResponse> goods, List<Card> cards) {
        boolean retail = channel.equals("RETAIL");
        var platforms =
                cards.stream()
                        .flatMap(card -> card.platformAssignments().stream())
                        .map(PlatformAssignment::platformCode)
                        .distinct()
                        .toList();
        var form =
                new PolicyDraftRequest(
                        null,
                        channel,
                        platforms,
                        retail ? "ACTIVATION" : null,
                        retail ? List.of() : null,
                        retail ? false : null,
                        retail ? true : null,
                        PolicyTimes.formatTime(START),
                        PolicyTimes.formatTime(START.plusDays(2)),
                        null,
                        List.of(),
                        new GoodsForm(cards));
        return new Snapshot("101", "ZC-000101", "1", "运营", 1, form, goods, null, null, true);
    }

    private static Card card(
            String type,
            List<ApplicantCatalogResponse> goods,
            SubsidyPlan plan,
            String platform,
            Integer quantity) {
        return new Card(
                type + goods.get(0).goodsId(),
                type,
                false,
                goods.stream()
                        .map(g -> new Target(g.spuId(), g.ram(), g.rom(), g.goodsId()))
                        .toList(),
                List.of(plan),
                List.of(new PlatformAssignment(platform, plan.key(), quantity)));
    }

    private static ApplicantCatalogResponse goods(String id, String name) {
        return new ApplicantCatalogResponse(
                id, "1", "品牌", "2", "系列", "3", "机型", "12GB", "256GB", name, name, true);
    }

    private static ApplicantCatalogResponse frozenGoods(
            String id, String name, String brand, String series, String model) {
        return new ApplicantCatalogResponse(
                id, "4", brand, "5", series, "6", model, "12GB", "256GB", name, name, true);
    }
}
