package com.company.policy.dto;

import com.company.policy.common.api.TextOnly;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.media.Schema;

public record PolicyReviewRequest(
        @JsonDeserialize(using = PolicyDraftRequest.IntOnly.class) Integer recordVersion,
        @JsonDeserialize(using = PolicyDraftRequest.IntOnly.class) Integer submissionVersion,
        @JsonDeserialize(using = TextOnly.class) @Schema(allowableValues = {"APPROVE", "REJECT"})
                String decision,
        @JsonDeserialize(using = TextOnly.class) String reviewRemark,
        @JsonDeserialize(using = TextOnly.class)
                @Schema(description = "随单改期将整单撤销或终止时，回传本办理人核对过的整批影响凭证")
                String closureConfirmationToken) {
    public PolicyReviewRequest(
            Integer recordVersion,
            Integer submissionVersion,
            String decision,
            String reviewRemark) {
        this(recordVersion, submissionVersion, decision, reviewRemark, null);
    }
}
