package com.company.policy.dto;

import com.company.policy.common.api.TextOnly;
import com.company.policy.entity.PolicyConsent.EndAdjustment;
import com.company.policy.vo.PolicyApplicability.Scope;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.deser.std.StdScalarDeserializer;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.IOException;
import java.util.List;

public record PolicyDraftRequest(
        @JsonDeserialize(using = IntOnly.class) Integer recordVersion,
        @Schema(
                        allowableValues = {"RETAIL", "BILLION"},
                        requiredMode = Schema.RequiredMode.REQUIRED)
                String perspective,
        @Schema(description = "当前渠道的整单平台编码。零售可分别选择 UNICOM（联通）和 YUN_UNICOM（云联通），ZHAOSHANG 表示招行。")
                List<String> selectedPlatforms,
        String verifyType,
        @Schema(
                        description =
                                "零售可多选 NATIONAL_SUB、LOCAL_SUB、SELF_SUB。空数组表示明确选择「无」，正式提交须提供数组。零售草稿未填写和百亿渠道用 null 或省略。",
                        nullable = true)
                List<String> sceneTypes,
        Boolean estimated,
        @Schema(description = "是否为内容场。零售正式提交必填，草稿可留空，百亿须为空。", nullable = true)
                @JsonDeserialize(using = BooleanOnly.class)
                Boolean contentScene,
        @Schema(example = "2026-11-10T09:00:00+08:00") String startTime,
        @Schema(example = "2026-11-20T18:00:00+08:00") String endTime,
        String specialRemark,
        List<Link> attachmentInfo,
        GoodsForm goodsForm) {
    public record Link(
            @Schema(allowableValues = {"LINK", "FILE"}) String type,
            String url,
            @JsonDeserialize(using = TextOnly.class) String id,
            String originalName) {
        public Link(String type, String url) {
            this(type, url, null, null);
        }
    }

    public record GoodsForm(
            List<Card> cards,
            @com.fasterxml.jackson.annotation.JsonInclude(
                            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                    EndAdjustment timeAdjustment) {
        public GoodsForm(List<Card> cards) {
            this(cards, null);
        }
    }

    public record Card(
            String key,
            @Schema(allowableValues = {"COMMON", "SPECIFIED"}) String cardType,
            Boolean followsOrderPlatforms,
            List<Target> targets,
            List<SubsidyPlan> subsidyPlans,
            List<PlatformAssignment> platformAssignments) {}

    @Schema(name = "PolicyDraftProductTarget")
    public record Target(
            @JsonDeserialize(using = TextOnly.class) String spuId,
            String ram,
            String rom,
            @JsonDeserialize(using = TextOnly.class) String goodsId) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record SubsidyPlan(
            String key,
            @Schema(allowableValues = {"FIXED", "RATIO"}) String subsidyMode,
            @Schema(description = "固定方案的每台补贴金额（元），最多八位整数、两位小数的非负十进制字符串。比例方案须留空。")
                    @JsonDeserialize(using = TextOnly.class)
                    String fixedAmount,
            @Schema(
                            description =
                                    "比例方案的每台补贴上限（元）。草稿可用 null 或省略。提交预览和正式提交时，每个比例方案均须填写，包括未分配平台的方案。最多八位整数、两位小数的非负十进制字符串，0 表示每台补贴为零。每份政策按自己的基准价乘申报百分比后取金额与本上限的较小值。固定方案须为 null 或省略。",
                            nullable = true)
                    @JsonDeserialize(using = TextOnly.class)
                    String maxSubsidyAmount,
            @Schema(description = "比例方案的申报百分比。非负十进制字符串，最多三位整数、两位小数，例如 5.25 表示 5.25%。")
                    @JsonDeserialize(using = TextOnly.class)
                    String ratio,
            @Schema(
                            description = "比例方案的计算基数，正式提交已分配平台的方案时必填。固定方案须留空。",
                            allowableValues = {
                                "RETAIL_PRICE",
                                "POLICY_PRICE",
                                "HAND_PRICE",
                                "LOCAL_ACTUAL",
                                "MERCHANT_CONTROL"
                            })
                    String priceBase) {
        @JsonAnySetter
        private void checkAdditionalProperty(String name, JsonNode value) {
            if ("maxSubsidyRatio".equals(name))
                throw new IllegalArgumentException("请用每台补贴上限填写元金额。");
        }
    }

    public record PlatformAssignment(
            String platformCode,
            String planKey,
            @JsonDeserialize(using = IntOnly.class) Integer quantity) {}

    public record AdjustmentPreview(
            @JsonDeserialize(using = IntOnly.class) Integer recordVersion,
            List<EndAdjustment> endAdjustments) {}

    public record Withdrawal(
            @JsonDeserialize(using = IntOnly.class) Integer recordVersion,
            @JsonDeserialize(using = IntOnly.class) Integer submissionVersion,
            @Schema(description = "可选的撤回原因，最多 512 字") @JsonDeserialize(using = TextOnly.class)
                    String reason) {}

    public record Submission(
            @JsonDeserialize(using = IntOnly.class) Integer recordVersion,
            String confirmationToken,
            List<Choice> decisions,
            List<EndAdjustment> endAdjustments,
            @JsonDeserialize(using = TextOnly.class) String lateReason) {
        public Submission(
                Integer recordVersion,
                String confirmationToken,
                List<Choice> decisions,
                List<EndAdjustment> endAdjustments) {
            this(recordVersion, confirmationToken, decisions, endAdjustments, null);
        }
    }

    public record Choice(
            Scope scope,
            String through,
            @Schema(
                            description = "两渠道使用 SELECT；STACK 和 CHOOSE_ONE 兼容旧百亿确认请求",
                            allowableValues = {"SELECT", "STACK", "CHOOSE_ONE", "RETURN_TO_EDIT"})
                    String choice,
            @JsonDeserialize(using = TextOnly.class) String policyId,
            @Schema(description = "SELECT 必填，至少一张。百亿可选任意候选子集；零售同一完整场景组合和核销类型最多一张")
                    @JsonDeserialize(contentUsing = TextOnly.class)
                    List<String> selectedPolicyIds) {}

    public static final class IntOnly extends StdScalarDeserializer<Integer> {
        public IntOnly() {
            super(Integer.class);
        }

        @Override
        public Integer deserialize(JsonParser parser, DeserializationContext context)
                throws IOException {
            if (parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                return parser.getIntValue();
            }
            return context.reportInputMismatch(Integer.class, "此字段必须为 JSON 整数");
        }
    }

    public static final class BooleanOnly extends StdScalarDeserializer<Boolean> {
        public BooleanOnly() {
            super(Boolean.class);
        }

        @Override
        public Boolean deserialize(JsonParser parser, DeserializationContext context)
                throws IOException {
            if (parser.hasToken(JsonToken.VALUE_TRUE) || parser.hasToken(JsonToken.VALUE_FALSE)) {
                return parser.getBooleanValue();
            }
            return context.reportInputMismatch(Boolean.class, "此字段必须为 JSON 布尔值");
        }
    }
}
