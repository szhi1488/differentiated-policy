package com.company.policy.vo;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.time.LocalDateTime;
import java.util.List;

public record PlatformTeam(
        String perspective,
        String platformCode,
        int version,
        List<Member> members,
        String currentSubmitterId,
        Delegation activeDelegation) {
    public record Member(
            String userId, String name, String memberKind, boolean canSubmit, boolean eligible) {}

    public record Candidate(String id, String name, String department, boolean canSubmit) {}

    public record Delegation(
            String id,
            String primaryUserName,
            String backupUserId,
            String backupUserName,
            String startedByName,
            @JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ss") LocalDateTime startedAt,
            @JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ss") LocalDateTime endAt,
            @JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ss") LocalDateTime endedAt,
            String endReason,
            String endedByName) {}
}
