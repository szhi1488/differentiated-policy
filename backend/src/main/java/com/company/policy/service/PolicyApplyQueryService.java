package com.company.policy.service;

import com.company.policy.dto.PolicyListQuery;
import com.company.policy.vo.CurrentUserResponse;
import com.company.policy.vo.PolicyResponse.AuditDetail;
import com.company.policy.vo.PolicyResponse.AuditSummary;
import com.company.policy.vo.PolicyResponse.Detail;
import com.company.policy.vo.PolicyResponse.Page;
import com.company.policy.vo.PolicyResponse.Summary;

/** 按申请人归属、平台查阅范围或正式提交轮次读取政策记录。 */
public interface PolicyApplyQueryService {
    /** 读取本人申请详情，可编辑状态取当前表单，待审取提交快照，已通过取该轮当前执行条款。 */
    Detail detail(CurrentUserResponse session, long id);

    /** 按筛选条件分页查询本人的政策申请。 */
    Page<Summary> mine(CurrentUserResponse session, PolicyListQuery query);

    /** 按当前平台查阅范围分页读取最新正式轮次。 */
    Page<Summary> shared(CurrentUserResponse session, PolicyListQuery query);

    /** 按平台范围读取最近正式轮次的表单和审核进度，已通过轮次展示当前执行条款。 */
    Detail sharedDetail(CurrentUserResponse session, long id);

    /** 分页查询本人指定申请的历轮提交和审核记录。 */
    Page<AuditSummary> auditLogs(CurrentUserResponse session, long id, int page, int pageSize);

    /** 读取本人指定轮次的原始提交快照、审核进度和执行记录。 */
    AuditDetail auditDetail(CurrentUserResponse session, long id, long logId);
}
