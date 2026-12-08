package com.company.policy.mapper;

import com.company.policy.dto.PolicyListQuery;
import com.company.policy.entity.PolicyApply;
import com.company.policy.entity.PolicyAuditLog;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface PolicyApplyMapper {
    String COLUMNS =
            """
        id, policy_no, tenant_key, applicant_id, applicant_name, brand_id, series_id, channel_type, platforms, write_off_type,
        scene_types, is_estimated, is_content_scene, start_time, end_time, remark, goods_form_json, attachment_urls,
        status, current_version, record_version
        """;
    String OWNED =
            """
        tenant_key = #{tenantKey} AND applicant_id = #{applicantId} AND is_deleted = 0
        """;
    String MINE_FILTERS =
            """
        <if test="query.status != null">AND status = #{query.status}</if>
        <if test="query.perspective != null">AND channel_type = #{query.perspective}</if>
        <if test="query.platformCode != null">
            AND JSON_CONTAINS(platforms, JSON_QUOTE(#{query.platformCode}))
        </if>
        """;
    String OWNER_STAGE =
            "(SELECT "
                    + PolicyReviewWorkflowMapper.CURRENT_STAGE
                    + " FROM policy_audit_log a "
                    + PolicyReviewWorkflowMapper.ROUND_JOIN
                    + " WHERE a.policy_id=p.id AND a.tenant_key=p.tenant_key AND a.version=p.current_version) AS review_stage ";
    String WITHDRAWING_ACCOUNT =
            " FROM user_info u WHERE u.is_deleted=0 AND "
                    + RoleAccessMapper.ACTIVE_OPERATIONS
                    + " AND "
                    + RoleAccessMapper.CAN_SUBMIT;
    String OWNER_STATE =
            OWNER_STAGE
                    + ", (p.status='PENDING' AND EXISTS (SELECT 1 "
                    + WITHDRAWING_ACCOUNT
                    + " AND u.tenant_key=p.tenant_key AND u.id=p.applicant_id) AND EXISTS ("
                    + """
                      SELECT 1 FROM policy_audit_log a JOIN policy_review_round r
                        ON r.tenant_key=a.tenant_key AND r.policy_id=a.policy_id AND r.version=a.version
                      WHERE a.tenant_key=p.tenant_key AND a.policy_id=p.id AND a.version=p.current_version
                        AND a.audit_status='SUBMITTED' AND r.stage IN ('PRODUCT_REVIEW','PURCHASE_REVIEW'))
                      AND NOT EXISTS (SELECT 1 FROM policy_review_decision d WHERE d.tenant_key=p.tenant_key
                        AND d.policy_id=p.id AND d.version=p.current_version)) AS can_withdraw,
                      """
                    + PolicyExecutionMapper.TERMINAL_DIRECTION
                    + " AS execution_direction, CASE WHEN p.status='APPROVED' THEN (SELECT "
                    + PolicyExecutionMapper.EFFECTIVE_START
                    + " FROM policy_audit_log a WHERE a.policy_id=p.id AND a.tenant_key=p.tenant_key "
                    + "AND a.version=p.current_version) END AS execution_from ";
    String AUDIT_COLUMNS =
            """
            a.id, a.policy_id, a.version, a.audit_status, a.auditor_name, a.audit_comment, a.audit_time, a.created_at,
            a.withdrawn_by_name, a.withdrawn_at, a.withdraw_reason,
            CASE WHEN a.audit_status='REJECTED' THEN
              (SELECT CASE d.group_code WHEN 'PRODUCT' THEN 'PRODUCT_REVIEW' WHEN 'PURCHASE' THEN 'PURCHASE_REVIEW' END
                FROM policy_review_decision d WHERE d.policy_id=a.policy_id AND d.tenant_key=a.tenant_key
                  AND d.version=a.version AND d.decision='REJECT') END AS rejected_at_stage
            """;
    String AUDIT_SCOPE = "a.policy_id = #{id} AND a.tenant_key = #{tenantKey}";

    @Select("<script>SELECT COUNT(*) FROM policy_apply WHERE " + OWNED + MINE_FILTERS + "</script>")
    long countMine(String tenantKey, long applicantId, PolicyListQuery query);

    @Select(
            "<script>SELECT id, policy_no, status, record_version, current_version, channel_type,"
                    + " end_time, platforms, created_at, updated_at, "
                    + OWNER_STATE
                    + " FROM policy_apply p WHERE "
                    + OWNED
                    + MINE_FILTERS
                    + " ORDER BY created_at DESC, id DESC LIMIT #{query.pageSize} OFFSET #{offset}</script>")
    List<PolicyApply> listMine(
            String tenantKey, long applicantId, PolicyListQuery query, long offset);

    @Select(
            "SELECT "
                    + COLUMNS
                    + ", "
                    + OWNER_STATE
                    + " FROM policy_apply p WHERE id = #{id} AND "
                    + OWNED)
    PolicyApply find(long id, String tenantKey, long applicantId);

    @Select("SELECT u.name " + WITHDRAWING_ACCOUNT + " AND u.tenant_key=#{tenant} AND u.id=#{id}")
    String withdrawalActor(String tenant, long id);

    @Select("SELECT " + COLUMNS + " FROM policy_apply WHERE policy_no = #{code} AND " + OWNED)
    PolicyApply findByCode(String code, String tenantKey, long applicantId);

    @Insert(
            """
        INSERT INTO policy_apply (
            policy_no, tenant_key, applicant_id, applicant_name, brand_id, series_id, channel_type, platforms,
            write_off_type, scene_types, is_estimated, is_content_scene, start_time, end_time, remark,
            goods_form_json, attachment_urls, created_at, updated_at
        ) VALUES (
            #{entry.policyNo}, #{entry.tenantKey}, #{entry.applicantId}, #{entry.applicantName},
            #{entry.brandId}, #{entry.seriesId}, #{entry.channelType}, #{entry.platforms}, #{entry.writeOffType}, #{entry.sceneTypes},
            #{entry.isEstimated}, #{entry.isContentScene}, #{entry.startTime}, #{entry.endTime}, #{entry.remark},
            #{entry.goodsFormJson}, #{entry.attachmentUrls}, #{now}, #{now}
        )
        """)
    @Options(useGeneratedKeys = true, keyProperty = "entry.id", keyColumn = "id")
    int insert(@Param("entry") PolicyApply entry, java.time.LocalDateTime now);

    @Update(
            """
        UPDATE policy_apply SET brand_id = #{entry.brandId}, series_id = #{entry.seriesId}, channel_type = #{entry.channelType}, platforms = #{entry.platforms},
            write_off_type = #{entry.writeOffType}, scene_types = #{entry.sceneTypes}, is_estimated = #{entry.isEstimated},
            is_content_scene = #{entry.isContentScene}, start_time = #{entry.startTime}, end_time = #{entry.endTime}, remark = #{entry.remark},
            goods_form_json = #{entry.goodsFormJson},
            attachment_urls = #{entry.attachmentUrls}, record_version = record_version + 1, updated_at = #{now}
        WHERE id = #{entry.id} AND tenant_key = #{entry.tenantKey} AND applicant_id = #{entry.applicantId}
            AND is_deleted = 0 AND record_version = #{entry.recordVersion} AND status IN ('DRAFT', 'REJECTED', 'WITHDRAWN')
        """)
    int updateDraft(@Param("entry") PolicyApply entry, java.time.LocalDateTime now);

    // 条件删除与提交、保存争用同一申请行，已产生提交记录的申请不能物理删除。
    @Delete(
            """
        DELETE FROM policy_apply
        WHERE id = #{entry.id} AND tenant_key = #{entry.tenantKey} AND applicant_id = #{entry.applicantId}
            AND is_deleted = 0 AND status = 'DRAFT' AND current_version = 0
            AND record_version = #{entry.recordVersion}
            AND NOT EXISTS (SELECT 1 FROM policy_audit_log WHERE policy_id = #{entry.id})
            AND NOT EXISTS (SELECT 1 FROM policy_goods_detail WHERE policy_id = #{entry.id})
        """)
    int deleteDraft(@Param("entry") PolicyApply entry);

    @Select(
            """
        SELECT id FROM policy_apply WHERE id=#{id} AND tenant_key=#{tenantKey} AND applicant_id=#{applicantId}
          AND is_deleted=0 AND record_version=#{recordVersion} AND status IN ('DRAFT','REJECTED','WITHDRAWN') FOR UPDATE
        """)
    Long lockEditableForSubmission(PolicyApply entry);

    @Update(
            """
        UPDATE policy_apply SET status = 'PENDING', record_version = record_version + 1,
            current_version = current_version + 1, updated_at = #{now}
        WHERE id = #{entry.id} AND tenant_key = #{entry.tenantKey} AND applicant_id = #{entry.applicantId}
            AND is_deleted = 0 AND record_version = #{entry.recordVersion} AND status IN ('DRAFT', 'REJECTED', 'WITHDRAWN')
        """)
    int markSubmitted(@Param("entry") PolicyApply entry, java.time.LocalDateTime now);

    @Update(
            """
            UPDATE policy_audit_log SET audit_status='WITHDRAWN', withdrawn_by=#{entry.applicantId},
              withdrawn_by_name=#{actorName}, withdrawn_at=#{at}, withdraw_reason=#{reason}
            WHERE policy_id=#{entry.id} AND tenant_key=#{entry.tenantKey} AND version=#{entry.currentVersion}
              AND audit_status='SUBMITTED' AND NOT EXISTS (SELECT 1 FROM policy_review_decision d
                WHERE d.policy_id=#{entry.id} AND d.tenant_key=#{entry.tenantKey} AND d.version=#{entry.currentVersion})
            """)
    int withdrawAudit(
            PolicyApply entry, String actorName, String reason, java.time.LocalDateTime at);

    @Update(
            """
            UPDATE policy_apply SET status='WITHDRAWN', record_version=record_version+1, updated_at=#{at}
            WHERE id=#{entry.id} AND tenant_key=#{entry.tenantKey} AND applicant_id=#{entry.applicantId}
              AND is_deleted=0 AND status='PENDING' AND record_version=#{entry.recordVersion}
              AND current_version=#{entry.currentVersion}
            """)
    int markWithdrawn(PolicyApply entry, java.time.LocalDateTime at);

    @Update(
            """
            UPDATE policy_review_member SET member_status='REMOVED' WHERE policy_id=#{id}
              AND tenant_key=#{tenant} AND version=#{version} AND member_status='ACTIVE'
            """)
    void removeOpenAssignments(String tenant, long id, int version);

    @Insert(
            """
        INSERT INTO policy_audit_log (policy_id, tenant_key, version, snapshot_data, audit_status, created_at, brand_id, series_id, perspective)
        VALUES (#{entry.id}, #{entry.tenantKey}, #{version}, #{snapshot}, 'SUBMITTED', #{now}, #{entry.brandId}, #{entry.seriesId}, #{entry.channelType})
        """)
    int insertAudit(PolicyApply entry, int version, String snapshot, java.time.LocalDateTime now);

    @Insert(
            """
        <script>INSERT INTO policy_round_platform (policy_id,version,tenant_key,perspective,platform_code)
        VALUES <foreach collection="codes" item="code" separator=",">
          (#{entry.id},#{version},#{entry.tenantKey},#{entry.channelType},#{code})
        </foreach></script>
        """)
    int insertPlatforms(PolicyApply entry, int version, List<String> codes);

    @Select(
            """
        SELECT snapshot_data FROM policy_audit_log WHERE policy_id = #{id}
            AND tenant_key = #{tenantKey} AND version = #{version}
        """)
    String findSnapshot(long id, String tenantKey, int version);

    @Select("SELECT COUNT(*) FROM policy_audit_log a WHERE " + AUDIT_SCOPE)
    long countAuditLogs(long id, String tenantKey);

    @Select(
            "SELECT "
                    + AUDIT_COLUMNS
                    + " FROM policy_audit_log a WHERE "
                    + AUDIT_SCOPE
                    + " ORDER BY version DESC LIMIT #{pageSize} OFFSET #{offset}")
    List<PolicyAuditLog> listAuditLogs(long id, String tenantKey, int pageSize, long offset);

    @Select(
            "SELECT "
                    + AUDIT_COLUMNS
                    + ", a.snapshot_data FROM policy_audit_log a WHERE "
                    + AUDIT_SCOPE
                    + " AND id = #{logId}")
    PolicyAuditLog findAuditLog(long id, String tenantKey, long logId);

    @Insert(
            """
        <script>
        INSERT INTO policy_goods_detail (policy_id, version, platform_code, goods_id, spu_id, ram, rom, created_at, brand_id, series_id)
        VALUES
        <foreach collection="lines" item="line" separator=",">
            (#{entry.id}, #{version}, #{line.platform}, #{line.goodsId}, #{line.spuId}, #{line.ram}, #{line.rom}, #{now}, #{entry.brandId}, #{entry.seriesId})
        </foreach>
        </script>
        """)
    int insertDetails(
            PolicyApply entry,
            int version,
            @Param("lines") List<DetailLine> lines,
            java.time.LocalDateTime now);

    record DetailLine(String platform, long goodsId, long spuId, String ram, String rom) {}
}
