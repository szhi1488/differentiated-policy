package com.company.policy.vo;

import com.company.policy.dto.GoodsSyncRequest.Mode;
import com.company.policy.dto.JackyunGoodsQuery.Phase;
import com.company.policy.entity.GoodsSyncJob;
import com.company.policy.entity.SourceGoodsItem;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.util.List;

public record GoodsSyncResponse(
        String id,
        String brandName,
        Mode syncMode,
        LocalDate syncDate,
        Phase syncPhase,
        @Schema(allowableValues = {"QUEUED", "RUNNING", "PAUSED", "SUCCEEDED", "CANCELLED"})
                String status,
        @Schema(description = "已保存进度的页数，含用于结束阶段的空页") int pageCount,
        @Schema(description = "成功暂存的来源行累计数，含重复 SKU，取消后保留") long readCount,
        @Schema(description = "进行中或暂停时为已暂存的不同 SKU 数，成功后为正式处理的不同 SKU 数，取消后为零") long contentCount,
        String errorCode,
        boolean canResume,
        @Schema(description = "操作版本。暂停、继续、取消或成功入库时递增") int recordVersion) {
    public static GoodsSyncResponse from(GoodsSyncJob job) {
        return new GoodsSyncResponse(
                job.getId().toString(),
                job.getBrandName(),
                job.getSyncMode(),
                job.getSyncDate(),
                job.getSyncPhase(),
                job.getStatus(),
                job.getPageCount(),
                job.getReadCount(),
                job.getContentCount(),
                job.getErrorCode(),
                "PAUSED".equals(job.getStatus()) && job.isReady(),
                job.getRecordVersion());
    }

    public record Overview(boolean configured, List<GoodsSyncResponse> jobs) {}

    public record SourceBrands(List<String> brandNames) {}

    public record Source(
            String id,
            String brandName,
            String goodsName,
            String goodsNo,
            String skuName,
            String cateName,
            String goodsField4,
            String goodsField1,
            String goodsField5,
            String skuId,
            String cateFullName,
            LocalDate createdDate,
            Long gmtModified,
            Long goodsGmtModified,
            Boolean isBlockup,
            Boolean isPackageGood,
            String cleanStatus) {
        public static Source from(SourceGoodsItem item) {
            return new Source(
                    item.getId().toString(),
                    item.getBrandName(),
                    item.getGoodsName(),
                    item.getGoodsNo(),
                    item.getSkuName(),
                    item.getCateName(),
                    item.getGoodsField4(),
                    item.getGoodsField1(),
                    item.getGoodsField5(),
                    item.getSkuId(),
                    item.getCateFullName(),
                    item.getCreatedDate(),
                    item.getGmtModified(),
                    item.getGoodsGmtModified(),
                    item.getIsBlockup(),
                    item.getIsPackageGood(),
                    item.getCleanStatus());
        }
    }
}
