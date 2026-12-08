package com.company.policy.vo;

import com.company.policy.entity.CatalogGoods;
import com.company.policy.mapper.CatalogGoodsMapper.CatalogConfiguration;
import java.util.List;
import java.util.Objects;

public record ApplicantCatalogResponse(
        String goodsId,
        String brandId,
        String brandName,
        String seriesId,
        String seriesName,
        String spuId,
        String modelName,
        String ram,
        String rom,
        String goodsName,
        String colorName,
        boolean onSale) {

    public static ApplicantCatalogResponse from(CatalogGoods goods) {
        return new ApplicantCatalogResponse(
                Long.toString(goods.id()),
                Long.toString(goods.brandId()),
                goods.brandName(),
                Long.toString(goods.seriesId()),
                goods.seriesName(),
                Long.toString(goods.spuId()),
                goods.modelName(),
                goods.ram(),
                goods.rom(),
                goods.goodsName(),
                goods.colorName(),
                Objects.equals(goods.status(), 1));
    }

    public record Options(
            List<Option> brands,
            List<SeriesOption> series,
            List<ModelOption> models,
            List<Configuration> configurations) {
        public static Options from(List<CatalogConfiguration> rows) {
            return new Options(
                    rows.stream()
                            .map(row -> new Option(Long.toString(row.brandId()), row.brandName()))
                            .distinct()
                            .toList(),
                    rows.stream()
                            .map(
                                    row ->
                                            new SeriesOption(
                                                    Long.toString(row.seriesId()),
                                                    Long.toString(row.brandId()),
                                                    row.seriesName()))
                            .distinct()
                            .toList(),
                    rows.stream()
                            .map(
                                    row ->
                                            new ModelOption(
                                                    Long.toString(row.spuId()),
                                                    Long.toString(row.seriesId()),
                                                    row.modelName()))
                            .distinct()
                            .toList(),
                    rows.stream()
                            .map(
                                    row ->
                                            new Configuration(
                                                    Long.toString(row.spuId()),
                                                    row.ram(),
                                                    row.rom()))
                            .distinct()
                            .toList());
        }
    }

    public record Option(String id, String name) {}

    public record SeriesOption(String id, String brandId, String name) {}

    public record ModelOption(String id, String seriesId, String name) {}

    public record Configuration(String spuId, String ram, String rom) {}
}
