package com.company.policy.vo;

import com.company.policy.vo.PolicyAmendmentScopeView.Segment;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 已批政策修改的范围预览、覆盖确认和逐笔记录。 */
public final class PolicyAmendmentResponse {
    private PolicyAmendmentResponse() {}

    @Schema(name = "PolicyAmendmentPreview")
    public record Preview(
            String scopeToken, String asOf, List<Segment> segments, String executionNotice) {}

    public record Confirmation(
            String confirmationToken,
            String asOf,
            List<Segment> segments,
            String executionNotice) {}

    public record HistoryEntry(
            String id,
            int submissionVersion,
            String actorName,
            String changedAt,
            List<FieldChange> changes,
            List<Segment> segments) {}

    @Schema(name = "PolicyAmendmentFieldChange", description = "修改时保存的字段原值、新值及关联的平台和商品。")
    public record FieldChange(
            String field,
            String cardKey,
            String planKey,
            String before,
            String after,
            List<String> platformCodes,
            List<String> goodsNames,
            List<String> goodsIds) {}
}
