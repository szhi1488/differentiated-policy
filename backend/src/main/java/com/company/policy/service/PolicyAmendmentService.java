package com.company.policy.service;

import com.company.policy.dto.PolicyAmendmentRequest;
import com.company.policy.vo.CurrentUserResponse;
import com.company.policy.vo.PolicyAmendmentResponse.Confirmation;
import com.company.policy.vo.PolicyAmendmentResponse.HistoryEntry;
import com.company.policy.vo.PolicyAmendmentResponse.Preview;
import com.company.policy.vo.PolicyResponse.Page;

/** 已批政策的管理员修改及授权范围内的修改记录查询。 */
public interface PolicyAmendmentService {
    /** 核对管理员拟修改的起止时间，返回各交叉时段和本次范围凭证。 */
    Preview preview(
            CurrentUserResponse session, long id, PolicyAmendmentRequest body, String nonce);

    /** 核验范围凭证和逐段选单结果，生成最终保存使用的确认凭证。 */
    Confirmation confirm(
            CurrentUserResponse session, long id, PolicyAmendmentRequest body, String nonce);

    /** 核验当前版本后覆盖已批条款并记录逐项差异，相同请求标识可安全重试。 */
    void save(
            CurrentUserResponse session,
            long id,
            PolicyAmendmentRequest body,
            String key,
            String nonce);

    /** 按指定政策和获批轮次，分页读取当前用户有权查看的修改记录。 */
    Page<HistoryEntry> records(
            CurrentUserResponse session, long id, int version, int page, int size);
}
