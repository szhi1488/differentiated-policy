package com.company.policy.mapper;

import com.company.policy.dto.ChannelPlatform;
import com.company.policy.dto.PolicyReviewQuery;
import com.company.policy.dto.PolicyTimelineQuery;
import com.company.policy.entity.PolicyApply;
import com.company.policy.entity.PolicyAuditLog;
import com.company.policy.vo.PolicyApplicability.Scope;
import com.company.policy.vo.PolicySubsidyTimeline.ConfigurationProduct;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface PolicyReviewMapper {
    // 管理员业务字段只读最近正式提交的快照，驳回后的暂存修改不能提前进入列表和筛选。
    String AUDIT_JOIN =
            """
        FROM policy_apply p JOIN (
          SELECT id, policy_id, tenant_key, version, created_at, snapshot_data, audit_status, audit_time, brand_id, series_id,
            NULLIF(JSON_UNQUOTE(JSON_EXTRACT(snapshot_data, '$.applicantName')), 'null') AS applicant_name,
            NULLIF(JSON_UNQUOTE(JSON_EXTRACT(snapshot_data, '$.form.perspective')), 'null') AS channel_type,
            JSON_EXTRACT(snapshot_data, '$.form.selectedPlatforms') AS platforms,
            NULLIF(JSON_UNQUOTE(JSON_EXTRACT(snapshot_data, '$.form.verifyType')), 'null') AS write_off_type,
            JSON_EXTRACT(snapshot_data, '$.form.sceneTypes') AS scene_types
          FROM policy_audit_log
        ) a
          ON a.policy_id = p.id AND a.tenant_key = p.tenant_key
        """;
    String FROM =
            AUDIT_JOIN
                    + " AND a.version=p.current_version "
                    + PolicyReviewWorkflowMapper.ROUND_JOIN;

    record Visibility(boolean company, Long buyerId, List<Long> approvedBrandIds) {}

    String MANAGED_BRAND_IDS =
            "<foreach collection='scope.approvedBrandIds' item='brand' open='(' separator=',' close=')'>#{brand}</foreach>";
    // 在途轮次按冻结指派读取。现任采购还可查本品牌其他人已批的轮次。
    String VISIBLE_FROM =
            AUDIT_JOIN
                    + "<choose><when test='!scope.company'> AND a.version = "
                    + "<if test='!scope.approvedBrandIds.isEmpty()'>CASE WHEN p.status='APPROVED' AND p.brand_id IN "
                    + MANAGED_BRAND_IDS
                    + " THEN p.current_version ELSE </if>(SELECT MAX(m.version) "
                    + PolicyPurchaseReviewMapper.VISIBLE_ASSIGNMENTS
                    + """
            AND m.tenant_key=p.tenant_key AND m.policy_id=p.id AND m.user_id=#{scope.buyerId,jdbcType=BIGINT})
            <if test='!scope.approvedBrandIds.isEmpty()'> END </if>
        </when><otherwise>AND a.version=p.current_version</otherwise></choose>
        """
                    + PolicyReviewWorkflowMapper.ROUND_JOIN;
    String ROUND_STATUS =
            " CASE WHEN a.audit_status='SUBMITTED' THEN 'PENDING' ELSE a.audit_status END ";
    String PRODUCT_SIGNER =
            """
            LEFT JOIN policy_review_decision d ON d.policy_id=r.policy_id AND d.version=r.version
              AND d.tenant_key=r.tenant_key AND d.group_code='PRODUCT'
            LEFT JOIN policy_review_member signer ON signer.id=d.member_id AND signer.tenant_key=d.tenant_key
              AND signer.policy_id=d.policy_id AND signer.version=d.version AND signer.group_code=d.group_code
            """;
    String COLUMNS =
            """
        p.id, p.policy_no, p.tenant_key, p.applicant_id, a.applicant_name, a.brand_id, a.series_id,
        a.channel_type, a.platforms, a.write_off_type, a.scene_types,
        """
                    + ROUND_STATUS
                    + """
         AS status, p.record_version, a.version AS current_version, a.created_at AS created_at,
        signer.display_name AS product_reviewer_name, d.decided_at AS product_reviewed_at,
        """
                    + PolicyReviewWorkflowMapper.CURRENT_STAGE
                    + " AS review_stage, p.end_time, "
                    + PolicyExecutionMapper.STATE_COLUMNS;
    String SUBMITTED =
            """
        WHERE p.tenant_key = #{tenantKey} AND p.is_deleted = 0
          AND p.status IN ('PENDING', 'APPROVED', 'REJECTED', 'WITHDRAWN')
        """;
    String FILTERS =
            "<if test='q.reviewStage != null'>AND a.audit_status='SUBMITTED' AND "
                    + PolicyReviewWorkflowMapper.CURRENT_STAGE
                    + " = #{q.reviewStage}</if>"
                    + """
        <if test="q.perspective != null">AND a.channel_type = #{q.perspective}</if>
        <if test="q.platformCode != null">AND JSON_CONTAINS(a.platforms, JSON_QUOTE(#{q.platformCode}))</if>
        <if test="q.verifyType != null">AND a.write_off_type = #{q.verifyType}</if>
        <choose>
          <when test="q.sceneType == 'NONE'">AND a.channel_type = 'RETAIL' AND JSON_LENGTH(a.scene_types) = 0</when>
          <when test="q.sceneType != null">AND JSON_CONTAINS(a.scene_types, JSON_QUOTE(#{q.sceneType}))</when>
        </choose>
        <if test="q.applicant != null">AND LOWER(a.applicant_name) LIKE LOWER(#{q.applicant}) ESCAPE '!'</if>
        <if test="q.submittedFrom != null">AND a.created_at &gt;= #{q.submittedFrom}</if>
        <if test="q.submittedBefore != null">AND a.created_at &lt; #{q.submittedBefore}</if>
        <if test="q.keyword != null">
          AND (LOWER(p.policy_no) LIKE LOWER(#{q.keyword}) ESCAPE '!'
            OR LOWER(CONCAT('ZC-', CASE WHEN p.id &lt; 1000000
              THEN LPAD(TRIM(CAST(p.id AS CHAR(20))), 6, '0')
              ELSE TRIM(CAST(p.id AS CHAR(20))) END)) LIKE LOWER(#{q.keyword}) ESCAPE '!'
            OR LOWER(a.applicant_name) LIKE LOWER(#{q.keyword}) ESCAPE '!'
            OR JSON_SEARCH(LOWER(a.snapshot_data), 'one', LOWER(#{q.keyword}), '!', '$.goods[*].modelname') IS NOT NULL)
        </if>
        """;

    @Select(
            "<script>SELECT "
                    + ROUND_STATUS
                    + " AS status, COUNT(*) AS total "
                    + VISIBLE_FROM
                    + SUBMITTED
                    + FILTERS
                    + " GROUP BY "
                    + ROUND_STATUS
                    + "</script>")
    List<StatusCount> counts(String tenantKey, PolicyReviewQuery q, Visibility scope);

    @Select(
            "<script>SELECT "
                    + COLUMNS
                    + VISIBLE_FROM
                    + PRODUCT_SIGNER
                    + SUBMITTED
                    + FILTERS
                    + "<if test='q.status != null'> AND "
                    + ROUND_STATUS
                    + " = #{q.status}</if>"
                    + " ORDER BY a.created_at DESC, a.id DESC LIMIT #{q.pageSize} OFFSET #{offset}</script>")
    List<PolicyApply> list(String tenantKey, PolicyReviewQuery q, long offset, Visibility scope);

    @Select(
            "<script>SELECT "
                    + COLUMNS
                    + VISIBLE_FROM
                    + PRODUCT_SIGNER
                    + SUBMITTED
                    + " AND p.id=#{id}</script>")
    PolicyApply latestVisible(long id, String tenantKey, Visibility scope);

    @Select(
            "SELECT "
                    + COLUMNS
                    + ", p.start_time "
                    + FROM
                    + PRODUCT_SIGNER
                    + SUBMITTED
                    + " AND p.id = #{id}")
    PolicyApply find(long id, String tenantKey);

    @Select(
            "SELECT "
                    + PolicyApplyMapper.AUDIT_COLUMNS
                    + ", a.snapshot_data FROM policy_audit_log a WHERE "
                    + PolicyApplyMapper.AUDIT_SCOPE
                    + " AND a.version=#{version}")
    PolicyAuditLog current(long id, String tenantKey, int version);

    @Select(
            "<script>SELECT a.id, a.policy_id, a.version,"
                    + PolicyAmendmentMapper.EXECUTION_SNAPSHOT_AT
                    + """
         AS snapshot_data, a.created_at, a.audit_time,
         JSON_UNQUOTE(JSON_EXTRACT(a.snapshot_data,'$.form.endTime')) AS original_filed_end
        FROM policy_audit_log a
        JOIN policy_apply p ON p.id = a.policy_id AND p.tenant_key = a.tenant_key
        WHERE p.tenant_key = #{tenantKey} AND p.is_deleted = 0
          AND p.status = 'APPROVED' AND a.audit_status = 'APPROVED'
          AND a.version=p.current_version
          AND a.id IN
          <foreach collection="auditIds" item="auditId" open="(" separator="," close=")">#{auditId}</foreach>
        ORDER BY a.created_at, a.id
        </script>
        """)
    List<PolicyAuditLog> coverageSnapshotsAt(
            String tenantKey, List<Long> auditIds, LocalDateTime asOf);

    default List<PolicyAuditLog> coverageSnapshots(String tenantKey, List<Long> auditIds) {
        return coverageSnapshotsAt(tenantKey, auditIds, null);
    }

    // 实际时段可能因整轮撤销而退出日期索引，其他原单冻结的选择仍按该单申报及延期截止失效。
    @Select(
            """
            <script>
            SELECT p.id AS policy_id,
                   JSON_UNQUOTE(JSON_EXTRACT(a.snapshot_data,'$.form.endTime')) AS filed_end,
                   (SELECT MAX(m.period_end) FROM policy_amendment m WHERE m.policy_id=p.id AND m.policy_version=a.version
                    AND m.tenant_key=p.tenant_key AND m.changed_at &lt;= #{asOf}) AS amended_end,
                   (SELECT MAX(c.actual_end) FROM policy_time_change c
                    WHERE c.policy_id=p.id AND c.tenant_key=p.tenant_key AND c.audit_log_id=a.id
                      AND c.direction='EXTEND' AND c.changed_at &lt;= #{asOf}) AS extended_end
            FROM policy_apply p
            JOIN policy_audit_log a ON a.policy_id=p.id AND a.tenant_key=p.tenant_key
              AND a.version=p.current_version
            WHERE p.tenant_key=#{tenant} AND p.channel_type=#{channel} AND p.is_deleted=0
              AND p.status='APPROVED' AND a.audit_status='APPROVED' AND a.audit_time &lt;= #{asOf}
              AND p.id IN <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    List<SelectedPolicyEnd> selectedPolicyEnds(
            String tenant, String channel, LocalDateTime asOf, List<Long> ids);

    record SelectedPolicyEnd(
            long policyId, String filedEnd, LocalDateTime extendedEnd, LocalDateTime amendedEnd) {}

    // 负责一个实际使用的平台即可发起整单调整。旧单的分工、日期和渠道独立于本次表单。
    String ADJUSTABLE =
            """
            FROM policy_apply p
            JOIN policy_audit_log a ON a.policy_id=p.id AND a.tenant_key=p.tenant_key AND a.version=p.current_version
            WHERE p.tenant_key=#{tenant} AND p.is_deleted=0 AND p.status='APPROVED' AND a.audit_status='APPROVED'
              AND NOT EXISTS (SELECT 1 FROM policy_execution_closure closed WHERE closed.policy_id=p.id
                  AND closed.tenant_key=p.tenant_key AND closed.policy_version=a.version)
              AND EXISTS (
                SELECT 1 FROM user_platform_assignment u
                JOIN user_info owner ON owner.id=u.user_id AND owner.tenant_key=u.tenant_key
                JOIN policy_goods_detail d ON d.platform_code=u.platform_code
                WHERE d.policy_id=p.id AND d.version=a.version AND u.tenant_key=p.tenant_key
                  AND u.perspective=p.channel_type AND u.user_id=#{applicantId}
                  AND owner.is_deleted=0 AND u.member_kind='SUBMITTER')
            """;

    @Select(
            """
            SELECT p.id AS policy_id, a.id AS audit_id, p.channel_type AS perspective,
                   p.applicant_id, p.platforms,
                   p.record_version, p.end_time,
                   JSON_UNQUOTE(JSON_EXTRACT(
            """
                    + PolicyAmendmentMapper.EXECUTION_SNAPSHOT
                    + """
                   , '$.form.startTime')) AS start_time
            """
                    + ADJUSTABLE
                    + """
                       AND a.audit_time <= #{asOf}
                       AND (#{brandId} IS NULL OR a.brand_id=#{brandId})
                       AND (#{seriesId} IS NULL OR a.series_id=#{seriesId})
                       AND (p.applicant_id=#{applicantId}
                         OR p.end_time >= #{today})
                     ORDER BY p.id DESC
                     """)
    List<AdjustmentCandidate> adjustmentCandidates(
            String tenant,
            long applicantId,
            LocalDateTime asOf,
            String today,
            Long brandId,
            Long seriesId);

    record AdjustmentCandidate(
            long policyId,
            long auditId,
            String perspective,
            long applicantId,
            String platforms,
            int recordVersion,
            LocalDateTime endTime,
            String startTime) {}

    @Select(
            """
            <script>SELECT DISTINCT detail.spu_id FROM policy_goods_detail detail
            JOIN (SELECT p.id, a.version
            """
                    + ADJUSTABLE
                    + """
                      AND a.id IN <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
                    ) eligible ON detail.policy_id=eligible.id AND detail.version=eligible.version
                    </script>
                    """)
    List<Long> adjustmentModels(String tenant, long applicantId, List<Long> ids);

    @Select(
            """
        <script>SELECT DISTINCT detail.goods_id FROM policy_goods_detail detail
        JOIN (SELECT p.id, a.version
        """
                    + ADJUSTABLE
                    + """
              AND p.applicant_id=#{applicantId}
              AND a.id IN <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            ) eligible ON detail.policy_id=eligible.id AND detail.version=eligible.version
        </script>
        """)
    List<Long> extensionGoods(String tenant, long applicantId, List<Long> ids);

    // 只读取同公司、同渠道、实际平台和标准商品相交的已批轮次。
    // 若主表在回放时刻后改过，当前起止不能排除当时的候选，交给该时刻的快照和已落账流水判定。
    @Select(
            """
        <script>
        SELECT DISTINCT a.id
        FROM policy_apply p
        JOIN policy_audit_log a ON a.policy_id = p.id AND a.version = p.current_version AND a.tenant_key = p.tenant_key
        JOIN policy_goods_detail d ON d.policy_id = p.id AND d.version = a.version
        WHERE p.tenant_key = #{tenantKey} AND p.channel_type = #{channel} AND p.is_deleted = 0
          AND p.id != #{draftId} AND p.status = 'APPROVED' AND a.audit_status = 'APPROVED'
          AND a.audit_time &lt;= #{asOf}
          AND (p.updated_at &gt; #{asOf}
              OR (LEFT(JSON_UNQUOTE(JSON_EXTRACT(a.snapshot_data, '$.form.startTime')), 10) &lt;= #{lastDate}
          AND (LEFT(JSON_UNQUOTE(JSON_EXTRACT(a.snapshot_data, '$.form.endTime')), 10) &gt;= #{firstDate}
               OR LEFT(p.end_time, 10) &gt;= #{firstDate}))
              OR ((LEFT(p.start_time,10) &lt;= #{lastDate}<if test="workflow"> OR p.start_time IS NULL</if>)
                  AND (LEFT(p.end_time,10) &gt;= #{firstDate}<if test="workflow"> OR p.end_time IS NULL</if>)))
          AND (d.goods_id, d.platform_code) IN
          <foreach collection="scopes" item="s" open="(" separator="," close=")">(#{s.goodsId}, #{s.platformCode})</foreach>
        </script>
        """)
    List<Long> overlappingAuditIds(
            String tenantKey,
            long draftId,
            String channel,
            LocalDateTime asOf,
            String firstDate,
            String lastDate,
            List<Scope> scopes,
            boolean workflow);

    @Select(
            """
        <script>SELECT id FROM spu WHERE id IN
        <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
        ORDER BY id FOR UPDATE</script>
        """)
    List<Long> lockScopeModels(List<Long> ids);

    @Select("SELECT b.name FROM goods g JOIN brand b ON b.id = g.brand_id WHERE g.id = #{goodsId}")
    String goodsBrandName(long goodsId);

    @Select("SELECT b.name FROM spu p JOIN brand b ON b.id = p.brand_id WHERE p.id = #{spuId}")
    String modelBrandName(long spuId);

    @Select(
            """
        SELECT g.id AS goods_id, g.goods_name, c.color_name
        FROM goods g JOIN color_dict c ON c.id = g.color_id
        WHERE g.spu_id = #{spuId} AND g.ram = #{ram} AND g.rom = #{rom}
        ORDER BY g.id
        """)
    List<ConfigurationProduct> configurationGoods(long spuId, String ram, String rom);

    // 只取原单日期和轮次索引，完整快照按命中的展示窗口分批读取。
    @Select(
            """
        <script>
        SELECT a.id,
            LEFT(JSON_UNQUOTE(JSON_EXTRACT(
        """
                    + PolicyAmendmentMapper.EXECUTION_SNAPSHOT
                    + """
            , '$.form.startTime')), 10) AS first_date,
            LEFT(COALESCE(p.end_time, JSON_UNQUOTE(JSON_EXTRACT(a.snapshot_data, '$.form.endTime'))), 10) AS last_date
        FROM policy_apply p
        JOIN policy_audit_log a ON a.policy_id = p.id AND a.version = p.current_version AND a.tenant_key = p.tenant_key
        WHERE p.tenant_key = #{tenant} AND p.is_deleted = 0 AND p.status = 'APPROVED'
          AND a.audit_status = 'APPROVED' AND a.audit_time &lt;= #{asOf}
          AND EXISTS (SELECT 1 FROM policy_goods_detail d
              WHERE d.policy_id = p.id AND d.version = p.current_version
                AND d.spu_id = #{query.spuId} AND d.ram = #{query.ram} AND d.rom = #{query.rom}
                AND (p.channel_type, d.platform_code) IN
                <foreach collection="scopes" item="scope" open="(" separator="," close=")">
                  (#{scope.perspective}, #{scope.platformCode})
                </foreach>)
        ORDER BY a.created_at, a.id
        </script>
        """)
    List<TimelineIndex> timelineIndex(
            String tenant,
            PolicyTimelineQuery query,
            List<ChannelPlatform> scopes,
            LocalDateTime asOf);

    record TimelineIndex(long id, String firstDate, String lastDate) {}

    @Update(
            """
        UPDATE policy_apply SET status = #{status}, record_version = record_version + 1, updated_at = #{now}
        WHERE id = #{id} AND tenant_key = #{tenantKey} AND is_deleted = 0 AND status = 'PENDING'
          AND record_version = #{recordVersion} AND current_version = #{version}
        """)
    int review(
            long id,
            String tenantKey,
            int recordVersion,
            int version,
            String status,
            LocalDateTime now);

    @Update(
            """
        UPDATE policy_audit_log SET audit_status = #{status}, auditor_id = #{auditorId},
          auditor_name = #{auditorName}, audit_comment = #{remark}, audit_time = #{now}
        WHERE policy_id = #{id} AND tenant_key = #{tenantKey} AND version = #{version}
          AND audit_status = 'SUBMITTED'
        """)
    int reviewAudit(
            long id,
            String tenantKey,
            int version,
            String status,
            long auditorId,
            String auditorName,
            String remark,
            LocalDateTime now);

    String PURCHASE_SCOPE =
            "<if test='!scope.company'> AND (<if test='!scope.approvedBrandIds.isEmpty()'>"
                    + "(a.audit_status='APPROVED' AND a.brand_id IN "
                    + MANAGED_BRAND_IDS
                    + ") OR </if>EXISTS (SELECT 1 "
                    + PolicyPurchaseReviewMapper.VISIBLE_ASSIGNMENTS
                    + " AND m.tenant_key=a.tenant_key AND m.policy_id=a.policy_id AND m.version=a.version AND m.user_id=#{scope.buyerId,jdbcType=BIGINT}))</if>";

    @Select(
            "<script>SELECT COUNT(*) FROM policy_audit_log a WHERE "
                    + PolicyApplyMapper.AUDIT_SCOPE
                    + PURCHASE_SCOPE
                    + "</script>")
    long countVisibleAudits(long id, String tenantKey, Visibility scope);

    @Select(
            "<script>SELECT COUNT(*) FROM policy_audit_log a WHERE "
                    + PolicyApplyMapper.AUDIT_SCOPE
                    + " AND a.id=#{logId}"
                    + PURCHASE_SCOPE
                    + "</script>")
    boolean canReadAudit(long id, String tenantKey, long logId, Visibility scope);

    @Select(
            "<script>SELECT "
                    + PolicyApplyMapper.AUDIT_COLUMNS
                    + " FROM policy_audit_log a WHERE "
                    + PolicyApplyMapper.AUDIT_SCOPE
                    + PURCHASE_SCOPE
                    + " ORDER BY a.version DESC LIMIT #{size} OFFSET #{offset}</script>")
    List<PolicyAuditLog> visibleAudits(
            long id, String tenantKey, Visibility scope, int size, long offset);

    record StatusCount(String status, long total) {}
}
