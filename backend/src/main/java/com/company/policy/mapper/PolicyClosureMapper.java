package com.company.policy.mapper;

import com.company.policy.entity.PolicyApply;
import com.company.policy.entity.PolicyAuditLog;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface PolicyClosureMapper {
    @Select(
            "SELECT "
                    + PolicyApplyMapper.COLUMNS
                    + " FROM policy_apply WHERE tenant_key=#{tenant} AND id=#{id} AND is_deleted=0 AND current_version>0")
    PolicyApply submitted(String tenant, long id);

    @Select(
            "SELECT a.id,a.policy_id,a.version,a.audit_time,"
                    + PolicyAmendmentMapper.EXECUTION_SNAPSHOT
                    + """
             AS snapshot_data FROM policy_audit_log a
            JOIN policy_apply p ON p.id=a.policy_id AND p.tenant_key=a.tenant_key AND p.current_version=a.version
            WHERE p.tenant_key=#{tenant} AND p.id=#{id} AND p.is_deleted=0 AND p.status='APPROVED'
              AND a.version=#{version} AND a.audit_status='APPROVED'
            """)
    PolicyAuditLog approvedRound(String tenant, long id, int version);
}
