# 差异化政策 ERP · 手册索引

```text
├── AGENTS.md                   # L1 项目总规则、技术栈与 Agent Loop
├── docs/                       # L2 按任务查阅的手册
│   ├── architecture/           # 岗位与权限、政策、商品与数据模型
│   ├── integrations/           # 飞书登录与回调、吉客云只读商品接口
│   ├── workflows/              # 开发流程、验收命令与核对清单
│   └── sql/                    # MySQL 数据字典及 Navicat 脚本
├── .clinerules/project.md      # L3 Cline 项目规则入口
└── .cursorrules                # L3 Cursor 项目规则入口
```

## 业务场景与目标

| 我想做什么 | 对应手册 |
| --- | --- |
| 核对岗位、平台提交席位、品牌或系列审核分工 | [岗位与权限](architecture/access.md) |
| 提交、跨月补交、撤回或退回重提，办理改期、已批政策整轮撤销或随单终止，按轮查审核与执行记录 | [政策申请、审核与执行](architecture/policy.md) |
| 管理员修改已批政策的补贴或起止时间，核对叠加范围、查看逐笔修改记录 | [管理员修改已通过的政策](architecture/policy.md#管理员修改已通过的政策) |
| 核对机型补贴查询中的换段、截止秒和重复查询结果 | [机型补贴时间轴分界验收](workflows/development.md#机型补贴时间轴分界验收) |
| 核对零售补贴时间轴的内容场和预估政策标记 | [零售补贴时间轴标记验收](workflows/development.md#零售补贴时间轴标记验收) |
| 从来源 SKU 找标准商品，处理清洗、人工审核和目录引用 | [商品与数据模型](architecture/catalog.md) |
| 查飞书免登、扫码、会话、卡片回调与投递配置 | [飞书接入](integrations/feishu.md) |
| 查吉客云的请求字段、品牌校验、续拉游标与异常 | [吉客云商品读取](integrations/jackyun.md) |
| 拆开发任务，选择前后端检查、角色预览或部署验收 | [开发流程与验收](workflows/development.md) |
| 查框架与代码规范 | [后端分层与事务](workflows/development.md#后端分层与事务) · [政策公共类与时间边界](workflows/development.md#政策公共类与时间边界) · [接口和数据对象](workflows/development.md#接口和数据对象) · [前端分层与请求](workflows/development.md#前端分层与请求) |
| 在 Navicat 核对快照、约束、脚本顺序与回执 | [数据字典与脚本](sql/database-design.md) |
| 安装 23 列财经明细表，按品牌、系列、型号查获批补贴，或给已建的 20 列空表补上这三列 | [财经明细安装与验收](sql/database-design.md#财经明细安装与验收) · [单表建表 SQL](sql/add_finance_policy_detail.sql) · [空表加列 SQL](sql/add_finance_product_dimensions.sql) |
| 把本地政策明细单向同步到公司 MySQL，核对运营改期、撤销及断线补传 | [阿里云接收表建表 SQL](sql/create_ods_erp_differential_policy_subsidy_detail.sql) · [接收库配置与验收](sql/database-design.md#公司库政策明细单向同步) |

## 数据模型与接口定义

| 从哪里查 | 对应实现 |
| --- | --- |
| 请求路径、方法和参数 | [Controller](../backend/src/main/java/com/company/policy/controller) 定义服务端入口，[前端 API 模块](../frontend/src/api)给出实际调用。后端启动后在 `/doc.html` 查看 Knife4j 文档。 |
| 请求、响应和提交快照 | [dto](../backend/src/main/java/com/company/policy/dto) 是输入，[vo](../backend/src/main/java/com/company/policy/vo) 是输出。[PolicySnapshotData](../backend/src/main/java/com/company/policy/entity/PolicySnapshotData.java) 定义按轮冻结的表单与商品，[PolicyConsent](../backend/src/main/java/com/company/policy/entity/PolicyConsent.java) 定义逐段选择和随单改期。 |
| 表名、类型、唯一性和外键 | 在 ERP 空库完整执行一次 [schema.sql](sql/schema.sql) 即可创建 34 张表。替班记录写入 `platform_delegation`，普通改期写入 `policy_time_change`，撤销和终止写入 `policy_execution_closure`，管理员覆盖已批条款写入 `policy_amendment`。采购终审通过后，同库的 `policy_subsidy_detail` 保存实际采用的财经明细。[已有开发库增加平台限时替班](sql/add_platform_delegation.sql) · [已有开发库新增修改记录表](sql/add_policy_amendment.sql) |

## 边界条件与冲突处理

- **商品身份。** 吉客云 `skuId` 是原始 SKU 字符串，`source_goods_item.id` 是本地来源行，政策的 `goodsId` 指向 `goods.id`。判断两张政策是否选中同一件商品时比较 `goodsId`，同名同色也可能是两件商品。
- **当前分工和已提交轮次。** 查询商品和机型补贴先取当前人员范围。办理审核还要取该单该轮的冻结指派、实际阶段和当前资格。读历史商品、补贴和附件时，从该轮快照回读。
- **时间与版本。** 政策有效期包含截止秒，时间轴返回的 `segments[].endAt` 是右开边界。`recordVersion` 防并发覆盖，`submissionVersion` 指一次正式提交。退回重提沿用单号，重新冻结一轮。
- **验收依据。** 业务规则以用户最近一次明确确认的口径为准。描述当前行为时，核对页面、服务端写入和测试。两者有出入时写明差异，历史草案中的「待确认」不能作为定论。目标 MySQL 和真实手机扫码确认分别验收。项目级执行规范见 [AGENTS.md](../AGENTS.md)。
