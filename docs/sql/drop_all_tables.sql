-- 差异化政策 ERP · 首次上线前重建开发库 · MySQL 8.0.16+
-- 范围：删除 schema.sql 定义的 34 张项目表及其全部数据，保留数据库本身。
-- DDL 会隐式提交，成功删除后无法用 ROLLBACK 恢复。需要保留的数据请先备份。
-- 仅用于已确认重建的 ERP 开发库。财经独立演示库也有同名明细表，请先核对连接和库名。
-- 首装请选择新空库直接执行 schema.sql。重建已有开发库时，在 Navicat 按下面三段分别执行。

-- 1. 核对目标（只读）。先单独运行本段，对照连接、库名及现有表确认重建范围。
SELECT @@hostname AS server_host, @@port AS server_port, DATABASE() AS target_database,
       VERSION() AS mysql_version, @@SESSION.foreign_key_checks AS foreign_key_checks;
SHOW FULL TABLES;

-- 2. 删除。确认目标库无误、需保留的数据已备份，并停止该库的应用写入和后台任务后执行。
-- 在本连接启用外键检查。若清单外的表引用项目表，先核对报错中的外键及引用方。
-- 表名按建表顺序倒排。现有 InnoDB 项目表在一条语句中删除，缺少的表自动跳过。
SET SESSION foreign_key_checks = 1;
DROP TABLE IF EXISTS
    `policy_subsidy_detail`,
    `policy_review_delivery`,
    `policy_review_reassignment`,
    `policy_review_decision`,
    `policy_review_member`,
    `policy_review_round`,
    `policy_review_series_owner`,
    `policy_review_brand_owner`,
    `policy_review_settings`,
    `policy_goods_detail`,
    `policy_amendment`,
    `policy_execution_closure`,
    `policy_time_change`,
    `policy_round_platform`,
    `policy_audit_log`,
    `policy_apply`,
    `catalog_operation_log`,
    `catalog_clean_job_item`,
    `source_goods_item`,
    `catalog_clean_job`,
    `goods_sync_stage_item`,
    `goods_sync_job`,
    `goods`,
    `color_dict`,
    `spu`,
    `series`,
    `brand`,
    `platform_delegation`,
    `user_platform_assignment`,
    `platform_team`,
    `sys_role_permission`,
    `sys_user_role`,
    `sys_role`,
    `user_info`;

-- 3. 核对结果（只读）。预期返回 0 行；如有返回，先按表名核查并处理删除错误。
-- 确需重建时，在核对后的同一目标库执行 schema.sql 一次。
SELECT table_name AS remaining_erp_table
FROM information_schema.tables
WHERE table_schema = DATABASE()
  AND table_name IN (
      'policy_subsidy_detail',
      'policy_review_delivery', 'policy_review_reassignment', 'policy_review_decision',
      'policy_review_member', 'policy_review_round', 'policy_review_series_owner',
      'policy_review_brand_owner', 'policy_review_settings', 'policy_goods_detail',
      'policy_amendment',
      'policy_execution_closure', 'policy_time_change', 'policy_round_platform', 'policy_audit_log', 'policy_apply',
      'catalog_operation_log', 'catalog_clean_job_item', 'source_goods_item',
      'catalog_clean_job', 'goods_sync_stage_item', 'goods_sync_job', 'goods', 'color_dict', 'spu', 'series', 'brand',
      'platform_delegation', 'user_platform_assignment', 'platform_team', 'sys_role_permission', 'sys_user_role',
      'sys_role', 'user_info'
  )
ORDER BY table_name;
