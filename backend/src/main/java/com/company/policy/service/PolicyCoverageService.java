package com.company.policy.service;

import com.company.policy.dto.ChannelPlatform;
import com.company.policy.dto.PolicyDraftRequest;
import com.company.policy.dto.PolicyTimelineQuery;
import com.company.policy.entity.PolicyApply;
import com.company.policy.entity.PolicyAuditLog;
import com.company.policy.entity.PolicyConsent.EndAdjustment;
import com.company.policy.entity.PolicyConsent.Target;
import com.company.policy.support.policy.PolicyAmendmentScope;
import com.company.policy.support.policy.PolicyBatchExtensions.Planned;
import com.company.policy.support.policy.PolicyClosureProjection;
import com.company.policy.support.policy.PolicyRouteSummary;
import com.company.policy.vo.PolicyApplicability;
import com.company.policy.vo.PolicyResponse.Snapshot;
import com.company.policy.vo.PolicyReviewResponse.Effective;
import com.company.policy.vo.PolicyReviewResponse.ExecutionClosure;
import com.company.policy.vo.PolicySubsidyTimeline;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** 按已鉴权申请的商品和平台计算政策覆盖范围。 */
public interface PolicyCoverageService {
    PolicyAmendmentScope amendmentScope(
            PolicyApply entry,
            Snapshot before,
            Snapshot proposed,
            String terminalDirection,
            LocalDateTime terminalEnd,
            LocalDateTime asOf);

    /** 以 asOf 时已落账的批准和改期，从原单首个有效秒逐段回放整轮撤销前后的采用名单。 */
    PolicyClosureProjection closure(PolicyApply entry, Snapshot approved, LocalDateTime asOf);

    /** 按整批实际落账口径比较所有将结束的原单，含原单独有的平台和商品。 */
    List<ExecutionClosure> approvalClosures(
            PolicyApply entry,
            Snapshot pending,
            PolicyAuditLog log,
            List<Planned> changes,
            LocalDateTime at);

    /** 只读区间试算，涵盖当前负责范围内同公司其他申请人的已通过轮次。 */
    PolicyApplicability applicability(PolicyApply entry, Snapshot snapshot, LocalDateTime asOf);

    /** 按已提交的时间和轮次顺序复核申请人的决定。 */
    PolicyApplicability applicability(
            PolicyApply entry,
            Snapshot snapshot,
            LocalDateTime asOf,
            LocalDateTime submittedAt,
            long auditId);

    /** 按已鉴权申请、本次提交时点及服务端已确认的整轮快照计算分流理由和摘要。 */
    PolicyRouteSummary workflowRoute(PolicyApply entry, Snapshot confirmed, LocalDateTime asOf);

    /** 在写事务中按相同顺序锁定选中机型，覆盖同配置不同颜色及多实例并发。 */
    void lockScope(
            PolicyApply entry,
            PolicyDraftRequest form,
            List<com.company.policy.entity.PolicyConsent.EndAdjustment> changes);

    /** 独立调整没有在填表单，按整批原单锁定所有相关机型和延期商品。 */
    void lockAdjustmentScope(PolicyApply applicant, List<EndAdjustment> changes);

    /** 将同批延期作为拟生效政策、缩短作为历史截止变更，一起计算逐段选择。 */
    PolicyApplicability adjustmentCoverage(
            PolicyApply applicant,
            List<Snapshot> extensions,
            Map<Target, PolicyApplicability.AdjustmentOption> options,
            LocalDateTime at);

    List<PolicyApplicability.AdjustmentOption> adjustableFor(
            PolicyApply applicant, LocalDateTime asOf);

    /** 按本企业获批轮次逐件回放财经明细的完整有效期，包含已签署的未来时段。 */
    List<PolicySubsidyTimeline.Track> financeTracks(
            String tenant,
            List<PolicyApplicability.Scope> scopes,
            List<Long> auditIds,
            LocalDateTime asOf);

    /** 在可读品牌内查询指定商品在某一时刻实际生效的政策。 */
    Effective effective(
            String tenant,
            String channel,
            String platform,
            long goodsId,
            LocalDateTime at,
            List<String> brandNames);

    /** 按 knownAt 已落账的批准及修改，回放业务秒 businessAt 实际采用本单的商品或配置。 */
    List<PolicyApplicability.Scope> adoptedScopes(
            String tenant,
            long policyId,
            String channel,
            List<PolicyApplicability.Scope> scopes,
            LocalDateTime businessAt,
            LocalDateTime knownAt);

    /** 在可读品牌和渠道平台内回放原单和逐段决定。品牌为 null 时可查询全部品牌。 */
    PolicySubsidyTimeline subsidyTimeline(
            String tenant,
            PolicyTimelineQuery query,
            List<ChannelPlatform> scopes,
            List<String> brandNames);
}
