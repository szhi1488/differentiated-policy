package com.company.policy.dto;

import com.company.policy.common.api.JsonStringId;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.hibernate.validator.constraints.CodePointLength;

public record CatalogGoodsWrite(
        @NotBlank @CodePointLength(max = 512) String name,
        @NotNull @Positive @JsonStringId Long brandId,
        @NotNull @Positive @JsonStringId Long seriesId,
        @NotBlank @Size(max = 100) String modelName,
        @NotBlank @Size(max = 20) String ram,
        @NotBlank @Size(max = 20) String rom,
        @NotNull @Positive @JsonStringId Long colorId,
        @Min(1) @Max(4) Integer status,
        @CodePointLength(max = 1024) String policyName) {}
