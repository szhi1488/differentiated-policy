package com.company.policy.entity;

import java.time.LocalDateTime;
import lombok.Data;

/** 改期、撤销及终止共用的原单执行字段。每张业务表独立编号，轮内顺序按生效后的主表版本。 */
@Data
public class PolicyTimeChange {
    private Long id;
    private Long policyId;
    private String tenantKey;
    private Integer policyVersion;
    private Long auditLogId;
    private Integer afterRecordVersion;
    private Long precedingExtensionId;
    private String direction;
    private LocalDateTime previousEnd;
    private LocalDateTime requestedEnd;
    private LocalDateTime actualEnd;
    private LocalDateTime effectiveAt;
    private LocalDateTime changedAt;
    private String reason;
    private Long actorId;
    private String actorName;
    private String attachmentJson;
    private String consentJson;
    private String requestKey;
    private String requestHash;
    private Long sourcePolicyId;
    private Integer sourceVersion;
}
