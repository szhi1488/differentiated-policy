package com.company.policy.dto;

import com.company.policy.common.api.TextOnly;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.util.List;

public record CatalogGoodsStatusBatch(
        @NotNull ScopeType scopeType,
        @Size(max = 50) String brandName,
        @Schema(description = "所属系列的十进制 ID 字符串")
                @Pattern(regexp = "[1-9][0-9]{0,18}")
                @JsonDeserialize(using = TextOnly.class)
                String seriesId,
        @Schema(description = "按机型批量调整时填写完整机型名，覆盖该机型的所有配置和颜色。按系列调整时省略。") @Size(max = 100)
                String modelName,
        @Schema(description = "指定商品时传标准商品 ID 字符串列表，可跨系列及机型")
                @JsonDeserialize(contentUsing = TextOnly.class)
                List<@NotBlank @Pattern(regexp = "[1-9][0-9]{0,18}") String> goodsIds,
        @Schema(description = "按系列或机型选择时取消勾选的商品 ID，可省略")
                @JsonDeserialize(contentUsing = TextOnly.class)
                List<@NotBlank @Pattern(regexp = "[1-9][0-9]{0,18}") String> excludedGoodsIds,
        @Schema(description = "仅更改该原销售状态，省略或 null 时包含全部状态及未知状态")
                @Min(1)
                @Max(4)
                @JsonDeserialize(using = StatusNumber.class)
                Integer fromStatus,
        @Schema(description = "目标销售状态，1 在售、2 待上架、3 已下架、4 已停产")
                @NotNull
                @Min(1)
                @Max(4)
                @JsonDeserialize(using = StatusNumber.class)
                Integer toStatus,
        @Schema(description = "确认时必填，取同一范围最近预览返回的 scopeVersion") @Pattern(regexp = "[0-9a-f]{64}")
                String expectedVersion) {
    public enum ScopeType {
        SERIES,
        MODEL,
        GOODS;

        @JsonCreator
        public static ScopeType fromName(String value) {
            return valueOf(value);
        }
    }

    // 空字符串不得放宽为全部状态，小数不得截断成另一个销售状态。
    public static class StatusNumber extends JsonDeserializer<Integer> {
        @Override
        public Integer deserialize(JsonParser parser, DeserializationContext context)
                throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                return context.reportInputMismatch(Integer.class, "销售状态须为整数。");
            }
            return parser.getIntValue();
        }
    }
}
