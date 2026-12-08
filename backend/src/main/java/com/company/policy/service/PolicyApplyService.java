package com.company.policy.service;

import com.company.policy.dto.ChannelPlatform;
import com.company.policy.dto.PolicyDraftRequest;
import com.company.policy.dto.PolicyTimelineQuery;
import com.company.policy.vo.CurrentUserResponse;
import com.company.policy.vo.PolicyResponse;
import com.company.policy.vo.PolicySubsidyTimeline;
import java.util.List;

/** 办理申请人的草稿、预览、提交和撤回，并提供填报所需的平台及补贴查询。 */
public interface PolicyApplyService {
    /** 按用途返回本人的提交席位、实际分工平台或可查阅正式政策的平台。 */
    List<ChannelPlatform> assignedPlatforms(CurrentUserResponse session, String usage);

    /** 按申请人当前负责的平台分工查询机型补贴历史和后续计划。 */
    PolicySubsidyTimeline subsidyTimeline(CurrentUserResponse session, PolicyTimelineQuery query);

    /** 为当前申请人首次保存政策草稿，可用请求标识核对重复创建。 */
    PolicyResponse create(
            CurrentUserResponse session, PolicyDraftRequest request, String requestKey);

    /** 校验记录版本后，保存本人草稿、已驳回或已撤回申请的修改。 */
    PolicyResponse save(CurrentUserResponse session, long id, PolicyDraftRequest request);

    /** 核对版本后，删除本人从未正式提交过的草稿。 */
    void deleteDraft(CurrentUserResponse session, long id, Integer recordVersion);

    /** 读取本人拟提交整单在当前负责平台的区间判定和本轮确认标识。 */
    PolicyResponse.SubmissionPreview preview(
            CurrentUserResponse session, long id, Integer recordVersion);

    /** 按整张旧政策提前结束的申请重新试算交叉时段。 */
    PolicyResponse.SubmissionPreview previewAdjusted(
            CurrentUserResponse session, long id, PolicyDraftRequest.AdjustmentPreview request);

    /** 校验已保存的申请并正式提交，生成本轮提交快照和商品明细。 */
    PolicyResponse submit(
            CurrentUserResponse session, long id, PolicyDraftRequest.Submission request);

    /** 撤回本人尚无正式审核决定的最新轮次。 */
    PolicyResponse withdraw(
            CurrentUserResponse session, long id, PolicyDraftRequest.Withdrawal request);
}
