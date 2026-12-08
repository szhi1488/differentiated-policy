package com.company.policy.mapper;

import com.company.policy.entity.PolicyApply;
import com.company.policy.entity.PolicyTimeChange;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface PolicyTimeChangeMapper {
    String POLICY_SCOPE =
            """
             c
            JOIN policy_apply p ON p.id=c.policy_id AND p.tenant_key=c.tenant_key AND p.is_deleted=0
            WHERE c.tenant_key=#{tenant}
            """;
    String ADJUSTMENTS = " FROM policy_time_change" + POLICY_SCOPE;
    String CLOSURES = " FROM policy_execution_closure" + POLICY_SCOPE;
    String ROUND = " AND c.policy_id=#{policyId} AND c.policy_version=#{version}";
    String DETAIL =
            """
            SELECT c.id,c.after_record_version,c.direction,c.previous_end,c.requested_end,c.actual_end,c.effective_at,
                   c.changed_at,c.actor_name,c.reason,c.source_policy_id,c.attachment_json
            """;

    // 原单详情只读本轮展示字段，分段采用决定可能较大，留给执行查询按需读取。
    @Select(DETAIL + ADJUSTMENTS + ROUND + " ORDER BY c.after_record_version DESC")
    List<PolicyTimeChange> history(String tenant, long policyId, int version);

    @Select(DETAIL + CLOSURES + ROUND)
    PolicyTimeChange closureForRound(String tenant, long policyId, int version);

    @Select("SELECT c.*" + ADJUSTMENTS + " AND c.policy_id=#{policyId} AND c.id=#{id}")
    PolicyTimeChange byId(String tenant, long policyId, long id);

    @Select("SELECT c.*" + CLOSURES + " AND c.policy_id=#{policyId} AND c.id=#{id}")
    PolicyTimeChange closureById(String tenant, long policyId, long id);

    @Select("SELECT EXISTS(SELECT 1" + CLOSURES + ROUND + ")")
    boolean closed(String tenant, long policyId, int version);

    String REQUEST_FIELDS =
            "c.policy_id,c.policy_version,c.after_record_version,c.direction,c.request_hash";
    String REQUEST = " AND c.actor_id=#{actorId} AND c.request_key=#{requestKey}";

    // 改期、撤销和管理员修改共用人员锁和请求键。普通改期的一批可包含多张原单。
    @Select(
            "SELECT c.id AS batch_order,"
                    + REQUEST_FIELDS
                    + ADJUSTMENTS
                    + REQUEST
                    + " UNION ALL SELECT NULL AS batch_order,"
                    + REQUEST_FIELDS
                    + CLOSURES
                    + REQUEST
                    + " UNION ALL SELECT NULL AS batch_order,c.policy_id,c.policy_version,c.after_record_version,'AMEND' AS direction,c.request_hash "
                    + "FROM policy_amendment"
                    + POLICY_SCOPE
                    + REQUEST
                    + " ORDER BY batch_order")
    List<PolicyTimeChange> byRequest(String tenant, long actorId, String requestKey);

    String REPLAY_FIELDS =
            "SELECT c.id,c.policy_id,c.audit_log_id,c.after_record_version,c.direction,c.effective_at,c.actual_end,c.changed_at,c.consent_json,0 AS preceding_extension_id";
    String REPLAY_SCOPE =
            """
             AND c.changed_at &lt;= #{asOf} AND c.policy_id IN
            <foreach collection="policyIds" item="id" open="(" close=")" separator=",">#{id}</foreach>
            """;

    // 原单内先按主表并发版本重建实际时段。各单延期之间同秒的选单顺序仍使用普通改期表自己的流水号。
    @Select(
            "<script>"
                    + REPLAY_FIELDS
                    + ADJUSTMENTS
                    + REPLAY_SCOPE
                    + " UNION ALL "
                    + REPLAY_FIELDS
                    + CLOSURES
                    + REPLAY_SCOPE
                    + " UNION ALL SELECT c.id,c.policy_id,a.id AS audit_log_id,c.after_record_version,'AMEND' AS direction,"
                    + "c.period_start AS effective_at,c.period_end AS actual_end,c.changed_at,c.consent_json,c.preceding_extension_id "
                    + "FROM policy_amendment c JOIN policy_apply p ON p.id=c.policy_id AND p.tenant_key=c.tenant_key AND p.is_deleted=0 "
                    + "JOIN policy_audit_log a ON a.policy_id=c.policy_id AND a.tenant_key=c.tenant_key AND a.version=c.policy_version "
                    + "WHERE c.tenant_key=#{tenant} AND c.consent_json IS NOT NULL "
                    + REPLAY_SCOPE
                    + " ORDER BY policy_id,after_record_version</script>")
    List<PolicyTimeChange> through(String tenant, LocalDateTime asOf, List<Long> policyIds);

    @Select(
            "SELECT "
                    + PolicyApplyMapper.COLUMNS
                    + """
            FROM policy_apply WHERE id=#{policyId} AND tenant_key=#{tenant}
            AND is_deleted=0 AND status='APPROVED' FOR UPDATE
            """)
    PolicyApply original(String tenant, long policyId);

    @Update(
            """
            UPDATE policy_apply SET end_time=#{actualEnd},record_version=record_version+1,updated_at=#{changedAt}
            WHERE id=#{policyId} AND tenant_key=#{tenant} AND is_deleted=0 AND status='APPROVED'
              AND record_version=#{recordVersion} AND end_time=#{previousEnd}
            """)
    int updateEnd(
            String tenant,
            long policyId,
            int recordVersion,
            LocalDateTime previousEnd,
            LocalDateTime actualEnd,
            LocalDateTime changedAt);

    String INSERT_VALUES =
            """
              (policy_id,tenant_key,policy_version,audit_log_id,after_record_version,direction,
               previous_end,requested_end,actual_end,effective_at,changed_at,reason,actor_id,actor_name,
               attachment_json,consent_json,request_key,request_hash,source_policy_id,source_version)
            VALUES (#{policyId},#{tenantKey},#{policyVersion},#{auditLogId},#{afterRecordVersion},#{direction},
                    #{previousEnd},#{requestedEnd},#{actualEnd},#{effectiveAt},#{changedAt},#{reason},#{actorId},
                    #{actorName},#{attachmentJson},#{consentJson},#{requestKey},#{requestHash},#{sourcePolicyId},#{sourceVersion})
            """;

    @Insert("INSERT INTO policy_time_change " + INSERT_VALUES)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertAdjustment(PolicyTimeChange row);

    @Insert("INSERT INTO policy_execution_closure " + INSERT_VALUES)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertClosure(PolicyTimeChange row);
}
