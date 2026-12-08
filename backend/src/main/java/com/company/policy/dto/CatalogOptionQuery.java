package com.company.policy.dto;

/** 申请人选品时请求的目录层级和已选范围。 */
public record CatalogOptionQuery(Level level, Long brandId, Long seriesId, Long spuId) {
    public enum Level {
        BRANDS,
        SERIES,
        MODELS,
        CONFIGURATIONS
    }

    public Level requestedLevel() {
        if (level != null) return level;
        if (spuId != null) return Level.CONFIGURATIONS;
        if (seriesId != null) return Level.MODELS;
        if (brandId != null) return Level.SERIES;
        return Level.BRANDS;
    }
}
