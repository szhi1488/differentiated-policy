package com.company.policy.vo;

import com.company.policy.common.api.JsonStringId;
import com.company.policy.dto.PolicyDraftRequest.SubsidyPlan;
import com.company.policy.entity.PolicyConsent.Target;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 申请人按本次负责的平台试算的区间。仅返回参与比较的商品及该平台的补贴。 */
public record PolicyApplicability(
        @Schema(description = "SNAPSHOT_DATES 按申报起止时间和本轮提交情况判定，补提从申报开始核对重叠时段") String dateBasis,
        String asOf,
        String effectiveFrom,
        String effectiveThrough,
        Status status,
        boolean canDirectSubmit,
        List<ScopeResult> scopes,
        @Schema(description = "当前申请人有权提前结束或延期的已通过政策，每张原单附带当前截止和版本")
                List<AdjustmentOption> adjustmentOptions) {
    public record AdjustmentOption(
            Target target,
            String policyCode,
            String earliestEnd,
            String latestEnd,
            String perspective,
            boolean canShorten,
            boolean canExtend) {
        public AdjustmentOption(
                Target target,
                String policyCode,
                String earliestEnd,
                String latestEnd,
                String perspective) {
            this(target, policyCode, earliestEnd, latestEnd, perspective, true, false);
        }
    }

    public enum Status {
        DIRECT,
        NEEDS_CONFIRMATION,
        NO_EFFECTIVE_PERIOD
    }

    public enum Action {
        SELECT_RETAIL_POLICIES,
        STACK_OR_CHOOSE
    }

    public record Scope(
            @Schema(description = "该项决定所属渠道，零售 RETAIL 或百亿 BILLION") String perspective,
            String platformCode,
            @Schema(type = "string", description = "本平台实际申报的标准商品编号，用于两渠道的逐件选单") @JsonStringId
                    Long goodsId,
            @Schema(type = "string") @JsonStringId Long spuId,
            String ram,
            String rom) {
        public static Scope forGoods(String perspective, String platformCode, long goodsId) {
            return new Scope(perspective, platformCode, goodsId, null, null, null);
        }
    }

    public record ScopeResult(Scope scope, List<Policy> policies, List<Segment> segments) {}

    public record Policy(
            String policyId,
            String policyCode,
            int submissionVersion,
            String auditLogId,
            boolean proposed,
            String submittedAt,
            String approvedAt,
            String effectiveFrom,
            String effectiveThrough,
            String verifyType,
            List<String> sceneTypes,
            List<Selection> selections) {
        public boolean isRound(String id, int version) {
            return id.equals(policyId) && submissionVersion == version;
        }
    }

    public record Selection(
            String cardType,
            List<Product> products,
            @Schema(description = "本轮该平台和商品的补贴条款。比例补贴先按本单计算基数和申报百分比计算，再按本单每台补贴上限（元）封顶。")
                    SubsidyPlan subsidy,
            Integer quantity,
            @Schema(description = "经整组校验的普通卡在该配置下的申报商品总数")
                    @JsonInclude(JsonInclude.Include.NON_NULL)
                    Integer wholeConfigurationGoodsCount) {}

    public record Product(
            String goodsId,
            String goodsName,
            String colorName,
            String spuId,
            String modelName,
            String ram,
            String rom) {}

    /** eligiblePolicyIds 已按政策轮次去重，可以通过本范围的 policies 读取补贴与商品行。 */
    public record Segment(
            String from,
            String through,
            Action action,
            List<Group> groups,
            List<String> eligiblePolicyIds,
            @Schema(description = "仅因原单接续其拟延期而相邻，可与上一段共用选择") boolean continuesPrevious) {}

    @Schema(description = "零售按完整场景集合及核销类型分组，空集合表示「无」。每组最多选一张政策。")
    public record Group(List<String> sceneTypes, String verifyType, List<String> policyIds) {}
}
