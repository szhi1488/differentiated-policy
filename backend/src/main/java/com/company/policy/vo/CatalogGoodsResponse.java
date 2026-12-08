package com.company.policy.vo;

import com.company.policy.entity.CatalogGoods;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

public record CatalogGoodsResponse(
        String id,
        String skuId,
        String productNo,
        String goodsName,
        @Schema(description = "财经机型配置原名。来源商品取 goodsField1，手工商品由管理员填写。") String policyName,
        String brandId,
        String brandName,
        String seriesId,
        String seriesName,
        String spuId,
        String modelName,
        String ram,
        String rom,
        String colorId,
        String colorName,
        @Schema(description = "销售状态。吉客云来源新建商品为 2 待上架，上架后为 1 在售。3 已下架，4 已停产，空值表示未知。") Integer status,
        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime updatedAt,
        String sourceSkuId,
        String sourceName,
        String editVersion) {

    public static CatalogGoodsResponse from(CatalogGoods goods) {
        return new CatalogGoodsResponse(
                Long.toString(goods.id()),
                goods.skuId(),
                goods.productNo(),
                goods.goodsName(),
                goods.policyName(),
                Long.toString(goods.brandId()),
                goods.brandName(),
                Long.toString(goods.seriesId()),
                goods.seriesName(),
                Long.toString(goods.spuId()),
                goods.modelName(),
                goods.ram(),
                goods.rom(),
                Long.toString(goods.colorId()),
                goods.colorName(),
                goods.status(),
                goods.updatedAt(),
                goods.sourceSkuId(),
                goods.sourceName(),
                editVersion(goods));
    }

    private static String editVersion(CatalogGoods goods) {
        // 更新时间精确到秒，合入可编辑字段才能识别同一秒内的修改。
        var snapshot = new StringBuilder();
        for (String value :
                List.of(
                        Long.toString(goods.id()),
                        Objects.toString(goods.skuId(), ""),
                        goods.goodsName(),
                        Objects.toString(goods.policyName(), ""),
                        Long.toString(goods.spuId()),
                        goods.ram(),
                        goods.rom(),
                        Long.toString(goods.colorId()),
                        Objects.toString(goods.status(), ""),
                        goods.updatedAt().toString())) {
            snapshot.append(value.length()).append(':').append(value);
        }
        try {
            byte[] bytes = snapshot.toString().getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    @Schema(name = "CatalogGoodsSummary")
    public record Summary(
            long total,
            long active,
            long stopped,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<String> brandNames,
            List<SeriesCount> series,
            List<Memory> configurations,
            List<ModelCount> models,
            @JsonInclude(JsonInclude.Include.NON_NULL)
                    List<ModelConfiguration> modelConfigurations) {}

    public record ModelConfiguration(String spuId, String ram, String rom) {}

    public record SeriesCount(
            String brandName, String seriesId, String seriesName, long total, long active) {}

    public record Memory(String ram, String rom) {}

    public record StatusBatchPreview(
            @Schema(description = "当前范围及来源状态命中的商品数") long matchedCount,
            @Schema(description = "其中销售状态需要改变的商品数") long changeCount,
            @Schema(description = "本次预览的范围及商品状态版本") String scopeVersion) {}

    public record StatusBatchResult(long changedCount) {}

    public record ModelCount(
            String seriesId, String spuId, String modelName, long total, long active) {}
}
