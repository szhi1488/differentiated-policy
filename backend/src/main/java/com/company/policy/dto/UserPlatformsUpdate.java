package com.company.policy.dto;

import com.company.policy.common.api.TextOnly;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

public record UserPlatformsUpdate(Integer expectedVersion, List<Member> members) {
    @Schema(name = "PlatformMemberUpdate")
    public record Member(
            @JsonDeserialize(using = TextOnly.class) String userId, String memberKind) {}
}
