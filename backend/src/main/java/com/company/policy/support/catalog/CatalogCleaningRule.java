package com.company.policy.support.catalog;

import static com.company.policy.support.catalog.CatalogText.normalize;
import static com.company.policy.support.catalog.CatalogText.stripWhitespace;

import com.company.policy.entity.SourceGoodsItem;
import com.company.policy.vo.CatalogCleaningResponse.Candidate;
import com.company.policy.vo.CatalogCleaningResponse.Evidence;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class CatalogCleaningRule {
    public static final String EXCLUSION = "RULE_EXCLUSION";
    public static final String DIRECT_EXCLUSION = "DIRECT_EXCLUSION";
    public static final String CORRECT_SOURCE = "CORRECT_SOURCE";
    private static final Pattern DIRECT_TERMS = Pattern.compile("工厂代发|简易演示样机|全套演示样机");
    private static final Pattern SKU =
            Pattern.compile(
                    "([1-9][0-9]?)\\s*(?:GB?)?\\s*\\+\\s*([1-9][0-9]{0,7})\\s*(TB?|GB?)?",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern SPEC_IN_NAME =
            Pattern.compile(
                    "(?<![0-9])" + SKU.pattern() + "(?![0-9A-Z])", Pattern.CASE_INSENSITIVE);
    private static final Pattern ACCESSORY =
            Pattern.compile("(?i)(^|[/>|])\\s*IOT\\s*&\\s*配件\\s*($|[/>|])");
    private static final Pattern TITLE_MARKERS =
            Pattern.compile(
                    "大地探索家卫星通信套装版|卫星通信版|探索家卫星版|卫星版"
                            + "|简易样机|全套样机|演示样机|展示机|样机|原神定制版|限定版|定制版|典藏版"
                            + "|套装版|套装|礼盒|至尊版|移动版|运营商版|国际版|海外版|港版|【[A-Z]】|简装版|简装",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern COLOR = Pattern.compile("[\\p{IsHan}]{1,16}");
    private static final Pattern COLOR_BEFORE_SPEC =
            Pattern.compile(
                    "(?:^|[\\s(]|(?<=[A-Za-z0-9]))([\\p{IsHan}]{1,16}(?:[\\s/、|]+[\\p{IsHan}]{1,16})*)\\s*\\)?$");
    private static final Pattern CAPACITY_TAIL =
            Pattern.compile(
                    "([0-9]+)\\s*(?:GB?)?\\s*\\+\\s*[1-9][0-9]{0,7}\\s*(?:TB?|GB?)?$",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern NOT_COLOR =
            Pattern.compile(
                    "手机|型号|机型|货品|商品|系列|版本|定制|限定|样机|套装|简装|标配|默认|无颜色|未知|随机|原装|配件|活力版|版$|全新|裸机|官换|翻新|代发");

    private CatalogCleaningRule() {}

    /** 逐字段记录排除词、货号或货品名的 FIS 后缀，以及完整匹配的组合装分类。 */
    private static Candidate directExclusion(SourceGoodsItem source) {
        List<Evidence> hits = new ArrayList<>();
        for (var field :
                List.of(
                        new Evidence("goodsName", source.getGoodsName()),
                        new Evidence("goodsNo", source.getGoodsNo()),
                        new Evidence("skuName", source.getSkuName()),
                        new Evidence("cateName", source.getCateName()),
                        new Evidence("cateFullName", source.getCateFullName()),
                        new Evidence("goodsField1", source.getGoodsField1()),
                        new Evidence("goodsField4", source.getGoodsField4()),
                        new Evidence("goodsField5", source.getGoodsField5()))) {
            if (field.value() != null) {
                var terms =
                        DIRECT_TERMS
                                .matcher(field.value())
                                .results()
                                .map(MatchResult::group)
                                .collect(Collectors.toCollection(LinkedHashSet::new));
                if (("goodsNo".equals(field.field()) || "goodsName".equals(field.field()))
                        && stripWhitespace(field.value()).endsWith("FIS")) {
                    terms.add("FIS");
                }
                if ("cateName".equals(field.field())
                        && "组合装".equals(stripWhitespace(field.value()))) {
                    terms.add("组合装");
                }
                if (!terms.isEmpty()) {
                    hits.add(new Evidence(field.field(), String.join("、", terms)));
                }
            }
        }
        if (hits.isEmpty()) {
            return null;
        }
        return new Candidate(
                null,
                null,
                null,
                null,
                List.of(),
                source.getGoodsName(),
                source.getSkuName(),
                DIRECT_EXCLUSION,
                "来源命中直接排除词「" + hits.get(0).value() + "」。",
                "EXCLUDE",
                List.copyOf(hits));
    }

    public static Candidate parse(SourceGoodsItem source) {
        var excluded = directExclusion(source);
        if (excluded != null) {
            return excluded;
        }
        String name = normalize(source.getGoodsName());
        String sku = normalize(source.getSkuName());
        String category = normalize(source.getCateName());
        String path = normalize(source.getCateFullName());
        String field4 = source.getGoodsField4();
        String series = directoryName(stripWhitespace(field4), 64);
        var evidence =
                new ArrayList<>(
                        List.of(
                                new Evidence("goodsField4", field4),
                                new Evidence("goodsField1", source.getGoodsField1()),
                                new Evidence("cateName", source.getCateName()),
                                new Evidence("skuName", source.getSkuName()),
                                new Evidence("goodsName", source.getGoodsName())));
        if (!path.isEmpty()) {
            evidence.add(new Evidence("cateFullName", source.getCateFullName()));
        }
        var names = new Names(source.getGoodsName(), source.getSkuName());
        String exclusion = exclusion(category, path, normalize(field4));
        if (Boolean.TRUE.equals(source.getIsPackageGood())) {
            evidence.add(new Evidence("isPackageGood", "true"));
            exclusion = "吉客云标记为组合商品。";
        }
        if (Boolean.TRUE.equals(source.getIsBlockup())) {
            evidence.add(new Evidence("isBlockup", "true"));
            exclusion = "吉客云标记 SKU 已停用。";
        }

        Matcher skuCapacity = SKU.matcher(sku);
        String checkedSpec = skuCapacity.matches() ? spec(skuCapacity) : null;
        // 按原文识别末尾的半角或全角大写 A，再规范化机型和配置。
        String policyName = stripWhitespace(source.getGoodsField1());
        boolean markedA = policyName.endsWith("A") || policyName.endsWith("Ａ");
        if (markedA) {
            policyName = policyName.substring(0, policyName.length() - 1);
        }
        var policy = splitPolicyName(normalize(policyName), category, checkedSpec);
        String sourceModel = directoryName(policy.model(), 100);
        String model = sourceModel;
        if (markedA && sourceModel != null) {
            model = directoryName(CatalogText.withAMarker(sourceModel), 100);
        }
        String spec = policy.spec();
        String tail = titleAfterModel(name, category, sourceModel);
        if (tail == null) {
            String unbrandedTitle =
                    "OPPO手机".equals(source.getBrandName())
                            ? name.replaceFirst("(?i)^OPPO\\s*", "")
                            : name.replaceFirst("(?i)^(?:ONEPLUS|一加)\\s*", "");
            if (!unbrandedTitle.equals(name)) {
                tail = titleAfterModel(unbrandedTitle, category, sourceModel);
            }
        }
        String title = tail == null ? name : tail;
        var titleSpecs = SPEC_IN_NAME.matcher(title).results().toList();
        var colors = titleColor(title, tail != null, titleSpecs);
        if (exclusion != null) {
            return result(
                    null, null, null, colors, names, EXCLUSION, exclusion, "EXCLUDE", evidence);
        }

        if (series == null || model == null || spec == null) {
            return result(
                    series,
                    model,
                    spec,
                    colors,
                    names,
                    "SOURCE_FIELDS_INVALID",
                    "商品系列须为 1 至 64 字，政策名须能唯一拆出机型和配置，入库机型含标记最多 100 字。请修正吉客云原文并重新导入。",
                    CORRECT_SOURCE,
                    evidence);
        }
        if (!sourceModel.equalsIgnoreCase(category)) {
            return result(
                    series,
                    model,
                    spec,
                    colors,
                    names,
                    "MODEL_EVIDENCE_CONFLICT",
                    "吉客云分类名称缺失或与政策名中的机型不一致，请修正后重新导入。",
                    CORRECT_SOURCE,
                    evidence);
        }
        if (!sameMemory(spec, checkedSpec)) {
            return result(
                    series,
                    model,
                    spec,
                    colors,
                    names,
                    "SPEC_CONFLICT",
                    "吉客云 SKU 名须为完整的内存和存储配置，且与政策名末尾的配置等值。请修正后重新导入。",
                    CORRECT_SOURCE,
                    evidence);
        }
        if (colors.confirmed() == null) {
            String message =
                    colors.candidates().size() > 1
                            ? "发现多个颜色候选，请确认其中一个。"
                            : colors.candidates().isEmpty() ? "原文中没有可识别的颜色。" : "已找到颜色候选，请确认。";
            return review(series, model, spec, colors, names, "COLOR_UNCERTAIN", message, evidence);
        }
        return result(
                series,
                model,
                spec,
                colors,
                names,
                null,
                "政策名中的机型和配置已分别与分类名称及 SKU 名核对，商品名中的颜色唯一。",
                null,
                evidence);
    }

    private static String directoryName(String value, int maxLength) {
        return value == null || value.isEmpty() || value.length() > maxLength ? null : value;
    }

    private record PolicyParts(String model, String spec) {
        private static final PolicyParts UNKNOWN = new PolicyParts(null, null);
    }

    private static PolicyParts splitPolicyName(String policy, String category, String checkedSpec) {
        // 支持完整配置外的括号，机型自身的括号原样保留。
        if (policy.endsWith(")")) {
            int opening = policy.lastIndexOf('(');
            if (opening >= 0) {
                String enclosed = policy.substring(opening + 1, policy.length() - 1).strip();
                if (SKU.matcher(enclosed).matches()) {
                    policy = policy.substring(0, opening).stripTrailing() + " " + enclosed;
                }
            }
        }
        var tail = CAPACITY_TAIL.matcher(policy);
        if (!tail.find() || SKU.matcher(policy).matches()) {
            return PolicyParts.UNKNOWN;
        }
        int runStart = tail.start(1);
        int runEnd = tail.end(1);
        // 明确以空格分隔的合法配置直接取政策原文，辅助字段仅做核对。
        if (runStart > 0
                && Character.isWhitespace(policy.charAt(runStart - 1))
                && runEnd - runStart <= 2) {
            return policyParts(policy, runStart);
        }

        var possible = new ArrayList<PolicyParts>();
        var supported = new ArrayList<PolicyParts>();
        // 型号末位和 RAM 都可能是数字，如 A116+256 有 A11/6 和 A1/16 两种切法。
        for (int start = Math.max(runStart, runEnd - 2); start < runEnd; start++) {
            var parts = policyParts(policy, start);
            if (parts != PolicyParts.UNKNOWN) {
                boolean modelMatches = parts.model().equalsIgnoreCase(category);
                boolean specMatches = sameMemory(parts.spec(), checkedSpec);
                if (runStart == 0) {
                    if (modelMatches && specMatches) {
                        return parts;
                    }
                    continue;
                }
                possible.add(parts);
                if (modelMatches || specMatches) {
                    supported.add(parts);
                }
            }
        }
        if (possible.size() == 1) {
            return possible.get(0);
        }
        return supported.size() == 1 ? supported.get(0) : PolicyParts.UNKNOWN;
    }

    private static PolicyParts policyParts(String policy, int start) {
        var match = SKU.matcher(policy.substring(start));
        String model = policy.substring(0, start).strip();
        if (model.isEmpty() || !match.matches() || memory(spec(match)) == null) {
            return PolicyParts.UNKNOWN;
        }
        return new PolicyParts(model, spec(match));
    }

    private static ColorMatch titleColor(
            String title, boolean matchedModel, List<MatchResult> specs) {
        String before = specs.isEmpty() ? title : title.substring(0, specs.get(0).start()).strip();
        String after =
                specs.isEmpty() ? "" : title.substring(specs.get(specs.size() - 1).end()).strip();
        if (before.endsWith("(") && after.startsWith(")")) {
            before = before.substring(0, before.length() - 1).strip();
            after = after.substring(1).strip();
        }
        before = withoutTitleMarkers(before);
        after = withoutTitleMarkers(after);
        if (!matchedModel && !specs.isEmpty()) {
            var suffix = COLOR_BEFORE_SPEC.matcher(before);
            before = suffix.find() ? suffix.group(1) : "";
        }
        String confirmed =
                matchedModel && specs.size() <= 1
                        ? color(before.isEmpty() ? after : after.isEmpty() ? before : "")
                        : null;
        if (confirmed != null) {
            return new ColorMatch(confirmed, List.of(confirmed));
        }
        var candidates = new LinkedHashSet<String>();
        if (matchedModel || !specs.isEmpty()) {
            addColors(candidates, before);
        } else if (before.endsWith(")") && before.lastIndexOf('(') >= 0) {
            addColors(candidates, before.substring(before.lastIndexOf('(')));
        }
        for (int i = 1; i < specs.size(); i++) {
            addColors(
                    candidates,
                    withoutTitleMarkers(
                            title.substring(specs.get(i - 1).end(), specs.get(i).start())));
        }
        addColors(candidates, after);
        return new ColorMatch(null, List.copyOf(candidates));
    }

    private static void addColors(LinkedHashSet<String> candidates, String text) {
        String fragment = text.strip().replaceFirst("^\\(([^()]+)\\)$", "$1");
        for (String value : fragment.split("[\\s/、|]+")) {
            String candidate = color(value.strip());
            if (candidate != null) {
                candidates.add(candidate);
            }
        }
    }

    private static String withoutTitleMarkers(String text) {
        return TITLE_MARKERS.matcher(text).replaceAll("").strip();
    }

    public static Candidate confirmColor(String color, Candidate original) {
        return new Candidate(
                original.seriesName(),
                original.modelName(),
                original.spec(),
                color,
                List.of(color),
                original.displayGoodsName(),
                original.displaySkuName(),
                null,
                "已按来源政策名和系列归类，审核人已确认颜色。",
                null,
                original.evidence());
    }

    public static Candidate issue(
            Candidate candidate, String code, String explanation, String action) {
        return new Candidate(
                candidate.seriesName(),
                candidate.modelName(),
                candidate.spec(),
                candidate.colorName(),
                candidate.colorCandidates(),
                candidate.displayGoodsName(),
                candidate.displaySkuName(),
                code,
                explanation,
                action,
                candidate.evidence());
    }

    private static String exclusion(String category, String path, String series) {
        if (category.contains("组合装") || path.contains("组合装")) {
            return "分类命中组合装。";
        }
        if (ACCESSORY.matcher(category).find() || ACCESSORY.matcher(path).find()) {
            return "分类命中 IOT&配件。";
        }
        if (series.replace(" ", "").contains("手机-一加(高成本折扣)")) {
            return "自定义字段 4 命中一加高成本折扣标签。";
        }
        return null;
    }

    private static Candidate review(
            String series,
            String model,
            String spec,
            ColorMatch colors,
            Names names,
            String code,
            String reason,
            List<Evidence> evidence) {
        return result(series, model, spec, colors, names, code, reason, "REVIEW", evidence);
    }

    private static Candidate result(
            String series,
            String model,
            String spec,
            ColorMatch colors,
            Names names,
            String code,
            String reason,
            String action,
            List<Evidence> evidence) {
        String candidate = colors.candidates().size() == 1 ? colors.candidates().get(0) : null;
        return new Candidate(
                series,
                model,
                spec,
                candidate,
                colors.candidates(),
                names.goods(),
                names.sku(),
                code,
                reason,
                action,
                List.copyOf(evidence));
    }

    private static String titleAfterModel(String title, String category, String model) {
        String tail = afterModel(title, category);
        return tail == null && model != null ? afterModel(title, model) : tail;
    }

    private static String afterModel(String text, String model) {
        if (model.isEmpty()) {
            return null;
        }
        String prefix =
                model.replace(" ", "")
                        .codePoints()
                        .mapToObj(c -> Pattern.quote(Character.toString(c)))
                        .collect(Collectors.joining(" *"));
        Matcher match = Pattern.compile("^" + prefix, Pattern.CASE_INSENSITIVE).matcher(text);
        return match.find() ? text.substring(match.end()).strip() : null;
    }

    public static Memory memory(String value) {
        if (value == null) {
            return null;
        }
        Matcher match = SKU.matcher(value);
        if (!match.matches()) {
            return null;
        }
        long storage = Long.parseLong(match.group(2));
        String unit = match.group(3);
        if (unit != null && Character.toUpperCase(unit.charAt(0)) == 'T') {
            storage *= 1024;
        }
        return storage > 99_999_999 ? null : new Memory(match.group(1) + "GB", storage + "GB");
    }

    public record Memory(String ram, String rom) {}

    private static boolean sameMemory(String left, String right) {
        Memory memory = memory(left);
        return memory != null && memory.equals(memory(right));
    }

    private static String spec(MatchResult match) {
        String unit = match.group(3);
        return match.group(1)
                + "GB+"
                + match.group(2)
                + (unit != null && Character.toUpperCase(unit.charAt(0)) == 'T' ? "TB" : "GB");
    }

    private static String color(String value) {
        String candidate = value.replaceFirst("^\\(([^()]+)\\)$", "$1").strip();
        return COLOR.matcher(candidate).matches() && !NOT_COLOR.matcher(candidate).find()
                ? candidate
                : null;
    }

    private record Names(String goods, String sku) {}

    private record ColorMatch(String confirmed, List<String> candidates) {}
}
