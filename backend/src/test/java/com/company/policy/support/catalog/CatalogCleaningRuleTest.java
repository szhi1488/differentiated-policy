package com.company.policy.support.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.policy.entity.SourceGoodsItem;
import com.company.policy.vo.CatalogCleaningResponse.Evidence;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class CatalogCleaningRuleTest {
    @ParameterizedTest
    @CsvSource({"A11-FIS, , goodsNo", ", 'A11 星耀黑 FIS　', goodsName"})
    void directlyExcludesAFisSuffixOnEitherGoodsField(
            String goodsNo, String goodsName, String matchedField) {
        var item = source(null, null, null);
        item.setGoodsNo(goodsNo);
        item.setGoodsName(goodsName);

        var candidate = CatalogCleaningRule.parse(item);

        assertThat(candidate.code()).isEqualTo(CatalogCleaningRule.DIRECT_EXCLUSION);
        assertThat(candidate.suggestedAction()).isEqualTo("EXCLUDE");
        assertThat(candidate.evidence()).containsExactly(new Evidence(matchedField, "FIS"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"A11-FIS-01", "A11-fis"})
    void keepsGoodsWithFisInTheModelOrOtherSourceFields(String goodsNo) {
        var item = source("A11 FIS 8+256", "A11 FIS", "8+256");
        item.setGoodsNo(goodsNo);
        item.setGoodsName("A11 FIS 星耀黑 8+256");
        item.setGoodsField5("FIS");

        assertThat(CatalogCleaningRule.parse(item).suggestedAction()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"组合装", "　组合装 "})
    void directlyExcludesTheExactPackageCategory(String category) {
        var candidate = CatalogCleaningRule.parse(source(null, category, null));

        assertThat(candidate.code()).isEqualTo(CatalogCleaningRule.DIRECT_EXCLUSION);
        assertThat(candidate.suggestedAction()).isEqualTo("EXCLUDE");
        assertThat(candidate.evidence()).containsExactly(new Evidence("cateName", "组合装"));
    }

    @ParameterizedTest
    @CsvSource({"手机组合装, OPPO手机", "A11, OPPO手机/组合装/A11"})
    void sendsPartialCategoryAndPathMatchesForExclusionReview(String category, String path) {
        var item = source("A11 8+256", category, "8+256");
        item.setCateFullName(path);

        assertThat(CatalogCleaningRule.parse(item).code()).isEqualTo(CatalogCleaningRule.EXCLUSION);
    }

    @Test
    void usesPolicyModelAndCapacityAndTheExactSeriesField() {
        var item = source(" Ｆｉｎｄ　Ｘ８　１６ＧＢ＋１ＴＢ ", "Find X8", "16+1024");
        item.setGoodsField4("　旗舰Ａ  手机　");
        item.setGoodsName("OPPO Find X8 星耀黑 8+256");
        item.setCateFullName("OPPO手机/其他系列/其他型号");

        var candidate = CatalogCleaningRule.parse(item);

        assertThat(candidate.suggestedAction()).isNull();
        assertThat(candidate.seriesName()).isEqualTo("旗舰Ａ  手机");
        assertThat(candidate.modelName()).isEqualTo("Find X8");
        assertThat(candidate.spec()).isEqualTo("16GB+1TB");
        assertThat(candidate.colorName()).isEqualTo("星耀黑");
    }

    @Test
    void resolvesAdjacentDigitsUsingTheModelAndCapacityEvidence() {
        var candidate = CatalogCleaningRule.parse(source("A116+256", "A11", "6+256"));

        assertThat(candidate.suggestedAction()).isNull();
        assertThat(candidate.modelName()).isEqualTo("A11");
        assertThat(candidate.spec()).isEqualTo("6GB+256GB");
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "Find X9s Pro 12+256A | Find X9s Pro | Find X9s Pro（A）",
                "Find X9s Pro（12+256） A | Find X9s Pro | Find X9s Pro（A）",
                "Find X9s Pro 12+256Ａ | Find X9s Pro | Find X9s Pro（A）",
                "Find X9s Pro（A） 12+256A | Find X9s Pro(A) | Find X9s Pro（A）",
                "Find X9s Pro(A) 12+256 | Find X9s Pro(A) | Find X9s Pro(A)",
                "A512+256A | A5 | A5（A）",
                "型号A 12+256 | 型号A | 型号A"
            })
    void marksTheCatalogModelOnlyForATrailingAInThePolicyName(
            String policy, String category, String expectedModel) {
        var item = source(policy, category, "12+256");
        item.setGoodsName(category + " 白色 12+256");
        item.setGoodsField5("A");

        var candidate = CatalogCleaningRule.parse(item);

        assertThat(candidate.suggestedAction()).isNull();
        assertThat(candidate.modelName()).isEqualTo(expectedModel);
        assertThat(candidate.spec()).isEqualTo("12GB+256GB");
        assertThat(candidate.colorName()).isEqualTo("白色");
    }

    @ParameterizedTest
    @CsvSource({
        "Find X9, 12+256, MODEL_EVIDENCE_CONFLICT",
        "Find X9s Pro, 16+256, SPEC_CONFLICT",
        "Find X9s Pro, 12+256A, SPEC_CONFLICT"
    })
    void stillRequiresMatchingSourceEvidenceForMarkedModels(
            String category, String sku, String issue) {
        var candidate = CatalogCleaningRule.parse(source("Find X9s Pro 12+256A", category, sku));

        assertThat(candidate.suggestedAction()).isEqualTo("CORRECT_SOURCE");
        assertThat(candidate.code()).isEqualTo(issue);
    }

    @Test
    void readsColorFromTitleWithoutRequiringItsOwnCapacity() {
        var item = source("A11 8+256", "A11", "8+256");
        item.setGoodsName("A11 星耀黑");

        var candidate = CatalogCleaningRule.parse(item);

        assertThat(candidate.suggestedAction()).isNull();
        assertThat(candidate.colorName()).isEqualTo("星耀黑");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"OPPO Find X8 红色 蓝色 8+256", "其他机型 红色 蓝色 8+256", "Find X8 红色 8+128 蓝色 8+256"})
    void doesNotChooseTheLastColorInATitle(String goodsName) {
        var item = source("Find X8 8+256", "Find X8", "8+256");
        item.setGoodsName(goodsName);
        var candidate = CatalogCleaningRule.parse(item);

        assertThat(candidate.suggestedAction()).isEqualTo("REVIEW");
        assertThat(candidate.colorCandidates()).containsExactly("红色", "蓝色");
    }

    @Test
    void leavesAnUnrecognizedTitlesColorCandidateForReview() {
        var item = source("Find X8 8+256", "Find X8", "8+256");
        item.setGoodsName("未知型号 星耀黑 8+256");
        var candidate = CatalogCleaningRule.parse(item);

        assertThat(candidate.suggestedAction()).isEqualTo("REVIEW");
        assertThat(candidate.colorCandidates()).contains("星耀黑");
        assertThat(candidate.modelName()).isEqualTo("Find X8");
    }

    @Test
    void preservesThePolicyNamesOwnBrandPrefix() {
        var item = source("OPPO A11 8+256", "A11", "8+256");
        var candidate = CatalogCleaningRule.parse(item);

        assertThat(candidate.modelName()).isEqualTo("OPPO A11");
        assertThat(candidate.suggestedAction()).isEqualTo("CORRECT_SOURCE");
    }

    @Test
    void rejectsConflictingBoundariesInOneDigitRun() {
        var candidate = CatalogCleaningRule.parse(source("A116+256", "A11", "16+256"));

        assertThat(candidate.suggestedAction()).isEqualTo("CORRECT_SOURCE");
        assertThat(candidate.modelName()).isNull();
        assertThat(candidate.spec()).isNull();
    }

    @Test
    void allowsANumericModelJoinedToCapacityOnlyWithBothIndependentChecks() {
        var item = source("1312+256", "13", "12+256");
        item.setGoodsName("13 星耀黑 12+256");
        var candidate = CatalogCleaningRule.parse(item);

        assertThat(candidate.suggestedAction()).isNull();
        assertThat(candidate.modelName()).isEqualTo("13");
        assertThat(candidate.spec()).isEqualTo("12GB+256GB");
    }

    @Test
    void doesNotGuessNumericModelsOrSplitAPureCapacity() {
        var inconsistent = CatalogCleaningRule.parse(source("1312+256", "13", "2+256"));
        var pureCapacity = CatalogCleaningRule.parse(source("12+256", "1", "2+256"));

        for (var candidate : List.of(inconsistent, pureCapacity)) {
            assertThat(candidate.suggestedAction()).isEqualTo("CORRECT_SOURCE");
            assertThat(candidate.modelName()).isNull();
        }
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "INT | INT 8+256",
                "任意新名字 | 任意新名字 8+256",
                "1537 | 15378+256",
                "X19 2027 | X19 2027 8+256",
                "X19 (研发样式.#2) | X19 (研发样式.#2)(8GB+256GB)",
                "A11 8+256 | A11 8+256 8+256",
                "A11 8+256/ | A11 8+256/8+256",
                "X 1+2 3+4 | X 1+2 3+48+256"
            })
    void usesTheEntireModelPrefixRegardlessOfItsWordsDigitsOrSymbols(String model, String policy) {
        var item = source(policy, model, "8+256");
        item.setGoodsName(model + " 星耀黑 8+256");

        var candidate = CatalogCleaningRule.parse(item);

        assertThat(candidate.suggestedAction()).isNull();
        assertThat(candidate.modelName()).isEqualTo(model);
        assertThat(candidate.spec()).isEqualTo("8GB+256GB");
        assertThat(candidate.colorName()).isEqualTo("星耀黑");
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "A11 | 12+512 | MODEL_EVIDENCE_CONFLICT",
                "A11 8+256 | 8+256/12+512 | SPEC_CONFLICT"
            })
    void requiresTheFullPrefixAndOnlyTheFinalConfigurationAsEvidence(
            String category, String sku, String issue) {
        var candidate = CatalogCleaningRule.parse(source("A11 8+256 12+512", category, sku));

        assertThat(candidate.suggestedAction()).isEqualTo("CORRECT_SOURCE");
        assertThat(candidate.modelName()).isEqualTo("A11 8+256");
        assertThat(candidate.spec()).isEqualTo("12GB+512GB");
        assertThat(candidate.code()).isEqualTo(issue);
    }

    @Test
    void keepsAnExplicitPolicyBoundaryEvenWhenBothChecksDisagree() {
        var candidate = CatalogCleaningRule.parse(source("Reon17 Pro 12+256", "Reno17", "16+512"));

        assertThat(candidate.suggestedAction()).isEqualTo("CORRECT_SOURCE");
        assertThat(candidate.modelName()).isEqualTo("Reon17 Pro");
        assertThat(candidate.spec()).isEqualTo("12GB+256GB");
        assertThat(candidate.colorName()).isEqualTo("星耀黑");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(
            strings = {
                "8+256",
                "8+256A",
                "无配置A",
                "无配置",
                "A11 8+256 未知后缀",
                "A11 8+256a",
                "A11 8+256B",
                "A11 8+256Ⓐ",
                "A11 8+256AA"
            })
    void doesNotSubstituteOtherFieldsForAnInvalidPolicyName(String policyName) {
        var candidate = CatalogCleaningRule.parse(source(policyName, "A11", "8+256"));

        assertThat(candidate.suggestedAction()).isEqualTo("CORRECT_SOURCE");
        assertThat(candidate.modelName() == null || candidate.spec() == null).isTrue();
    }

    @Test
    void doesNotFillOrOverrideSeriesFromCategoryPath() {
        var item = source("A11 8+256", "A11", "8+256");
        item.setGoodsField4("  ");
        item.setCateFullName("OPPO手机/A系列/A11");
        var candidate = CatalogCleaningRule.parse(item);

        assertThat(candidate.suggestedAction()).isEqualTo("CORRECT_SOURCE");
        assertThat(candidate.seriesName()).isNull();
        assertThat(candidate.modelName()).isEqualTo("A11");
    }

    @Test
    void clearsOverlongIdentityValues() {
        String model = "型".repeat(101);
        var item = source(model + " 8+256", model, "8+256");
        item.setGoodsField4("类".repeat(65));
        var candidate = CatalogCleaningRule.parse(item);

        assertThat(candidate.suggestedAction()).isEqualTo("CORRECT_SOURCE");
        assertThat(candidate.seriesName()).isNull();
        assertThat(candidate.modelName()).isNull();
    }

    @Test
    void acceptsCompleteModelNamesUpToTheCatalogLimit() {
        String model = "型".repeat(100);
        var item = source(model + " 8+256", model, "8+256");
        item.setGoodsName(model + " 星耀黑 8+256");

        assertThat(CatalogCleaningRule.parse(item).modelName()).isEqualTo(model);
        assertThat(CatalogCleaningRule.parse(item).suggestedAction()).isNull();
    }

    @Test
    void countsTheAMarkerInTheCatalogModelLengthLimit() {
        String model = "型".repeat(98);
        var candidate = CatalogCleaningRule.parse(source(model + " 8+256A", model, "8+256"));

        assertThat(candidate.suggestedAction()).isEqualTo("CORRECT_SOURCE");
        assertThat(candidate.modelName()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "12GB", "12+512", "8+256/12+512"})
    void requiresAnEquivalentSingleSkuCapacity(String sku) {
        var candidate = CatalogCleaningRule.parse(source("A11 8+256", "A11", sku));

        assertThat(candidate.suggestedAction()).isEqualTo("CORRECT_SOURCE");
        assertThat(candidate.modelName()).isEqualTo("A11");
        assertThat(candidate.spec()).isEqualTo("8GB+256GB");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "A11 Pro", "K10活力版"})
    void requiresAnEquivalentCategoryModel(String category) {
        var candidate = CatalogCleaningRule.parse(source("K10 8+256", category, "8+256"));

        assertThat(candidate.suggestedAction()).isEqualTo("CORRECT_SOURCE");
        assertThat(candidate.modelName()).isEqualTo("K10");
    }

    @ParameterizedTest
    @ValueSource(strings = {"一加Ace5 至尊版", "一加Ace5 限定版", "一加Ace5 简装版"})
    void keepsTheCompleteModelWordingBeforeTheCapacity(String model) {
        var item = source(model + " 16+256", model, "16+256");
        item.setGoodsName(model + " 星耀黑 16+256");
        var candidate = CatalogCleaningRule.parse(item);

        assertThat(candidate.suggestedAction()).isNull();
        assertThat(candidate.modelName()).isEqualTo(model);
        assertThat(candidate.spec()).isEqualTo("16GB+256GB");
        item.setCateName("一加Ace5");
        assertThat(CatalogCleaningRule.parse(item).suggestedAction()).isEqualTo("CORRECT_SOURCE");
    }

    @ParameterizedTest
    @ValueSource(strings = {"12+256", "12+256 简装版", "12+256 限定版"})
    void rejectsPolicyNamesWithTextAfterTheCapacity(String sku) {
        var candidate = CatalogCleaningRule.parse(source("Reno16 12+256 简装", "Reno16", sku));

        assertThat(candidate.suggestedAction()).isEqualTo("CORRECT_SOURCE");
        assertThat(candidate.spec()).isNull();
    }

    @Test
    void ignoresTitleOnlyPackagingWhenConfirmingTheColor() {
        var item = source("Reno16 12+256", "Reno16", "12+256");
        item.setGoodsName("Reno16 星耀黑 12+256 简装版");
        var candidate = CatalogCleaningRule.parse(item);

        assertThat(candidate.suggestedAction()).isNull();
        assertThat(candidate.modelName()).isEqualTo("Reno16");
        assertThat(candidate.colorName()).isEqualTo("星耀黑");
        assertThat(candidate.displayGoodsName()).isEqualTo(item.getGoodsName());
        item.setSkuName("12+256 简装版");
        assertThat(CatalogCleaningRule.parse(item).suggestedAction()).isEqualTo("CORRECT_SOURCE");
    }

    @ParameterizedTest
    @ValueSource(strings = {"至尊版", "青春版"})
    void doesNotUseATitleOnlyModelLabelAsTheProductColor(String label) {
        var item = source("一加Ace5 16+256", "一加Ace5", "16+256");
        item.setGoodsName("一加Ace5 " + label + " 16+256");
        var candidate = CatalogCleaningRule.parse(item);

        assertThat(candidate.modelName()).isEqualTo("一加Ace5");
        assertThat(candidate.suggestedAction()).isEqualTo("REVIEW");
        assertThat(candidate.colorCandidates()).isEmpty();
    }

    private static SourceGoodsItem source(String policyName, String category, String sku) {
        var source = new SourceGoodsItem();
        source.setBrandName("OPPO手机");
        source.setGoodsField4("A系列");
        source.setGoodsField1(policyName);
        source.setCateName(category);
        source.setSkuName(sku);
        source.setGoodsName("A11 星耀黑 8+256");
        return source;
    }
}
