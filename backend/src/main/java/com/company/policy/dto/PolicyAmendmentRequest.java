package com.company.policy.dto;

import com.company.policy.common.api.TextOnly;
import com.company.policy.dto.PolicyDraftRequest.IntOnly;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 已批轮次只接收本次覆盖的值，商品、平台及签署材料从该轮快照读取。 */
public record PolicyAmendmentRequest(
        @Schema(description = "原单记录版本", requiredMode = Schema.RequiredMode.REQUIRED)
                @JsonDeserialize(using = IntOnly.class)
                Integer recordVersion,
        @Schema(description = "要修改的已批提交轮次", requiredMode = Schema.RequiredMode.REQUIRED)
                @JsonDeserialize(using = IntOnly.class)
                Integer submissionVersion,
        List<Edit> subsidyEdits,
        @Schema(description = "拟定开始，省略时沿用当前执行开始", example = "2026-11-10T09:00:00+08:00")
                @JsonDeserialize(using = TextOnly.class)
                String startTime,
        @Schema(description = "拟定截止，省略时沿用当前执行截止", example = "2026-11-20T18:00:00+08:00")
                @JsonDeserialize(using = TextOnly.class)
                String endTime,
        @Schema(description = "改期范围核对凭据") @JsonDeserialize(using = TextOnly.class)
                String scopeToken,
        List<Selection> selections,
        @Schema(description = "确认覆盖凭据") @JsonDeserialize(using = TextOnly.class)
                String confirmationToken)
        implements AmendmentRequestFields {
    public record Edit(
            @JsonDeserialize(using = TextOnly.class) String cardKey,
            @JsonDeserialize(using = TextOnly.class) String planKey,
            @Schema(allowableValues = {"fixedAmount", "ratio", "priceBase", "maxSubsidyAmount"})
                    @JsonDeserialize(using = TextOnly.class)
                    String field,
            @Schema(description = "金额或百分比传非负十进制字符串，计算基数传原方案允许的编码")
                    @JsonDeserialize(using = TextOnly.class)
                    String value)
            implements AmendmentRequestFields {}

    @Schema(name = "PolicyAmendmentSelection")
    public record Selection(
            @Schema(description = "服务端核对的商品、平台与时段标识") @JsonDeserialize(using = TextOnly.class)
                    String key,
            @JsonDeserialize(contentUsing = TextOnly.class) List<String> selectedPolicyIds)
            implements AmendmentRequestFields {}
}

interface AmendmentRequestFields {
    @JsonAnySetter
    default void rejectUnknownField(String name, JsonNode value) {
        throw new IllegalArgumentException("已批政策修改请求不支持字段「" + name + "」。");
    }
}
