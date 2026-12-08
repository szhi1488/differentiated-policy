package com.company.policy.mapper;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface PolicyAmendmentMapper {
    // a 由调用方限定为已获准查阅的轮次。审核原文的查询始终读 a.snapshot_data。
    String SNAPSHOT_ROUND =
            "COALESCE((SELECT m.snapshot_data FROM policy_amendment m WHERE m.policy_id=a.policy_id "
                    + "AND m.policy_version=a.version AND m.tenant_key=a.tenant_key ";
    String LATEST_IN_ROUND = "ORDER BY m.after_record_version DESC LIMIT 1),a.snapshot_data)";
    String EXECUTION_SNAPSHOT = SNAPSHOT_ROUND + LATEST_IN_ROUND;
    String EXECUTION_SNAPSHOT_AT =
            SNAPSHOT_ROUND
                    + "<if test='asOf != null'>AND m.changed_at &lt;= #{asOf} </if>"
                    + LATEST_IN_ROUND;
    String FOR_ROUND =
            " FROM policy_amendment m JOIN policy_apply p ON p.id=m.policy_id AND p.tenant_key=m.tenant_key AND p.is_deleted=0 "
                    + " WHERE m.tenant_key=#{tenant} AND m.policy_id=#{id} AND m.policy_version=#{version}";

    record Write(
            long policyId,
            String tenantKey,
            int policyVersion,
            int afterRecordVersion,
            long actorId,
            String actorName,
            LocalDateTime changedAt,
            String requestKey,
            String requestHash,
            long precedingExtensionId,
            String snapshotData,
            String changesJson,
            LocalDateTime periodStart,
            LocalDateTime periodEnd,
            String segmentsJson,
            String consentJson) {}

    record Entry(
            long id,
            String actorName,
            LocalDateTime changedAt,
            String changesJson,
            String segmentsJson) {}

    record Period(LocalDateTime periodStart, LocalDateTime periodEnd, int afterRecordVersion) {}

    record Version(long id, int recordVersion) {}

    @Insert(
            """
            INSERT INTO policy_amendment(policy_id,tenant_key,policy_version,after_record_version,
              actor_id,actor_name,changed_at,request_key,request_hash,preceding_extension_id,snapshot_data,changes_json,period_start,period_end,segments_json,consent_json)
            VALUES(#{policyId},#{tenantKey},#{policyVersion},#{afterRecordVersion},#{actorId},#{actorName},
              #{changedAt},#{requestKey},#{requestHash},#{precedingExtensionId},#{snapshotData},#{changesJson},#{periodStart},#{periodEnd},#{segmentsJson},#{consentJson})
            """)
    int insert(Write write);

    @Select(
            "SELECT COALESCE(MAX(id),0) FROM policy_time_change WHERE tenant_key=#{tenant} AND changed_at=#{at} AND direction='EXTEND'")
    long precedingExtension(String tenant, LocalDateTime at);

    @Update(
            """
            UPDATE policy_apply SET start_time=#{start},end_time=#{end},goods_form_json=#{goods},
              record_version=record_version+1,updated_at=#{at}
            WHERE id=#{id} AND tenant_key=#{tenant} AND is_deleted=0 AND status='APPROVED'
              AND current_version=#{round} AND record_version=#{version}
            """)
    int overwrite(
            String tenant,
            long id,
            int round,
            int version,
            LocalDateTime start,
            LocalDateTime end,
            String goods,
            LocalDateTime at);

    @Select(
            "SELECT m.period_start,m.period_end,m.after_record_version"
                    + FOR_ROUND
                    + " AND m.period_start IS NOT NULL ORDER BY m.after_record_version DESC LIMIT 1")
    Period lastPeriod(String tenant, long id, int version);

    @Select(
            "SELECT m.id,m.actor_name,m.changed_at,m.changes_json,m.segments_json"
                    + FOR_ROUND
                    + " ORDER BY m.after_record_version DESC LIMIT #{size} OFFSET #{offset}")
    List<Entry> entries(String tenant, long id, int version, int size, long offset);

    @Select("SELECT COUNT(*)" + FOR_ROUND)
    long count(String tenant, long id, int version);

    @Select("SELECT m.snapshot_data" + FOR_ROUND + " ORDER BY m.after_record_version DESC LIMIT 1")
    String latestSnapshot(String tenant, long id, int version);

    @Select(
            "<script>SELECT id,record_version FROM policy_apply WHERE tenant_key=#{tenant} AND is_deleted=0 AND status='APPROVED' AND id IN "
                    + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach> ORDER BY id</script>")
    List<Version> versions(String tenant, List<Long> ids);
}
