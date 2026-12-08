package com.company.policy.entity;

import java.time.LocalDateTime;

/** 标准机型。 */
public record Spu(Long id, long brandId, long seriesId, String name, LocalDateTime createdAt) {
    public Spu(long brandId, long seriesId, String name) {
        this(null, brandId, seriesId, name, null);
    }
}
