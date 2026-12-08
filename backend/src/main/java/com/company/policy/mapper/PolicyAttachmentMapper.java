package com.company.policy.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface PolicyAttachmentMapper {
    record FileReference(String file, String adjustment) {}

    String FORM_FILE =
            "COALESCE(JSON_CONTAINS(JSON_EXTRACT(a.snapshot_data, '$.form.attachmentInfo'), #{reference.file}), 0)";
    String DRAFT_FILE = "COALESCE(JSON_CONTAINS(p.attachment_urls, #{reference.file}), 0)";
    String ADJUSTMENT_FILE =
            "COALESCE(JSON_CONTAINS(JSON_EXTRACT(a.snapshot_data, '$.consent.endAdjustments'), #{reference.adjustment}), 0)";
    String HISTORICAL_FILE = FORM_FILE + " OR " + ADJUSTMENT_FILE;

    // 保留父申请行，供服务区分申请不可见、轮次不存在和该轮没有此文件。
    String HISTORY =
            """
            SELECT p.status, a.id AS audit_id,
            """
                    + HISTORICAL_FILE
                    + """
              AS attached
            FROM policy_apply p LEFT JOIN policy_audit_log a
              ON a.policy_id = p.id AND a.tenant_key = p.tenant_key AND a.id = #{logId}
            WHERE p.id = #{policyId} AND p.tenant_key = #{tenantKey} AND p.is_deleted = 0
            """;

    @Select(
            """
            SELECT p.status, a.id AS audit_id, CASE WHEN p.status IN ('DRAFT', 'REJECTED', 'WITHDRAWN') THEN
            """
                    + DRAFT_FILE
                    + " ELSE "
                    + FORM_FILE
                    + " END OR "
                    + ADJUSTMENT_FILE
                    + """
              AS attached
            FROM policy_apply p LEFT JOIN policy_audit_log a
              ON a.policy_id = p.id AND a.tenant_key = p.tenant_key AND a.version = p.current_version
            WHERE p.id = #{policyId} AND p.tenant_key = #{tenantKey}
              AND p.applicant_id = #{applicantId} AND p.is_deleted = 0
            """)
    Membership current(long policyId, String tenantKey, long applicantId, FileReference reference);

    @Select(HISTORY + " AND p.applicant_id = #{applicantId}")
    Membership applicantHistory(
            long policyId, long logId, String tenantKey, long applicantId, FileReference reference);

    @Select(
            "SELECT version FROM policy_audit_log WHERE tenant_key=#{tenant} AND policy_id=#{id} AND id=#{logId}")
    Integer versionOf(String tenant, long id, long logId);

    @Select(
            "SELECT p.status, a.id AS audit_id, "
                    + HISTORICAL_FILE
                    + " AS attached "
                    + PlatformPolicyMapper.SCOPE
                    + " AND p.id=#{id} AND a.version=#{version}")
    Membership sharedRound(
            String tenant, long userId, long id, int version, FileReference reference);

    @Select(
            "SELECT p.status, a.id AS audit_id, "
                    + HISTORICAL_FILE
                    + " AS attached "
                    + PolicyReviewRoundMapper.VISIBLE_ROUND)
    Membership reviewRound(
            String tenant, long userId, long id, int version, FileReference reference);

    String RECORD_FILE_SCOPE =
            " c WHERE c.policy_id=p.id AND c.tenant_key=p.tenant_key AND c.policy_version=a.version"
                    + " AND c.audit_log_id=a.id AND c.id=#{recordId} AND JSON_CONTAINS(c.attachment_json, #{reference.file})) ";
    // 两张表的编号独立。下载入口指定记录类型，再校验这条记录实际引用的文件。
    String CHANGE_FILE =
            "SELECT p.status, a.id AS audit_id, CASE WHEN #{closure} THEN EXISTS (SELECT 1 FROM policy_execution_closure"
                    + RECORD_FILE_SCOPE
                    + "ELSE EXISTS (SELECT 1 FROM policy_time_change"
                    + RECORD_FILE_SCOPE
                    + "END AS attached ";

    @Select(CHANGE_FILE + PlatformPolicyMapper.SCOPE + " AND p.id=#{id} AND a.version=#{version}")
    Membership sharedChange(
            String tenant,
            long userId,
            long id,
            int version,
            long recordId,
            boolean closure,
            FileReference reference);

    @Select(CHANGE_FILE + PolicyReviewRoundMapper.VISIBLE_ROUND)
    Membership changeFile(
            String tenant,
            long userId,
            long id,
            int version,
            long recordId,
            boolean closure,
            FileReference reference);

    record Membership(String status, Long auditId, boolean attached) {}

    // 已删除申请、历轮快照、普通改期与撤销终止均保留附件引用。
    @Select(
            "SELECT EXISTS(SELECT 1 FROM policy_apply p WHERE "
                    + DRAFT_FILE
                    + ") OR EXISTS(SELECT 1 FROM policy_audit_log a WHERE "
                    + HISTORICAL_FILE
                    + ") OR EXISTS(SELECT 1 FROM policy_time_change c WHERE JSON_CONTAINS(c.attachment_json, #{reference.file}))"
                    + " OR EXISTS(SELECT 1 FROM policy_execution_closure c WHERE JSON_CONTAINS(c.attachment_json, #{reference.file}))")
    boolean attachmentReferenced(@Param("reference") FileReference reference);
}
