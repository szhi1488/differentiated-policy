package com.company.policy.service;

import com.company.policy.vo.CurrentUserResponse;
import com.company.policy.vo.PageResponse;
import com.company.policy.vo.PolicyReviewRoundResponse;
import com.company.policy.vo.PolicyReviewRoundResponse.SignedPolicy;

/** 按轮授权的政策审核详情。 */
public interface PolicyReviewRoundService {
    /** 按政策单号分页，返回各单本人实际签署的所有初审轮次。 */
    PageResponse<SignedPolicy> signed(CurrentUserResponse session, int page, int pageSize);

    /** 读取指定轮次的冻结内容、成员处理结果与当前操作权限。 */
    PolicyReviewRoundResponse detail(CurrentUserResponse session, long id, int version);
}
