package com.company.policy.dto;

import com.company.policy.common.api.TextOnly;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.util.List;

public record PolicyReviewSettingsUpdate(
        @NotNull @PositiveOrZero @JsonDeserialize(using = PolicyDraftRequest.IntOnly.class)
                Integer expectedVersion,
        @NotNull List<@NotNull @Valid Brand> brands) {
    @Schema(name = "ReviewBrandAssignmentUpdate")
    public record Brand(
            @JsonDeserialize(using = TextOnly.class) String brandId,
            String productMode,
            @JsonDeserialize(using = TextOnly.class) String purchaseUserId,
            @JsonDeserialize(using = TextOnly.class) String brandProductUserId,
            @NotNull List<@NotNull @Valid Series> series) {}

    @Schema(name = "ReviewSeriesAssignmentUpdate")
    public record Series(
            @JsonDeserialize(using = TextOnly.class) String seriesId,
            @JsonDeserialize(using = TextOnly.class) String productUserId) {}

    public record LateRecipient(
            @NotNull @PositiveOrZero @JsonDeserialize(using = PolicyDraftRequest.IntOnly.class)
                    Integer expectedVersion,
            @JsonDeserialize(using = TextOnly.class) String userId) {}
}
