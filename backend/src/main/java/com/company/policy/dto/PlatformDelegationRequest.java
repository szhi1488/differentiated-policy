package com.company.policy.dto;

import com.company.policy.common.api.TextOnly;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.media.Schema;

/** 管理员按平台分工版本办理替班。 */
public record PlatformDelegationRequest(
        @Schema(description = "本次读取的平台分工版本，JSON 整数")
                @JsonDeserialize(using = PolicyDraftRequest.IntOnly.class)
                Integer expectedVersion,
        @Schema(description = "备班候选人的十进制账号编号字符串") @JsonDeserialize(using = TextOnly.class)
                String backupUserId,
        @Schema(description = "北京时间截止秒，起止秒均有效", example = "2026-12-02T18:00:00")
                @JsonDeserialize(using = TextOnly.class)
                String endAt) {
    public record End(
            @Schema(description = "本次读取的平台分工版本，JSON 整数")
                    @JsonDeserialize(using = PolicyDraftRequest.IntOnly.class)
                    Integer expectedVersion) {}
}
