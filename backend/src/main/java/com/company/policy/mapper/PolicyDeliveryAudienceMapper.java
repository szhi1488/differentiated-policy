package com.company.policy.mapper;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface PolicyDeliveryAudienceMapper {
    record Recipient(long id, String openId) {}

    @Select(
            """
            <script>SELECT u.id, u.open_id FROM user_info u
            WHERE tenant_key=#{tenant} AND is_deleted=0 AND id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            <if test="permission!=null"> AND
            """
                    + RoleAccessMapper.PERMISSION_FOR_USER
                    + """
            </if>
            ORDER BY id</script>
            """)
    List<Recipient> recipients(String tenant, List<Long> ids, String permission);

    /** 私发前按本轮提交时冻结的人员 ID 核实其当前管理员资格。 */
    @Select(
            "SELECT u.id,u.open_id FROM user_info u WHERE u.tenant_key=#{tenant} AND u.id=#{id} AND u.is_deleted=0 AND "
                    + ReviewPermissions.LATE_RECIPIENT)
    Recipient lateRecipient(String tenant, long id);

    @Select(
            """
            SELECT m.display_name FROM policy_review_decision d JOIN policy_review_member m
              ON m.id=d.member_id AND m.tenant_key=d.tenant_key AND m.policy_id=d.policy_id AND m.version=d.version
            WHERE d.tenant_key=#{tenant} AND d.policy_id=#{policyId} AND d.version=#{version}
              AND d.group_code=#{group} AND m.user_id=#{actor}
            """)
    String signer(String tenant, long policyId, int version, String group, long actor);

    record ApprovedRound(
            String snapshotData,
            String productReviewer,
            String routeJson,
            String purchaseReviewer,
            LocalDateTime currentEnd) {}

    String APPROVED_SIGNERS =
            """
            , m.display_name AS product_reviewer, r.route_json,
                   buyer.display_name AS purchase_reviewer, p.end_time AS current_end
            FROM policy_audit_log a
            JOIN policy_apply p ON p.id=a.policy_id AND p.tenant_key=a.tenant_key AND p.is_deleted=0
            LEFT JOIN policy_review_round r ON r.tenant_key=a.tenant_key AND r.policy_id=a.policy_id AND r.version=a.version
            LEFT JOIN policy_review_decision d ON d.policy_id=a.policy_id AND d.version=a.version
              AND d.tenant_key=a.tenant_key AND d.group_code='PRODUCT' AND d.decision='APPROVE'
            LEFT JOIN policy_review_member m ON m.id=d.member_id AND m.policy_id=d.policy_id
              AND m.tenant_key=d.tenant_key AND m.version=d.version AND m.group_code=d.group_code
            LEFT JOIN policy_review_decision pd ON pd.policy_id=a.policy_id AND pd.version=a.version
              AND pd.tenant_key=a.tenant_key AND pd.group_code='PURCHASE' AND pd.decision='APPROVE'
            LEFT JOIN policy_review_member buyer ON buyer.id=pd.member_id AND buyer.policy_id=pd.policy_id
              AND buyer.tenant_key=pd.tenant_key AND buyer.version=pd.version AND buyer.group_code=pd.group_code
            WHERE a.policy_id=#{policyId} AND a.tenant_key=#{tenant} AND a.version=#{version}
              AND a.audit_status='APPROVED'
            """;

    /** 审批和办理公告保留原获批轮次的签署条款。 */
    @Select("SELECT a.snapshot_data" + APPROVED_SIGNERS)
    ApprovedRound approvedRound(String tenant, long policyId, int version);

    /** 开始执行时展示当前金额，审核人的身份仍取签署时的实际决策。 */
    @Select(
            "SELECT "
                    + PolicyAmendmentMapper.EXECUTION_SNAPSHOT
                    + " AS snapshot_data"
                    + APPROVED_SIGNERS)
    ApprovedRound executionRound(String tenant, long policyId, int version);
}
