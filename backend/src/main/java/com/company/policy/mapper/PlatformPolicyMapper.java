package com.company.policy.mapper;

import com.company.policy.dto.ChannelPlatform;
import com.company.policy.dto.PolicyListQuery;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

/** 平台成员查阅最新正式轮次，百亿淘宝与拼多多的成员可互查两边的政策。 */
@Mapper
public interface PlatformPolicyMapper {
    String MEMBER_JOIN =
            """
        JOIN user_platform_assignment m ON m.tenant_key=t.tenant_key AND m.user_id=#{userId}
          AND m.perspective=t.perspective
          AND (m.platform_code=t.platform_code OR
            (t.perspective='BILLION' AND t.platform_code IN ('TAOBAO','PDD') AND m.platform_code IN ('TAOBAO','PDD')))
        """;
    String SCOPE =
            """
        FROM policy_apply p
        JOIN policy_audit_log a ON a.policy_id=p.id AND a.tenant_key=p.tenant_key AND a.version=p.current_version
        JOIN policy_review_round r ON r.policy_id=a.policy_id AND r.tenant_key=a.tenant_key AND r.version=a.version
        WHERE p.tenant_key=#{tenant} AND p.is_deleted=0 AND p.status IN ('PENDING','REJECTED','APPROVED','WITHDRAWN')
          AND EXISTS (SELECT 1 FROM policy_round_platform t
        """
                    + MEMBER_JOIN
                    + """
            WHERE t.policy_id=a.policy_id AND t.version=a.version AND t.tenant_key=p.tenant_key)
        """;
    String FILTERS =
            """
        <if test="query.status != null"> AND p.status=#{query.status}</if>
        <if test="query.perspective != null"> AND a.perspective=#{query.perspective}</if>
        <if test="query.platformCode != null"> AND EXISTS (SELECT 1 FROM policy_round_platform rp
          WHERE rp.policy_id=a.policy_id AND rp.version=a.version AND rp.platform_code=#{query.platformCode})</if>
        """;

    record ListRow(
            long id,
            String status,
            int recordVersion,
            int version,
            String perspective,
            String platforms,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            String submittedEnd,
            LocalDateTime effectiveEnd,
            String stage,
            String executionDirection,
            LocalDateTime executionFrom) {}

    record Submitted(
            String status,
            int recordVersion,
            int version,
            String stage,
            String snapshotData,
            String executionDirection,
            LocalDateTime executionFrom,
            LocalDateTime effectiveEnd) {}

    @Select(
            "SELECT DISTINCT t.perspective,t.platform_code FROM platform_team t "
                    + MEMBER_JOIN
                    + " WHERE t.tenant_key=#{tenant} ORDER BY t.perspective,t.platform_code")
    List<ChannelPlatform> readablePlatforms(String tenant, long userId);

    @Select("<script>SELECT COUNT(*) " + SCOPE + FILTERS + "</script>")
    long count(String tenant, long userId, PolicyListQuery query);

    @Select(
            "<script>"
                    + """
        SELECT p.id,p.status,p.record_version,a.version,a.perspective,
          JSON_EXTRACT(a.snapshot_data,'$.form.selectedPlatforms') AS platforms,
          p.created_at, COALESCE(a.withdrawn_at,a.audit_time,a.created_at) AS updated_at,
          JSON_UNQUOTE(JSON_EXTRACT(a.snapshot_data,'$.form.endTime')) AS submitted_end,
          CASE WHEN p.status='APPROVED' THEN p.end_time END AS effective_end,r.stage,
        """
                    + PolicyExecutionMapper.STATE_COLUMNS
                    + SCOPE
                    + FILTERS
                    + " ORDER BY a.created_at DESC,a.id DESC LIMIT #{query.pageSize} OFFSET #{offset}</script>")
    List<ListRow> list(String tenant, long userId, PolicyListQuery query, long offset);

    @Select(
            "SELECT p.status,p.record_version,a.version,r.stage,a.snapshot_data,"
                    + PolicyExecutionMapper.STATE_COLUMNS
                    + ", p.end_time AS effective_end "
                    + SCOPE
                    + " AND p.id=#{id}")
    Submitted current(String tenant, long userId, long id);
}
