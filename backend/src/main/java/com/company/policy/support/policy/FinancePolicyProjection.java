package com.company.policy.support.policy;

import static com.company.policy.support.policy.PolicyFormValidation.invalid;

import com.company.policy.dto.PolicyDraftRequest;
import com.company.policy.dto.PolicyDraftRequest.SubsidyPlan;
import com.company.policy.vo.ApplicantCatalogResponse;
import com.company.policy.vo.PolicyResponse.Snapshot;
import com.company.policy.vo.PolicySubsidyTimeline.Segment;
import com.company.policy.vo.PolicySubsidyTimeline.Track;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** 将逐商品回放结果和获批轮次的冻结商品卡转换为财务条款。 */
public final class FinancePolicyProjection {
    private FinancePolicyProjection() {}

    /** 仅为 snapshotsByAuditId 内的轮次出数，其他参与逐段选单的轮次只用于回放。 */
    public static List<FinancePolicyRow> rows(
            List<Track> tracks,
            Map<String, Snapshot> snapshotsByAuditId,
            Map<String, Map<String, String>> policyNamesByAuditId,
            LocalDateTime asOf) {
        var rounds = new HashMap<String, Round>();
        snapshotsByAuditId.forEach(
                (id, snapshot) ->
                        rounds.put(
                                id,
                                new Round(
                                        snapshot,
                                        policyNamesByAuditId.getOrDefault(id, Map.of()))));
        for (var track : tracks) {
            for (var segment : track.segments()) apply(track, segment, asOf, rounds);
            for (var segment : track.plannedSegments()) apply(track, segment, asOf, rounds);
        }
        var rows = new ArrayList<FinancePolicyRow>();
        for (var round : rounds.values()) {
            for (var group : round.groups.values()) group.appendRows(rows);
        }
        rows.sort(
                Comparator.comparing(FinancePolicyRow::policyCode)
                        .thenComparing(FinancePolicyRow::policyName)
                        .thenComparing(FinancePolicyRow::channel)
                        .thenComparing(FinancePolicyRow::platformName)
                        .thenComparing(FinancePolicyRow::startAt)
                        .thenComparing(FinancePolicyRow::scope)
                        .thenComparing(FinancePolicyRow::goodsName)
                        .thenComparing(FinancePolicyRow::brandName)
                        .thenComparing(FinancePolicyRow::seriesName)
                        .thenComparing(FinancePolicyRow::modelName));
        return List.copyOf(rows);
    }

    private static void apply(
            Track track, Segment segment, LocalDateTime asOf, Map<String, Round> rounds) {
        var start = PolicyFormValidation.time(segment.startAt());
        // 合法的最大截止秒对应 +10000 年的右开端点，不能把这个端点当成入库的政策时间。
        LocalDateTime until;
        try {
            until =
                    segment.endAt() == null
                            ? asOf.withNano(0).plusSeconds(1)
                            : LocalDateTime.parse(segment.endAt(), PolicyTimes.FORMAT);
        } catch (DateTimeParseException ex) {
            throw invalid("财经明细的执行时段结束时间无效。");
        }
        if (start == null || !until.isAfter(start) || until.minusSeconds(1).getYear() > 9999)
            throw invalid("财经明细的执行时段无效。");
        for (var id : segment.adoptedAuditLogIds()) {
            var round = rounds.get(id);
            if (round != null) round.apply(track, start, until, true);
        }
        for (var id : segment.excludedAuditLogIds()) {
            var round = rounds.get(id);
            if (round != null) round.apply(track, start, until, false);
        }
    }

    private record PlatformGoods(String platform, String goodsId) {}

    private record Hierarchy(String brandName, String seriesName, String modelName) {
        private static final Pattern NON_WHITESPACE =
                Pattern.compile("\\S", Pattern.UNICODE_CHARACTER_CLASS);

        static Hierarchy from(ApplicantCatalogResponse goods) {
            String field = "商品 " + goods.goodsId() + " 的冻结";
            return new Hierarchy(
                    required(goods.brandName(), field + "品牌", 50),
                    required(goods.seriesName(), field + "系列", 64),
                    required(goods.modelName(), field + "型号", 100));
        }

        private static String required(String value, String field, int limit) {
            if (value != null && !NON_WHITESPACE.matcher(value).find())
                throw invalid(field + "为空。");
            return requireName(value, field, limit);
        }

        Hierarchy biKey() {
            return new Hierarchy(biName(brandName), biName(seriesName), biName(modelName));
        }
    }

    private record GroupKey(String platform, String policyName, Hierarchy hierarchy) {}

    private record Member(
            String policyName, String name, Hierarchy hierarchy, boolean common, Price price) {}

    private record Price(
            String method,
            BigDecimal fixed,
            BigDecimal rate,
            String calculationBase,
            BigDecimal maxSubsidyAmount,
            Integer quantity) {
        static Price of(SubsidyPlan plan, Integer quantity) {
            if (plan == null) throw invalid("获批商品卡缺少分配给该平台的补贴方案。");
            PolicyFormValidation.validatePlan(plan, true, true);
            if ("FIXED".equals(plan.subsidyMode())) {
                return new Price(
                        "固定金额",
                        new BigDecimal(plan.fixedAmount()).setScale(2),
                        null,
                        null,
                        null,
                        quantity);
            }
            return new Price(
                    "比例",
                    null,
                    new BigDecimal(plan.ratio()).setScale(2),
                    PolicyChangeDescription.priceBaseLabel(plan.priceBase()),
                    new BigDecimal(plan.maxSubsidyAmount()).setScale(2),
                    quantity);
        }
    }

    private static final class Round {
        final Snapshot snapshot;
        final Map<PlatformGoods, Group> byGoods = new HashMap<>();
        final Map<GroupKey, Group> groups = new HashMap<>();

        Round(Snapshot snapshot, Map<String, String> names) {
            this.snapshot = snapshot;
            var catalog = new HashMap<String, ApplicantCatalogResponse>();
            for (var goods : snapshot.goods()) catalog.put(goods.goodsId(), goods);
            var form = snapshot.form();
            for (var card : form.goodsForm().cards()) {
                boolean commonCard = "COMMON".equals(card.cardType());
                if (!commonCard && !"SPECIFIED".equals(card.cardType()))
                    throw invalid("获批商品卡类型无效。");
                // 整组校验是写通用行的依据，缺少这一证明时只能逐件写该轮实际选中的商品。
                boolean common = commonCard && snapshot.wholeConfigurationSelection();
                var plans = new HashMap<String, SubsidyPlan>();
                for (var plan : card.subsidyPlans()) plans.put(plan.key(), plan);
                for (var assignment : card.platformAssignments()) {
                    String platform = assignment.platformCode();
                    Integer quantity = assignment.quantity();
                    if (quantity != null && (commonCard || quantity < 0))
                        throw invalid("平台申报数量只允许指定商品填写非负整数。");
                    var price = Price.of(plans.get(assignment.planKey()), quantity);
                    for (var target : card.targets()) {
                        var id = target.goodsId();
                        var goods = catalog.get(id);
                        if (goods == null
                                || !Objects.equals(goods.spuId(), target.spuId())
                                || !Objects.equals(goods.ram(), target.ram())
                                || !Objects.equals(goods.rom(), target.rom()))
                            throw invalid("获批商品 " + id + " 缺少对应配置的冻结商品资料。");
                        String policyName =
                                requireName(names.get(id), "商品 " + id + " 的冻结政策名", 1024);
                        String goodsName =
                                requireName(goods.goodsName(), "商品 " + id + " 的冻结商品名称", 512);
                        var hierarchy = Hierarchy.from(goods);
                        var key = new GroupKey(platform, biName(policyName), hierarchy.biKey());
                        var group =
                                groups.computeIfAbsent(
                                        key,
                                        unused -> new Group(snapshot.policyCode(), platform, form));
                        if (byGoods.putIfAbsent(new PlatformGoods(platform, id), group) != null)
                            throw invalid("同一获批轮次在同一平台重复选择了商品 " + id + "。");
                        group.members.put(
                                id, new Member(policyName, goodsName, hierarchy, common, price));
                    }
                }
            }
        }

        void apply(Track track, LocalDateTime start, LocalDateTime until, boolean adopted) {
            if (!snapshot.form().perspective().equals(track.perspective()))
                throw invalid("财经回放轨道的渠道与获批轮次不一致。");
            for (var id : track.goodsIds()) {
                var group = byGoods.get(new PlatformGoods(track.platformCode(), id));
                if (group == null) throw invalid("财经回放商品 " + id + " 不在该轮次冻结的平台商品范围内。");
                group.change(start, new Change(id, adopted, 1));
                group.change(until, new Change(id, adopted, -1));
            }
        }
    }

    private static String requireName(String value, String field, int limit) {
        if (value == null || value.isBlank() || value.codePointCount(0, value.length()) > limit)
            throw invalid(field + "为空或超出财务表可保存的长度。");
        return value;
    }

    // RTRIM 与 utf8mb4_bin 的 PAD SPACE 比较都忽略末尾半角空格。写库仍使用冻结原文。
    private static String biName(String name) {
        int end = name.length();
        while (end > 0 && name.charAt(end - 1) == ' ') end--;
        return name.substring(0, end);
    }

    private record Change(String id, boolean adopted, int delta) {}

    private record Line(
            String scope, String policyName, String goodsName, Hierarchy hierarchy, Price price) {}

    private record Match(Member member, Price adoptedPrice) {
        Line namedLine() {
            return new Line(
                    "指定商品", member.policyName(), member.name(), member.hierarchy(), adoptedPrice);
        }
    }

    /** 同一获批轮次、平台、政策名和商品层级内，只有仍有成员采用时才能保留通用条款。 */
    private static final class Group {
        final String policyCode;
        final String platform;
        final boolean retail;
        final PolicyDraftRequest form;
        final Map<String, Member> members = new LinkedHashMap<>();
        final TreeMap<LocalDateTime, List<Change>> changes = new TreeMap<>();

        Group(String policyCode, String platformCode, PolicyDraftRequest form) {
            this.policyCode = requireName(policyCode, "政策编号", 32);
            this.form = form;
            retail = "RETAIL".equals(form.perspective());
            if (!(retail ? PolicyFormValidation.RETAIL : PolicyFormValidation.BILLION)
                            .contains(platformCode)
                    || (!retail && !"BILLION".equals(form.perspective())))
                throw invalid("财经明细含无效的渠道或平台。");
            platform = PolicyChangeDescription.platformLabel(platformCode);
            if (retail
                    && (form.verifyType() == null
                            || !PolicyFormValidation.VERIFY_TYPES.contains(form.verifyType())
                            || form.contentScene() == null
                            || form.estimated() == null
                            || form.sceneTypes() == null
                            || !PolicyFormValidation.SCENES.containsAll(form.sceneTypes())))
                throw invalid("获批零售快照的核销类型、涉及场景、预估或内容场标记不完整。");
        }

        void change(LocalDateTime at, Change change) {
            changes.computeIfAbsent(at, unused -> new ArrayList<>()).add(change);
        }

        void appendRows(List<FinancePolicyRow> rows) {
            var adopted = new HashMap<String, Integer>();
            var excluded = new HashMap<String, Integer>();
            var open = new HashMap<Line, LocalDateTime>();
            for (var boundary : changes.entrySet()) {
                for (var change : boundary.getValue()) {
                    var counts = change.adopted() ? adopted : excluded;
                    if (counts.merge(change.id(), change.delta(), Integer::sum) == 0)
                        counts.remove(change.id());
                }
                if (adopted.keySet().stream().anyMatch(excluded::containsKey))
                    throw invalid("同一轮次、平台和商品在同一秒同时标记为采用和排除。");
                var active = lines(adopted.keySet());
                var at = boundary.getKey();
                var previous = open.entrySet().iterator();
                while (previous.hasNext()) {
                    var item = previous.next();
                    if (!active.contains(item.getKey())) {
                        rows.add(row(item.getKey(), item.getValue(), at.minusSeconds(1)));
                        previous.remove();
                    }
                }
                for (var line : active) open.putIfAbsent(line, at);
            }
        }

        Set<Line> lines(Set<String> adopted) {
            if (adopted.isEmpty()) return Set.of();
            Member common = null;
            boolean useNamedRows = false;
            var matches = new LinkedHashMap<String, Match>();
            for (var entry : members.entrySet()) {
                var member = entry.getValue();
                var price = adopted.contains(entry.getKey()) ? member.price() : null;
                var old = matches.putIfAbsent(biName(member.name()), new Match(member, price));
                if (old != null) {
                    if (!Objects.equals(old.adoptedPrice(), price))
                        throw invalid("同名商品「" + member.name() + "」的采用结果或财务条款无法按商品名称区分。");
                    if (price != null && old.member().common() != member.common())
                        useNamedRows = true;
                }
                if (member.common() && price != null) {
                    if (common == null) common = member;
                    else if (!common.price().equals(price)
                            || !common.policyName().equals(member.policyName()))
                        useNamedRows = true;
                }
            }
            var result = new LinkedHashSet<Line>();
            // 一个财经分类在同一秒只容得下一条通用标准。金额或适用范围冲突时逐件保留可区分的采用结果。
            if (useNamedRows) {
                for (var match : matches.values())
                    if (match.adoptedPrice() != null) result.add(match.namedLine());
                return result;
            }
            if (common != null)
                result.add(
                        new Line(
                                "配置通用",
                                common.policyName(),
                                "",
                                common.hierarchy(),
                                common.price()));
            for (var match : matches.values()) {
                var member = match.member();
                if (match.adoptedPrice() != null && !member.common()) result.add(match.namedLine());
                // 指定商品按自己的条款计费；同一单号的通用行也要对该商品排除，防止重复匹配。
                if (common != null && (match.adoptedPrice() == null || !member.common()))
                    result.add(
                            new Line(
                                    "通用排除",
                                    member.policyName(),
                                    member.name(),
                                    member.hierarchy(),
                                    null));
            }
            return result;
        }

        FinancePolicyRow row(Line line, LocalDateTime start, LocalDateTime end) {
            var price = line.price();
            boolean retailPrice = retail && price != null;
            String verification = retail ? ("SALES".equals(form.verifyType()) ? "销售" : "激活") : null;
            return new FinancePolicyRow(
                    policyCode,
                    line.policyName(),
                    line.goodsName(),
                    line.hierarchy().brandName(),
                    line.hierarchy().seriesName(),
                    line.hierarchy().modelName(),
                    line.scope(),
                    start,
                    end,
                    retail ? "零售补贴" : "百亿补贴",
                    platform,
                    verification,
                    price == null ? null : price.method(),
                    price == null ? null : price.fixed(),
                    price == null ? null : price.rate(),
                    price == null ? null : price.calculationBase(),
                    price == null ? null : price.maxSubsidyAmount(),
                    retailPrice ? bit(form.sceneTypes().contains("NATIONAL_SUB")) : null,
                    retailPrice ? bit(form.sceneTypes().contains("LOCAL_SUB")) : null,
                    retailPrice ? bit(form.sceneTypes().contains("SELF_SUB")) : null,
                    retailPrice ? bit(form.estimated()) : null,
                    price == null ? null : price.quantity(),
                    retail ? bit(form.contentScene()) : null);
        }
    }

    private static int bit(boolean value) {
        return value ? 1 : 0;
    }
}
