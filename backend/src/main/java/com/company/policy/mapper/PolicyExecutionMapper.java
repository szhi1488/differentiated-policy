package com.company.policy.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

/** 当前企业的已批政策办理分工和原单执行状态。 */
@Mapper
public interface PolicyExecutionMapper {
    String CLOSURE_DIRECTION =
            "(SELECT terminal.direction FROM policy_execution_closure terminal WHERE terminal.tenant_key=p.tenant_key "
                    + "AND terminal.policy_id=p.id AND terminal.policy_version=";
    String TERMINAL_DIRECTION = CLOSURE_DIRECTION + "p.current_version)";
    String ROUND_TERMINAL_DIRECTION = CLOSURE_DIRECTION + "a.version)";

    String MANAGED_APPROVAL =
            "(a.audit_status='APPROVED' AND "
                    + RoleAccessMapper.ACTIVE_ROLE
                    + "'PURCHASE') AND EXISTS (SELECT 1 FROM policy_review_brand_owner owner "
                    + "WHERE owner.tenant_key=a.tenant_key AND owner.brand_id=a.brand_id AND owner.purchase_user_id=u.id))";

    String EFFECTIVE_START = "CASE WHEN a.audit_status='APPROVED' THEN p.start_time END";
    String STATE_COLUMNS =
            ROUND_TERMINAL_DIRECTION
                    + " AS execution_direction, "
                    + EFFECTIVE_START
                    + " AS execution_from ";

    @Select(
            "SELECT brand_id FROM policy_review_brand_owner WHERE tenant_key=#{tenant} AND purchase_user_id=#{id} ORDER BY brand_id")
    List<Long> assignedBrands(String tenant, long id);
}
