package com.company.policy.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/** 办理已批准原单的整轮撤销。 */
public record PolicyClosureRequest(
        @Schema(description = "原单记录版本", requiredMode = Schema.RequiredMode.REQUIRED)
                Integer recordVersion,
        @Schema(description = "当前获批轮次", requiredMode = Schema.RequiredMode.REQUIRED)
                Integer submissionVersion,
        @Schema(description = "撤销原因，去首尾空白后 1 至 512 字", requiredMode = Schema.RequiredMode.REQUIRED)
                String reason) {
    @Schema(name = "PolicyClosurePreviewRequest")
    public record Preview(Integer recordVersion, Integer submissionVersion) {}
}
