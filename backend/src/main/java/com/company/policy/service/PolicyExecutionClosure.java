package com.company.policy.service;

import com.company.policy.dto.PolicyClosureRequest;
import com.company.policy.vo.CurrentUserResponse;
import com.company.policy.vo.PolicyClosurePreview;

public interface PolicyExecutionClosure {
    PolicyClosurePreview preview(
            CurrentUserResponse session, long policyId, PolicyClosureRequest.Preview request);

    void cancel(
            CurrentUserResponse session,
            long policyId,
            PolicyClosureRequest request,
            String idempotencyKey);
}
