package com.company.policy.mapper;

import com.company.policy.support.policy.FinancePolicyRow;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 在 ERP 的业务事务中冻结原名、读取实际相交的获批轮次，并替换这些单号的财经明细。 */
@Mapper
public interface FinancePolicyMapper {
    String DETAIL_COLUMNS =
            "政策编号,政策名,商品名称,品牌,系列,型号,适用范围,开始时间,截止时间,渠道,平台,核销类型,补贴方式,固定金额元,"
                    + "补贴比例,计算基数,补贴上限元,适用国补,适用地补,适用自补,是否预估,平台申报数量,是否为内容场";

    record GoodsName(long id, String policyName) {}

    record Approved(long policyId, long auditId, String namesJson) {}

    @Select(
            """
            <script>SELECT id,policy_name FROM goods WHERE id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            ORDER BY id FOR UPDATE</script>
            """)
    List<GoodsName> lockNames(List<Long> ids);

    @Select(
            """
SELECT r.route_json FROM policy_review_round r
JOIN policy_apply p ON p.id=r.policy_id AND p.tenant_key=r.tenant_key AND p.current_version=r.version
WHERE r.tenant_key=#{tenant} AND r.policy_id=#{id} AND r.version=#{version}
  AND r.stage='FINISHED' AND p.status='APPROVED' AND p.is_deleted=0
""")
    String approvalEvidence(String tenant, long id, int version);

    @Update(
            """
UPDATE policy_review_round SET route_json=#{evidence}
WHERE tenant_key=#{tenant} AND policy_id=#{id} AND version=#{version} AND stage='FINISHED'
""")
    int freezeNames(String tenant, long id, int version, String evidence);

    @Select(
            """
<script>SELECT DISTINCT p.id
FROM policy_apply original
JOIN policy_goods_detail source ON source.policy_id=original.id AND source.version=original.current_version
JOIN policy_goods_detail d ON d.spu_id=source.spu_id AND d.ram=source.ram AND d.rom=source.rom
    AND d.platform_code=source.platform_code AND d.goods_id=source.goods_id
JOIN policy_apply p ON p.id=d.policy_id AND p.current_version=d.version
    AND p.tenant_key=original.tenant_key AND p.channel_type=original.channel_type
WHERE original.tenant_key=#{tenant} AND original.is_deleted=0 AND original.status='APPROVED'
  AND p.is_deleted=0 AND p.status='APPROVED' AND original.id IN
<foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
ORDER BY p.id</script>
""")
    List<Long> sharingGoods(String tenant, List<Long> ids);

    @Select(
            """
<script>SELECT p.id AS policy_id,a.id AS audit_id,
       JSON_EXTRACT(r.route_json,'$.financePolicyNames') AS names_json
FROM policy_apply p JOIN policy_audit_log a ON a.policy_id=p.id AND a.tenant_key=p.tenant_key
  AND a.version=p.current_version AND a.audit_status='APPROVED'
LEFT JOIN policy_review_round r ON r.policy_id=p.id AND r.tenant_key=p.tenant_key AND r.version=a.version
WHERE p.tenant_key=#{tenant} AND p.is_deleted=0 AND p.status='APPROVED' AND p.id IN
<foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
ORDER BY p.id</script>
""")
    List<Approved> approved(String tenant, List<Long> ids);

    // 撤销或终止仍保留获批记录，因而重启后能找回明细已变成零行的单号。
    @Select(
            """
            SELECT id FROM policy_apply WHERE tenant_key=#{tenant} AND is_deleted=0
              AND status='APPROVED' AND id>#{afterId} ORDER BY id LIMIT #{limit}
            """)
    List<Long> approvedIdsAfter(String tenant, long afterId, int limit);

    @Select(
            """
            <script>SELECT id FROM policy_apply WHERE tenant_key=#{tenant} AND is_deleted=0
              AND status='APPROVED' AND id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            ORDER BY id</script>
            """)
    List<Long> approvedIdsIn(String tenant, List<Long> ids);

    String SOURCE_TABLE = "policy_subsidy_detail";
    String SELECT_DETAILS_FROM = "<script>SELECT " + DETAIL_COLUMNS + " FROM ";
    String BY_CODES =
            " WHERE 政策编号 IN "
                    + """
        <foreach collection="codes" item="code" open="(" separator="," close=")">#{code}</foreach></script>
        """;
    String DETAIL_VALUES =
            " ("
                    + DETAIL_COLUMNS
                    + ") "
                    + """
VALUES <foreach collection="rows" item="r" separator=",">
(#{r.policyCode},#{r.policyName},#{r.goodsName},#{r.brandName},#{r.seriesName},#{r.modelName},
 #{r.scope},#{r.startAt},#{r.endAt},#{r.channel},#{r.platformName},
 #{r.verificationType,jdbcType=VARCHAR},#{r.subsidyMethod,jdbcType=VARCHAR},#{r.fixedAmount,jdbcType=DECIMAL},
 #{r.subsidyRate,jdbcType=DECIMAL},#{r.calculationBase,jdbcType=VARCHAR},#{r.maxSubsidyAmount,jdbcType=DECIMAL},
 #{r.nationalSubsidy,jdbcType=TINYINT},
 #{r.localSubsidy,jdbcType=TINYINT},#{r.selfSubsidy,jdbcType=TINYINT},#{r.estimated,jdbcType=TINYINT},
 #{r.declaredQuantity,jdbcType=INTEGER},#{r.contentScene,jdbcType=TINYINT})
</foreach></script>
""";

    @Select(SELECT_DETAILS_FROM + SOURCE_TABLE + BY_CODES)
    List<FinancePolicyRow> details(List<String> codes);

    @Delete("<script>DELETE FROM " + SOURCE_TABLE + BY_CODES)
    int deleteDetails(List<String> codes);

    @Insert("<script>INSERT INTO " + SOURCE_TABLE + DETAIL_VALUES)
    int insertDetails(List<FinancePolicyRow> rows);

    /** 仅注册到接收库的会话。两端共用 23 列的顺序和类型绑定。 */
    interface Receiver {
        String SCHEMA = "ods";
        String TABLE = "ods_erp_differential_policy_subsidy_detail";
        String QUALIFIED_TABLE = SCHEMA + "." + TABLE;

        @Select(SELECT_DETAILS_FROM + QUALIFIED_TABLE + BY_CODES)
        List<FinancePolicyRow> details(List<String> codes);

        @Delete("<script>DELETE FROM " + QUALIFIED_TABLE + BY_CODES)
        int deleteDetails(List<String> codes);

        @Insert("<script>INSERT INTO " + QUALIFIED_TABLE + DETAIL_VALUES)
        int insertDetails(List<FinancePolicyRow> rows);
    }
}
