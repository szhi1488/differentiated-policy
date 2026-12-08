# MySQL 数据字典与建表入口

## 业务场景与目标

目标 MySQL 由用户在 Navicat 操作。初始化 ERP 时，新建并选中 MySQL 8.0.16+ 空数据库，完整执行一次 [schema.sql](schema.sql)。

执行后刷新表列表，应有 34 张 InnoDB 空表，含财经明细表 `policy_subsidy_detail`、平台替班表 `platform_delegation`、普通改期表 `policy_time_change`、撤销终止表 `policy_execution_closure` 和已批政策修改表 `policy_amendment`。建表连接使用 `utf8mb4` 和北京时间 `+08:00`。[V1__create_policy_tables.sql](V1__create_policy_tables.sql) 是同一份建表定义。

两份空库基线任选一份。只需创建财经表时使用[财经明细单表脚本](add_finance_policy_detail.sql)。已建 20 列且仍为空表的 ERP 库，使用[品牌、系列、型号加列脚本](add_finance_product_dimensions.sql)。已有当前版审批及改期结构的开发库，可在 Navicat 单独执行[新增管理员修改记录及验证](add_policy_amendment.sql)。

若应用报 `Unknown column 't.terminal_version'`，先核对实际运行的后端版本和 `DB_URL`。现行后端从 `policy_execution_closure` 查询撤销与终止记录。切换库时将 `DB_URL` 指向按同版基线建好的空库，并重启后端。

### 其他数据库工具

| 目标库 | 文件与预期结果 |
| --- | --- |
| 已有平台分工的开发库增加限时替班 | 暂停分工与提报写入。先核对平台和账号外键、旧成员约束和人数，再创建空的替班记录表并扩展成员类别，最后核对原成员计数、唯一席位、并发与执行计划。[平台限时替班增量脚本](add_platform_delegation.sql) |
| 已有开发库核对内容场和零售「无」场景 | 在 Navicat 查看 `SHOW CREATE TABLE policy_apply`。应有可空列 `is_content_scene` 和约束 `ck_apply_content_scene`，`ck_apply_scene_types` 应允许零售保存空数组 `[]`。[现行建表定义](schema.sql) |
| 已有开发库核对云联通 | 在 Navicat 分别查看 `platform_team` 和 `policy_goods_detail` 的建表定义。`ck_platform_team_channel` 只在零售允许 `YUN_UNICOM`，`ck_policy_goods_platform` 也须包含该编码。当前仓库仅提供上述零售变更的空库基线。 |
| 财经 BI 的独立演示库 | 在单独的空演示库执行 [finance_policy_init.sql](finance_policy_init.sql) 第 1、2 节，以 5 个配置和 11 个真实商品名生成 52 行逐单样例、9,940 行条款组合。第 3 至 5 节按品牌、系列、型号、时点及 37 笔示例业务核对叠加、场景与逐单封顶后的金额。第 6 节提供 ERP 真实明细只读查询。[只读分类演示查询](finance_policy_scenarios.sql)含同名不同型号的订单对照。 |
| 已按旧脚本建库且仍有 `spu.edition` | 在 Navicat 的目标 ERP 库暂停写入，在同一窗口执行 [remove_spu_edition.sql](remove_spu_edition.sql) 全文。已有普通机型可直接保留。旧版本列全空、同品牌完整机型名无重复时，脚本删列并改唯一键。最后一行显示实际结果、仍含旧版本值的机型数及重名组数。成功时列存在标记为 0，唯一键为 `brand_id,name`。 |
| 已建 ERP 库缺少导入暂存表 | 在 Navicat 分段执行 [add_goods_sync_stage_item.sql](add_goods_sync_stage_item.sql)。先检查当前库、任务状态及表是否存在，再新建一张空的暂存表。该脚本含结构、索引与整批取消验收步骤。 |
| 已有 29 表且缺补提通知收件人字段 | [add_policy_late_recipient.sql](add_policy_late_recipient.sql) 给 `policy_review_settings` 增加可空的 `late_recipient_user_id` 及同企业外键。先核对列和约束，空库基线已包含此变更。 |
| 已按旧基线建库，随单终止仍要求 `effective_at = changed_at` | 在 Navicat 暂停旧版终审，逐段核对已有关闭记录、替换并复查 `ck_closure_direction`。预检若列出旧记录，保留原行并停在预检。新版空库基线已包含该约束。[随单终止截止约束脚本](update_policy_closure_cutoff.sql) |
| 确认重建的上线前 ERP 开发库 | 在 Navicat 分段执行 [drop_all_tables.sql](drop_all_tables.sql)。核对所选 ERP 开发库、连接和现有表，停止写入并备份需保留的数据，再删除基线列出的 34 张表及其数据。最后的查询应返回 0 行。财经独立演示库有同名明细表，需要空库时另建验证库。 |

## 数据模型与接口定义

以下按业务动作定位表。完整列类型、可空性、生成列、唯一键及外键直接查[带字段注释的建表脚本](schema.sql)。

| 业务动作 | 表与关键关联 |
| --- | --- |
| 修改已批政策 | `policy_amendment` 关联原单、原获批轮次和同企业管理员。按 `after_record_version` 定位每次覆盖，`changes_json` 保存差异，`snapshot_data` 保存执行条款。改时间还保存核对时段、`segments_json` 逐段结果及 `consent_json` 采用依据。请求键防重，主表并发更新与修改记录同一事务提交。 |
| 登录及分配权限 | `user_info` 的 `(tenant_key, open_id)` 唯一，`auth_version` 记录授权变更。`sys_role` 定义岗位，`sys_user_role` 关联用户与岗位，`sys_role_permission` 关联岗位与权限编码。 |
| 分配渠道平台 | `platform_team` 的主键是 `(tenant_key, perspective, platform_code)`。`user_platform_assignment.member_kind` 取 `MEMBER`（共同成员）、`BACKUP`（备班候选）或 `SUBMITTER`（日常主办）。`submitter_slot` 和唯一键保证同组最多一名日常主办。 |
| 办理限时替班 | `platform_delegation` 关联平台、主办、备班和办理人，保存实际姓名及北京时间。`uk_delegation_open` 保证同组至多有一条尚未登记结束的记录。查当前权限还须核对起止秒和人员资格。自然失效时刻取计划截止的下一秒。提前结束记实际时刻、原因和办理人。 |
| 选标准商品 | `brand → series → spu → goods`，`goods.color_id → color_dict.id`。`spu(brand_id,name)` 唯一，`name` 保存完整机型，如「一加Ace5 至尊版」。来源政策名末尾带大写 `A` 时，入库机型带全角标记，如「Find X9s Pro（A）」。同一品牌内该机型归属一个系列。来源商品用原始字符串 `goods.sku_id`，手工商品该列可空。政策用 `goods.id` 标识选中的商品，明细外键同时核对机型、RAM、ROM 及品牌、系列。 |
| 导入与清洗 | `goods_sync_job` 存品牌、阶段、`last_max_id` 与租约。`source_goods_item.sku_id` 唯一，非空的 `goods_id` 也唯一。`catalog_operation_log` 存来源变更、建档日命中及导入操作。`catalog_clean_job` 存清洗范围，`catalog_clean_job_item(job_id, source_id)` 存确认时的 `source_version` 和本轮 `outcome`。 |
| 导入暂存 | `goods_sync_stage_item(job_id,page_no,row_no)` 按上游返回顺序保存本批已读取的白名单原文。索引 `(job_id,sku_id)` 支持跨页、跨阶段去重计数。整批成功时，更新正式来源、登记建档日、删除本批暂存和标记任务成功在同一事务提交。取消只丢弃该任务的暂存。 |
| 草稿、提交、审核 | `policy_apply` 存当前表单、`status`、`record_version`、`current_version` 和 `end_time`。`policy_audit_log(policy_id, version)` 唯一，`snapshot_data` 冻结当轮。运营撤回时主表与当轮审核结果均记为 `WITHDRAWN`。撤回、驳回和通过分别留痕，已提交快照保持冻结。撤回人、姓名、时间及可选原因保存在 `withdrawn_by, withdrawn_by_name, withdrawn_at, withdraw_reason`。 |
| 是否为内容场 | `policy_apply.is_content_scene` 保存本次编辑值，零售选「是」记 1，选「否」记 0。零售草稿可留空，百亿须为 SQL `NULL`。正式提交时将零售所选布尔值写入当轮 `snapshot_data.form.contentScene`。 |
| 涉及场景 | 零售选「无」或清空国补、地补、自补时，`policy_apply.scene_types` 保存 JSON 空数组 `[]`，当轮快照的 `form.sceneTypes` 同样为 `[]`。百亿及零售尚未填写的草稿可用 SQL `NULL`。 |
| 已选平台和商品 | `policy_round_platform` 冻结该轮渠道平台。`policy_goods_detail` 以 `(policy_id, version, platform_code, goods_id)` 去重，关联同轮平台和实际商品配置。数量和补贴从对应轮次快照读。 |
| 延期或普通缩短 | `policy_time_change.direction` 取 `EXTEND / SHORTEN`。每笔按原单及 `after_record_version` 唯一留痕，保存改前、申请和实际截止、业务生效时点、实际办理时点、原因、证明及分段采用决定。随单延期获批时，新增时段从 `previous_end` 的下一秒接续，记入 `effective_at`。`changed_at` 记录真实终审时刻。 |
| 撤销或终止已批政策 | `policy_execution_closure.direction` 取 `CANCEL / TERMINATE`。`(policy_id, policy_version)` 唯一，每个获批轮次至多关闭一次。原单审批结果保持 `APPROVED`，原单的当前截止和版本与关闭记录同事务更新。两类记录均要求 `actual_end = requested_end`，停止采用首秒 `effective_at` 为该截止的下一秒。`changed_at` 记录真实办理时间。 |
| 区分整轮撤销与随单终止 | 独立撤销写 `CANCEL`，`effective_at` 为本轮实际起效首秒，可在自然到期后办理。随单缩到实际起点前一秒时，起效前办理写 `CANCEL`，到达或跨过起点后办理写 `TERMINATE`，两者都自原起点停止采用。原单已起效且拟截止不晚于终审时刻时，随单写 `TERMINATE`。终审可在拟截止或改前截止的当秒办理，超过改前截止即失去缩期资格。 |
| 预设负责人 | `policy_review_settings` 存企业的 `version`、`late_recipient_user_id`。`policy_review_brand_owner` 存品牌终审采购，`policy_review_series_owner` 存系列初审产品运营。 |
| 核对一轮实际由谁签 | `policy_review_round` 冻结 `settings_version`、`route_json` 并维护 `stage`。`policy_review_member` 按轮次与 `group_code` 记录指派，`policy_review_decision` 以 `(policy_id, version, group_code)` 保证每节点至多一个决定。`policy_review_reassignment` 是基线保留表，现行流程不读写。 |
| 查飞书回执 | `policy_review_delivery` 保存 `event_key`、`action_type`、`recipient_key`、`delivery_status`、`attempts`、`receipt_id`。审核投递按企业、轮次、事件、动作和收件方防重，独立提醒按 `(tenant_key, notice_key)` 防重。 |

两张执行流水各自生成 `id`。单条查询和附件引用以所属表、政策及流水 ID 定位。两表都保存原获批轮次 `policy_version`、审核记录 `audit_log_id`、办理人及当时姓名、原因、附件和采用决定。独立办理保存 `request_key, request_hash`，随单终审保存 `source_policy_id, source_version`，可据此回到发起单的提交快照。普通改期、独立关闭和随单终审先锁同一原单，再校验当前 `record_version`、原截止和本轮执行状态，成功后增加一个版本。两表联合回放按原单和办理后版本还原事实。

### 在 ERP 核对财经 BI 明细的来源

采购终审通过时，系统将当轮实际采用的商品、平台和补贴时段写入 ERP 自有业务库的 `policy_subsidy_detail`。该表与政策主表共用 `DB_URL` 和审批事务。草稿、提交、产品初审、驳回与撤回均保留当时的财经结果。独立或随单改期、修改已批条款、终止或整轮撤销会在办理事务内重算受影响单号，包括恢复可以重新采用的原单。写入失败时，原业务记录与财经结果一起回滚。

| BI 要核对的内容 | ERP 可查的依据 |
| --- | --- |
| 政策编号、商品名称、补贴方式与数值 | 从本企业的政策申请定位获批轮次。该轮 `policy_audit_log.snapshot_data` 的 `policyCode` 是对外编号，`goods[].goodsName` 是当轮完整商品名。按商品卡的 `targets` 找商品，按 `platformAssignments[].platformCode` 找平台，再用 `planKey` 对上本卡的 `subsidyPlans[].key`。固定方案核对每台金额，比例方案核对申报比例、计算基数和每台补贴上限。 |
| 品牌、系列、型号 | 第 4 至 6 列按商品 ID 分别取获批快照 `goods[].brandName`、`goods[].seriesName`、`goods[].modelName`。三列均必填。配置通用行的商品名称留空，品牌、系列、型号仍完整填写。指定商品和通用排除使用各自商品的三项名称。目录改名后改期、修改补贴或恢复原单时，仍按该轮快照写入。 |
| 渠道与平台 | 第 10 列「渠道」取获批轮次的 `form.perspective`，`RETAIL` 写「零售补贴」，`BILLION` 写「百亿补贴」。第 11 列「平台」取该条款实际采用的平台中文名，如「快手」或「拼多多」。 |
| 已改政策的执行金额 | 核对签署金额读 `policy_audit_log.snapshot_data`。核对执行金额时，在同一企业、原单和获批轮次中，取查询时 `after_record_version` 最大的 `policy_amendment.snapshot_data`。该轮没有修改记录时取获批快照。 |
| 比例补贴的试算与封顶 | 「补贴比例」取 `ratio` 的申报百分数。第 16 列「计算基数」由 `priceBase` 确定，第 17 列「补贴上限元」取有效方案的 `maxSubsidyAmount`（`DECIMAL(10,2)`）。每张比例政策按单台基数金额乘以申报百分比，四舍五入到分后与该单上限取较小值。基数 2,000 元、比例 10%、上限 150 元时，每台补 150 元。上限为 0 时每台补 0 元，仍计入适用单数。固定金额行和通用排除行的上限均为 SQL `NULL`。 |
| 场景与订单匹配 | 零售计费行选「无」时，三项适用标志均为 0，仅匹配没有国补、地补、自补的订单。选有具体场景时按订单的对应场景匹配。百亿和通用排除行的三项标志均为 SQL `NULL`。 |
| 是否为内容场 | 第 23 列取该政策获批轮次 `policy_audit_log.snapshot_data` 的 `form.contentScene`。零售选「是」写 1，选「否」写 0，各平台、商品和时段沿用该值，通用排除行也随原单。百亿各行留 SQL `NULL`。财务可按该列查看和筛选已匹配的政策。 |
| 政策名（型号配置分类） | 采购终审时按商品 ID 取得 `goods.policy_name`，将「商品 ID → 政策名原文」存入本轮 `policy_review_round.route_json.financePolicyNames`。后续重算沿用原轮次的名字。商品缺少政策名时终审返回 `409 POLICY_FINANCE_NAME_MISSING`，管理员可在标准商品编辑页补齐后由采购重试。 |
| 配置通用、指定商品、实际时段和叠加 | `form.goodsForm.cards[].cardType` 对应 `COMMON` 或 `SPECIFIED`。`policy_goods_detail` 可核对该轮平台和实际商品 ID。两个渠道都按实际平台和商品 ID 逐段回放。按[机型补贴查询的回放规则](../architecture/policy.md#保存改期与回放)结合相关获批轮次的逐段选单、`policy_time_change` 普通改期和 `policy_execution_closure` 撤销终止记录，核实当时实际采用的每张政策。 |
| 核销类型 | 零售每行取本行政策获批快照的 `form.verifyType`，`SALES` 对应销售，`ACTIVATION` 对应激活。「通用排除」沿用被排除原单的值。百亿各行的核销类型均存 SQL `NULL`。 |
| 通用排除 | 先证明原通用条款覆盖该商品及平台，再核对同一时段该编号对其他商品仍通用、对该商品实际未采用。一张指定商品政策的存在本身不足以证明排除。 |

第 33 笔云联通订单的涉及场景为「无」，命中内容场政策 `ZC-810787`。同款同刻的第 34 笔国补订单没有命中。第 36 笔的涉及场景也是「无」，在另一时点命中非内容场政策 `ZC-810786`。[订单匹配示例（第 5 节）](finance_policy_init.sql)

联通百亿样例中，`ZC-000320` 是配置通用行。10 至 12 日流光白只选指定单 `ZC-000321`，所以该段仅给流光白登记 `ZC-000320` 的通用排除。极夜黑继续采用 `ZC-000320`。13 日开始流光白恢复通用，极夜黑在 13 至 15 日同时采用 `ZC-000320` 和指定单 `ZC-000322`。[订单匹配示例（第 5 节）](finance_policy_init.sql)

同一台商品叠加多张政策时，「单台试算合计元」加总各张比例政策按自身上限封顶后的单台金额与固定补贴。「采用政策编号」列出该笔业务实际命中的单号。[逐笔试算（第 2 节）](finance_policy_scenarios.sql)

在 ERP 库用下面的只读查询查看单个获批轮次。例中的申请 ID `6` 对应 `ZC-000006`，把企业、申请 ID、轮次换成有权核对的实际值。匹配时返回一行。影响这一时段的选单也可能保存在其他获批申请中。

```sql
SELECT a.snapshot_data ->> '$.policyCode' AS 政策编号, a.version AS 获批轮次, a.audit_time AS 审核时间,
       a.snapshot_data -> '$.form.contentScene' AS 当轮是否为内容场, a.snapshot_data -> '$.form.sceneTypes' AS 当轮涉及场景,
       a.snapshot_data -> '$.goods' AS 当轮商品, r.route_json -> '$.financePolicyNames' AS 终审商品政策名,
       a.snapshot_data -> '$.form.goodsForm.cards' AS 当轮商品卡及补贴,
       JSON_EXTRACT(COALESCE(m.snapshot_data, a.snapshot_data), '$.form.goodsForm.cards') AS 当前执行商品卡及补贴,
       a.snapshot_data -> '$.consent.decisions' AS 本轮逐段选单
FROM policy_apply p
JOIN policy_audit_log a ON a.policy_id = p.id AND a.tenant_key = p.tenant_key
JOIN policy_review_round r ON r.policy_id = a.policy_id AND r.version = a.version AND r.tenant_key = a.tenant_key
LEFT JOIN policy_amendment m ON m.id = (
  SELECT latest.id FROM policy_amendment latest
  WHERE latest.policy_id = a.policy_id AND latest.policy_version = a.version AND latest.tenant_key = a.tenant_key
  ORDER BY latest.after_record_version DESC LIMIT 1
)
WHERE p.tenant_key = '替换为已授权企业标识' AND p.id = 6 AND p.is_deleted = 0
  AND a.version = 1 AND a.audit_status = 'APPROVED';
```

### 财经明细安装与验收

1. 首次整库安装在 Navicat 选中新建的 ERP 空库，执行 [schema.sql](schema.sql)。已有 ERP 库时，在后端 `DB_URL` 对应的业务库核对表名和列数。缺少 `policy_subsidy_detail` 的库执行[单表建表脚本](add_finance_policy_detail.sql)。已有 20 列且 0 行的同名表执行[空表加列脚本](add_finance_product_dimensions.sql)。两条路径均从后续采购终审开始积累明细。
   在 Navicat 的最后一个结果表格查看「字段核对结果」。显示「三列名称及位置正确」时，总列数应为 23，第 3 至 6 列依次为「商品名称、品牌、系列、型号」。显示「尚未加列，表中已有明细」时，当前表不适用空表加列脚本。脚本末尾的查询也可在新窗口单独运行。
2. 在同一连接执行下方只读 SQL。首次整库安装预期有 34 张 InnoDB 业务表。财经表应有 23 列，首笔获批前 0 行。「商品名称、品牌、系列、型号」占第 3 至 6 列，「计算基数、补贴上限元」占第 16 至 17 列。`SHOW CREATE TABLE` 应包含带品牌、系列、型号的唯一键 `uq_policy_scope`、查询索引 `ix_bi_lookup` 和五项 `CHECK`。

```sql
SELECT DATABASE() AS 当前库, COUNT(*) AS InnoDB表数
FROM information_schema.tables
WHERE table_schema = DATABASE() AND table_type = 'BASE TABLE' AND engine = 'InnoDB';
SHOW FULL COLUMNS FROM policy_subsidy_detail;
SHOW CREATE TABLE policy_subsidy_detail;
SELECT COUNT(*) AS 财经明细行数 FROM policy_subsidy_detail;
```

3. 在验收库提报一张无交叉、范围明确的政策。提交或产品初审后按单号查询为 0 行，采购终审通过后应出现实际采用的条款。按单号取明细，用获批轮次的商品 ID 核对品牌、系列、型号、数量和补贴。用同一待审轮次同时提交两次终审，核对最终只有一个采购决定、一组财经明细。另用缺少财经政策名的商品提报，终审应返回冲突，原轮次仍待采购审核，该单明细仍为 0 行。[按单号读取正式明细（第 6 节）](finance_policy_init.sql)
4. 对已批单办理一次改期，按原单号核对新的截止秒。另将一张已批比例政策的上限从 150 元修订为 0 元，核对适用行的「补贴上限元」为 0、该单每台试算为 0 元，原签署快照仍为 150 元。其他单在局部时段替换原通用单时，核对被替换商品的「通用排除」及其前后相邻秒。整轮撤销后，原单号应返回 0 行，其他单按实际恢复的时段重新出现。重复办理或持旧版本请求后，成功办理的结果仍可回查。
5. 在有代表性数据的验收库，将下方示例换成实际政策名、品牌、系列、型号、渠道、平台和北京时间。`EXPLAIN` 的 `possible_keys` 应列出 `ix_bi_lookup`。记录实际选用的 `key` 和估算的 `rows`，空表或小表的执行计划需结合有数据时的结果解释。

```sql
EXPLAIN SELECT 政策编号, 商品名称, 品牌, 系列, 型号, 适用范围
FROM policy_subsidy_detail
WHERE 政策名 = '一加Ace7 Pro 12+512' AND 渠道 = '零售补贴' AND 平台 = '快手'
  AND 品牌 = '一加手机' AND 系列 = '一加Ace系列' AND 型号 = '一加Ace7 Pro'
  AND '2026-12-13 12:00:00' BETWEEN 开始时间 AND 截止时间;
```

BI 按商品核对订单时，用 `policy_goods_detail` 限定该企业、获批轮次、平台和 ERP 商品 ID，再按冻结的品牌、系列、型号和政策名读取通用行，按同一分类及完整商品名读取指定行和排除行。后来新增的同配置商品须有自己的获批记录。同一分类在同一时段覆盖多个补贴标准时，系统按冻结商品全名分行写入各自条款。[实际商品匹配示例（第 6.2 节）](finance_policy_init.sql)

同一张申请只覆盖一个品牌下的一个系列，可以包含多个型号。即使政策名和完整商品名相同，不同型号的条款也分别写入。跨单查询时同样按品牌、系列、型号匹配。若同一单号和平台内这五项名称都相同，而两个商品 ID 在同一秒的采用结果或财务条款不同，ERP 会提示同名冲突并回滚此次办理。待审申请中写错的名称可在目录中修正后重新提交，确需沿用相同名称但条款不同的商品可以分单申报。

### 公司库政策明细单向同步

ERP 在本地 MySQL 提交政策和财经明细。启用上传后，后台从 ERP 的 `policy_subsidy_detail` 读取本企业的明细，写入阿里云公司库的 `ods_erp_differential_policy_subsidy_detail`。计算服务用只读账号查询这张接收表。表中保存每张政策实际采用的全部时段和 23 个业务字段，逐次改期、修订和审批记录在 ERP 查询。

**配置接收库。** 在 Navicat 选中公司 MySQL 8.0.16+ 的 `ods` 库，首次建表执行[阿里云接收表建表 SQL](create_ods_erp_differential_policy_subsidy_detail.sql)。若正式表已存在，使用 `SHOW CREATE TABLE ods.ods_erp_differential_policy_subsidy_detail` 对照该脚本核对 23 列、精度、索引和约束。ERP 服务器须能访问公司 MySQL 写入地址，使用可信证书校验接收端身份。

上传器先核对连接选中 `ods`，随后使用固定的 `ods.ods_erp_differential_policy_subsidy_detail` 执行明细查询、替换和回读。给 ERP 使用独立上传账号，仅对该表授予 `SELECT`、`INSERT`、`DELETE`。在 Navicat 用上传账号执行 `SHOW GRANTS FOR CURRENT_USER()` 核对授权范围，并检查已分配角色的权限。为本 ERP 分配独立的接收表或独占的政策编号范围。

在服务器的 `backend/.env.local.properties` 或部署环境中填写以下配置。保持 `DB_URL`、`DB_USERNAME`、`DB_PASSWORD` 指向原 ERP 库。凭证使用公司接收库的 MySQL 账号。[配置样例](../../backend/.env.example)

| 配置 | 填写内容 |
| --- | --- |
| `POLICY_FINANCE_SYNC_DB_URL` | 指向 `ods` 库的 JDBC 地址，含主机和端口，示例格式见配置样例。 |
| `POLICY_FINANCE_SYNC_DB_USERNAME`、`POLICY_FINANCE_SYNC_DB_PASSWORD` | 接收库账号、密码。 |
| `POLICY_FINANCE_SYNC_ENABLED` | 默认 `false`。接收范围和权限核对完成后设为 `true` 并重启后端。 |
| `POLICY_FINANCE_SYNC_POLL_MS` | 后台检查已提交变更的间隔，默认 3000 毫秒。实际到达时间还包括排队、网络和写入耗时。 |
| `POLICY_FINANCE_SYNC_RECONCILE_CRON` | 额外的全量对账时间，默认北京时间每天 03:15。对账按单号分页，只重写有差异的单号。 |

**同步范围和恢复。** 首次启用、后端重启时，任务分页读取本企业已有的获批单号，包含整轮撤销后财经明细为零行的单号。任务逐单对比两边完整明细，只替换有差异的单号。平时由本地事务提交后的通知带出本次实际重写的全部单号。运营独立缩期或延期、随单终审通过的改期、采购终审、已批条款修订、终止和撤销都会触发上传。被替换或恢复的关联旧单也在同一批上传。多次提交发生在同一轮上传前时，接收库直接追到最近的已提交结果。

后台取得接收库的会话锁后读取本地的一致性快照。写入后回读各单全部 23 列，核对行数、金额、时间和空值，同批所有差异在一个接收库事务内提交。撤销后剩零行的单号会清除旧行。连接中断、写入失败或回读有差异时保留本地业务结果，待下次轮询重试。重启和每日定时对账还会补齐已有获批单在两端的差异，包括遗漏通知的变更。[MySQL 会话锁](https://dev.mysql.com/doc/refman/8.0/en/locking-functions.html)

日志中的“政策明细上传完成”和“政策明细上传待重试”分别记录成功批次和待补传申请 ID。`PS001` 表示另一实例占用上传锁，`PS002` 表示误连原库，`PS003` 或 `PS004` 表示需核对接收表、实例身份或会话锁。`PS005` 表示接收端写入行数或回读值与本地不同，应核对接收表的类型、精度和触发器。`PS006` 表示连接选中了其他库，该次上传在写入前被拒绝。

**目标库验收。** 在隔离的验收库，由负责人用 Navicat 在两端按同一政策编号核对以下结果。

1. 首次同步已有获批明细，比对三种适用范围、开始和截止的北京时间秒、金额小数、零值及空值。
2. 运营对原单先缩期再延期，核对相应时段的截止秒。再提交一次随单改期，采购签署前接收端沿用原条款，签署后发起单和原单一起生效。
3. 修订补贴上限、终止或撤销已批政策。核对撤销单的旧明细清除、可以恢复的原单明细重现。重复提交和版本冲突均不产生重复行。
4. 测试环境暂时断开接收库连接，办理一次改期并重启 ERP。恢复连接后，两边该单 23 列一致，其他来源的单号保持各自数据。以源库提交到接收库可查的时间差记录此次环境的延迟。

## 边界条件与冲突处理

- **选错单还是看错轮次？** 界面单号 `ZC-000005` 对应 `policy_apply.id = 5`。`policy_no` 保存内部建单标识。先按本企业的申请 ID 定位原单，再取 `policy_audit_log(policy_id, version)`。展开 `snapshot_data.consent.decisions[]` 看 `scope`、`from`、`through`、`eligiblePolicyIds`、`selectedPolicyIds`。该轮实际商品查 `policy_goods_detail`，原申请人申报的补贴和数量查快照 `form.goodsForm.cards[]`。
- **为什么今天的截止和原单不同？** 原截止查获批快照的 `form.endTime`，当前截止查 `policy_apply.end_time`。合并两张流水，按原单 `policy_id, after_record_version` 顺序核对，前条 `actual_end` 应等于后条 `previous_end`。随单待批的拟调整位于发起轮次 `consent.endAdjustments`，终审通过后才在对应表产生生效流水。
- **如何核对整轮撤销的追溯起点？** 用撤销记录的 `audit_log_id` 找到本轮获批快照。即使终审晚于申报开始，`effective_at` 也取快照的 `form.startTime`，`actual_end` 为它的前一秒，`changed_at` 记录实际办理撤销的时间。
- **公告是否真的送达？** 终审公告按申请、轮次、`PURCHASE_DECIDED` 和 `GROUP_MESSAGE` 定位。补提私聊按 `P/{policyId}/LATE_SUBMISSION/{version}`，临期私聊按 `P/{policyId}/EXPIRY_REMINDER/{reminderDate}` 找登记，核对 `delivery_status`、`delivered_at`、`receipt_id`。重试复用同一投递编号。管理员工作台不提供回执菜单。
- **权限与删除。** 含 `is_deleted` 的表正常业务只查 `0`；登录读取停用账号并拒绝。政策子表经主表与本轮授权。共用商品目录、导入清洗及商品明细均不另加租户列。删除标准商品前核对来源关联和政策明细引用。
- **改表或执行失败。** 每次调整结构按[项目指令](../../AGENTS.md)重新确认，同步两份基线和本字典。MySQL DDL 会隐式提交。遇错先核对首个错误与已建表，再确定恢复步骤；已有数据的库不得套用空库脚本重建。

### 在目标 MySQL 验证约束

由用户在 Navicat 的隔离测试库执行。每项先写入合法记录，再单独尝试下列冲突写入，核对报错的约束名及原记录。完成后回滚本次测试数据事务。

| 场景 | 冲突写入 | 预期结果 |
| --- | --- | --- |
| 同一平台两个提交人 | 在相同 `(tenant_key, perspective, platform_code)` 下，为两个不同的有效用户分别写入 `member_kind=SUBMITTER`。 | 第二条触发 `uk_assignment_submitter`，首位提交人保留。 |
| 同一平台两人同时替班 | 在隔离库同一事务中先为一个平台写入一条合法的待结束替班记录，再为另一位候选写入第二条待结束记录。 | 第二条触发 `uk_delegation_open`。具有不同主键的多条已结束记录可并存。 |
| 替班使用错误人员或时段 | 分别尝试把另一企业的账号设为备班、让主办同时作备班、把截止填为开始秒、手工结束时漏写办理人。 | 依次触发同企业外键、人员及时段检查、结束状态检查。原分工和历史均可回查。 |
| 同轮两个有效终审人 | 同一 `(policy_id, version)` 已有一名 `group_code=PURCHASE`、`member_status=ACTIVE` 的采购，再为另一名合格采购写入相同节点和状态。 | 第二条触发 `uk_review_member_active_slot`，该轮仍只有一名有效终审人。 |
| 商品来自另一系列 | 轮次冻结系列 A，并已选该平台。先写入系列 A 的合法明细，再向该轮同一平台写入同品牌系列 B 的商品，商品、机型、RAM 和 ROM 均与 B 的目录记录相符。 | 第二条触发 `fk_policy_goods_round`，该轮只保留系列 A 的明细。 |
| 两种记录写入对应的表 | 取两个已通过轮次。在 `policy_time_change` 尝试写一条时点、来源都合法的 `CANCEL` 或 `TERMINATE`，在 `policy_execution_closure` 尝试写合法的 `EXTEND` 或 `SHORTEN`。 | 分别触发 `ck_time_change_direction`、`ck_closure_direction`。 |
| 已执行轮次的撤销来源 | 对自然到期的已批轮次写入独立 `CANCEL`，将 `effective_at` 设为本轮实际起点、`actual_end` 和 `requested_end` 设为起点前一秒、`changed_at` 设为原截止之后。在另一未关闭轮次用相同时点尝试写入带随单来源的 `CANCEL`。 | 独立撤销可保存追溯起点和实际办理时间。随单的这次写入触发 `ck_closure_direction`。 |
| 随单缩期在拟截止当秒或其后终审 | 取两张已起效的原单，改前截止为当天 18:00:20，拟缩到 18:00:10，分别在 18:00:10 和 18:00:15 批准。 | 两笔 `TERMINATE` 的 `requested_end` 和 `actual_end` 都为 18:00:10，`effective_at` 均为 18:00:11，`changed_at` 分别记录两次终审时刻。查询 18:00:10 仍可采用原单，18:00:11 起重新计算可用政策。 |
| 拒绝按办理秒改写执行时段 | 在隔离测试事务中，将上述晚批记录的 `actual_end` 改为 18:00:14，并将 `effective_at` 改为 18:00:15。另在未关闭轮次尝试使用独立请求键办理 `TERMINATE`，或将随单 `TERMINATE` 的 `changed_at` 设为改前截止的下一秒。 | 各次写入均触发 `ck_closure_direction`。原关闭记录可按原单和轮次查回。 |
| 随单延期跨过改前截止 | 原截止为 18:00:20，拟延到 19:00:00，采购在 18:05:00 终审通过。 | `policy_time_change` 的 `effective_at` 为 18:00:21，`changed_at` 为 18:05:00，`actual_end` 为 19:00:00。获批后查询 18:00:21 的补贴，按新增时段的确认结果执行。 |
| 同一原单同轮两次关闭 | 同一 `policy_id, policy_version` 先写合法关闭记录，再换独立请求键和办理后版本写入第二条关闭。 | 第二笔触发 `uk_closure_round`，第一笔的原因、办理人、时点和凭据保留。 |
| 财经明细重复或条款混用 | 在隔离测试事务中复制一条财经明细。先保留全部字段，再分别只改品牌、系列、型号重试。另逐项尝试把三项名称之一填纯空白、将比例行上限填负值、给固定行或通用排除行填上限、给百亿行填核销类型、给配置通用行填申报数量。 | 完全重复触发 `uq_policy_scope`，不同品牌、系列或型号分别成行。纯空白触发 `ck_policy_subsidy_detail_dimensions`。补贴上限、核销和数量按各自约束拒绝。 |

在有测试数据的验收库，两名具有相应权限的办理人可用同一 `recordVersion` 并发提交普通改期和撤销。预期只有一笔办理成功，另一笔返回 409，原单版本只增加一次。将下例的 6 和 1 换为实际原单 ID 和获批轮次，核对执行计划使用唯一索引 `uk_closure_round`，至多命中一笔关闭记录。

```sql
EXPLAIN SELECT direction, actual_end, effective_at, changed_at
FROM policy_execution_closure WHERE policy_id=6 AND policy_version=1;
```

核对随单缩期并发时，先在终审页取得确认，再由另一名有权办理的人改动同一原单的截止。持旧确认提交终审应返回 409。核对发起轮次仍待审、原单版本只包含已成功的办理，且本次终审没有新增关闭记录。

若某时段原先只选中后来被撤销的单，再核对该单原填或续期截止的下一秒，预览、按秒补贴和时间轴应同时恢复其余符合条件的政策。用相同企业、渠道、办理时点和原单 ID 对 `PolicyReviewMapper.selectedPolicyEnds` 做 `EXPLAIN`。预期 `policy_apply` 可按主键定位，`policy_audit_log` 可按 `uk_policy_audit_round` 关联，普通延期可按 `idx_time_change_policy` 约束原单与办理时间。该查询每批最多核对 500 个原单。
