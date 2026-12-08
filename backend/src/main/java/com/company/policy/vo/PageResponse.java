package com.company.policy.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

public record PageResponse<T>(
        @Schema(description = "本页记录，越过末页时为空数组") List<T> items,
        @Schema(description = "当前权限和筛选范围内的记录总数") long total) {}
