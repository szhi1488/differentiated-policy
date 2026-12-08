package com.company.policy.dto;

import io.swagger.v3.oas.annotations.media.ArraySchema;
import jakarta.validation.constraints.*;
import java.util.List;

public record UserRoleUpdate(
        @NotNull @ArraySchema(minItems = 1, maxItems = 1)
                List<@NotNull @Pattern(regexp = RoleDefinitionUpdate.CODE_PATTERN) String>
                        roleCodes,
        @NotNull @Positive Integer expectedVersion) {}
