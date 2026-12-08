package com.company.policy.vo;

import com.company.policy.common.api.JsonStringId;
import com.company.policy.vo.PolicyApplicability.Selection;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 已授权渠道平台的机型补贴历史。各轨道的区间引用同一轨道内的审核日志 ID。 */
public record PolicySubsidyTimeline(
        String asOf,
        @Schema(description = "当前机型、RAM、ROM 的全部标准商品，含下架及未参与政策的商品。无授权查询范围时为空")
                List<ConfigurationProduct> configurationGoods,
        List<Track> tracks) {
    @JsonProperty(value = "configurationGoodsCount", access = JsonProperty.Access.READ_ONLY)
    @Schema(description = "当前配置的标准商品总数，含下架商品。无授权查询范围时为 0")
    public int configurationGoodsCount() {
        return configurationGoods.size();
    }

    public record ConfigurationProduct(
            @JsonStringId Long goodsId, String goodsName, String colorName) {}

    public record Track(
            String perspective,
            String platformCode,
            @Schema(description = "本轨道实际适用的标准商品编号。补贴分配与各时段采用名单一致时可合并商品") List<String> goodsIds,
            List<Policy> policies,
            List<Segment> segments,
            @Schema(description = "按查询时已通过的逐段决定计算的后续计划，结束时点右开") List<Segment> plannedSegments) {}

    public record Policy(
            String policyId,
            String policyCode,
            String auditLogId,
            int submissionVersion,
            String policyFrom,
            String policyThrough,
            @Schema(description = "计入截至查询时已获批的历次延期和提前结束后的整单截止秒，含该秒") String effectiveThrough,
            String approvedAt,
            String verifyType,
            List<String> sceneTypes,
            Boolean estimated,
            @Schema(description = "获批轮次的整单内容场标记，零售为布尔值，百亿为空") Boolean contentScene,
            @Schema(description = "有效期与查询相交的原单。false 表示仅供其他原单完整期间的时点对照") boolean matchesQuery,
            List<Selection> selections) {}

    public record Segment(
            String startAt,
            @Schema(description = "右开结束时点。null 表示结果仅确知到 asOf 当秒") String endAt,
            List<String> adoptedAuditLogIds,
            List<String> excludedAuditLogIds) {}
}
