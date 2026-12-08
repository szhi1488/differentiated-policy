-- 清空阿里云 ods 库的 ERP 政策补贴明细接收表，保留表结构。
-- 在 Navicat 的 aly 连接中新建查询，使用对本表有 SELECT、DELETE 权限的账号。
-- 若需持续保持空表，先暂停已启用的 ERP 财经同步，并等正在进行的写入完成。

-- 1. 先单独执行此查询。若结果为 0，表已为空，可直接结束。
SELECT COUNT(*) AS `当前行数`
FROM `ods`.`ods_erp_differential_policy_subsidy_detail`;

-- 2. 需要清空时，在同一查询窗口执行以下事务。
START TRANSACTION;
DELETE FROM `ods`.`ods_erp_differential_policy_subsidy_detail`;
COMMIT;

-- 3. 提交后核对，预期剩余行数为 0。
SELECT COUNT(*) AS `剩余行数`
FROM `ods`.`ods_erp_differential_policy_subsidy_detail`;
