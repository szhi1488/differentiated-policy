package com.company.policy.entity;

import java.time.LocalDateTime;
import lombok.Data;

@Data
public class PolicyApply {
    private Long id;
    private String policyNo;
    private String tenantKey;
    private Long applicantId;
    private String applicantName;
    private Long brandId;
    private Long seriesId;
    private String channelType;
    private String platforms;
    private String writeOffType;
    private String sceneTypes;
    private Boolean isEstimated;
    private Boolean isContentScene;
    private LocalDateTime startTime;
    private LocalDateTime endTime;
    private String remark;
    private String goodsFormJson;
    private String attachmentUrls;
    private String status;
    private String executionDirection;
    private LocalDateTime executionFrom;
    private String reviewStage;
    private boolean canWithdraw;
    private String productReviewerName;
    private LocalDateTime productReviewedAt;
    private int currentVersion;
    private int recordVersion;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
