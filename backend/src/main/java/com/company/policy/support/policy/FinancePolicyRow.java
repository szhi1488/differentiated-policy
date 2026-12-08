package com.company.policy.support.policy;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 财务政策明细。商品层级按提交轮次冻结，执行起止均含本秒，金额和申报百分数按十进制传递。 */
public record FinancePolicyRow(
        String policyCode,
        String policyName,
        String goodsName,
        String brandName,
        String seriesName,
        String modelName,
        String scope,
        LocalDateTime startAt,
        LocalDateTime endAt,
        String channel,
        String platformName,
        String verificationType,
        String subsidyMethod,
        BigDecimal fixedAmount,
        BigDecimal subsidyRate,
        String calculationBase,
        BigDecimal maxSubsidyAmount,
        Integer nationalSubsidy,
        Integer localSubsidy,
        Integer selfSubsidy,
        Integer estimated,
        Integer declaredQuantity,
        Integer contentScene) {}
