# 账号、平台与审核分工

## 业务场景与目标

| 岗位 | 在哪里办理 | 允许处理的数据 |
| --- | --- | --- |
| 系统管理员 `ADMIN` | 默认 `#/admin/catalog/center`。在「系统管理」维护用户、岗位、平台和审核分工 | 公司标准目录、全部正式政策和机型补贴。可整轮撤销本企业各品牌的已批政策，含已执行和自然到期的政策。采购终审由本轮获派且有资格的采购签署 |
| 采购 `PURCHASE` | 默认 `#/admin/catalog/sources`，在清洗页处理异常，在「差异化政策」终审 | 当前负责品牌的商品和补贴，可在商品中心按系列、完整机型或指定商品修改销售状态。本人获派且已到达终审的轮次及其历史。采购可整轮撤销当前负责品牌的已批政策，含已执行、自然到期或由前任签署的单 |
| 运营 `OPERATIONS` | 「提交政策」「我的提交」「平台政策」「机型补贴查询」 | 本人草稿、退回单和撤回单。本人提交的待审政策在本轮首次签署前可撤回。可按平台查阅最新正式政策，按本人实际分工查机型补贴。平台由日常主办填报，替班期间由当班运营填报。 |
| 产品运营 `PRODUCT_OPS` | 飞书私聊卡办理初审，`#/reviews/history` 回查 | 本轮指派的初审。本人实际签署的通过、拒绝记录，按单号再按轮次查看 |

新账号首次核验飞书身份后获得运营岗位。每个账号分配一个系统角色，功能权限取当前启用角色。在「用户管理」点「调整角色」，单选目标角色并确认后，原角色由新角色替换。管理员拥有后端登记的全部功能权限。首位管理员先用本人飞书账号登录。用户在 Navicat 以 `tenant_key + open_id` 锁定该启用账号，核对同企业已启用的 `ADMIN` 角色。需要换岗时，在同一事务将该账号在 `sys_user_role` 的角色关联替换为唯一的 `ADMIN` 关联，并递增 `user_info.auth_version`。后续授权在 ERP 办理。[飞书登录与会话](../integrations/feishu.md)

**办理平台替班。** 管理员在「系统管理 → 平台分工」点对应平台的「替班」，核对渠道、平台和日常主办，再选择替班运营。若没有可选人员，先在「分配」中设置日常主办和具备填报资格的备班候选。列为候选本身不会授予该平台的提交权限。

截止时间按北京时间填写，可手输日期和时分秒，也可在弹窗内点选后按「使用所选时间」带回表单。「今天结束」「明天结束」分别填入北京当天或次日的 23:59:59。点「启用替班」才交接提交权限。需要提前交回时，在同一弹窗点「提前结束」，日常主办仍具备资格时立即恢复提交权限。

## 数据模型与接口定义

只有本企业有效的 `ADMIN` 可以修改已批政策的补贴和起止时间，也只有该岗位可以查看逐笔修改记录。服务端按当前启用岗位核验，现任品牌采购的整轮撤销资格单独校验。管理详情中的 `canAmend` 决定「修改已批政策」和「修改记录」两个入口，`amendmentPeriod` 给出编辑所用的开始和截止秒。采购在授权范围内查看当前执行条款和审核原文。[修改及两次范围确认](policy.md#管理员修改已通过的政策)

人员和目录 ID 在 JSON 中使用十进制字符串。后台写接口使用当前会话 Cookie、可信 `Origin` 和 `X-Policy-Request: 1`。以下的 `expectedVersion` 均为读到的整数版本。

| 数据 | 表与关键字段 | 谁决定范围 |
| --- | --- | --- |
| 身份与权限 | `user_info(tenant_key,open_id,is_deleted,auth_version)`。`sys_user_role` 关联用户与 `sys_role`，`sys_role_permission.permission_code` 记录岗位权限 | 服务端校验本企业有效账号、启用角色和权限。前端按 `GET /api/auth/session` 返回的 `user.roleCodes`、`user.permissions` 显示入口 |
| 平台团队 | `platform_team` 保存分工版本。`user_platform_assignment.member_kind` 区分主办 `SUBMITTER`、备班候选 `BACKUP` 和共同成员 `MEMBER`。`platform_delegation` 保存办理记录 | 每个企业的每个渠道平台至多一名日常主办，同一时刻至多一人可提报。持有 `policy.read.platform_submitted` 的团队成员可查正式政策。百亿淘宝与百亿拼多多任一团队均可互查两边的政策。最新轮次的 `policy_round_platform` 命中任一可查平台，即可读取整张提交快照。退回或撤回后新保存的内容仅本人可见 |
| 审核分工 | `policy_review_settings.version`、`late_recipient_user_id`、`policy_review_brand_owner.purchase_user_id`、`product_mode`、`policy_review_series_owner.product_user_id` | 商品权限即时读取品牌分工，政策首提或重提把本轮人员写入 `policy_review_member`，设置版本写入 `policy_review_round.settings_version` |

| HTTP 接口 | 权限与契约 |
| --- | --- |
| `GET /api/admin/users`、`GET /api/admin/users/stats`、`GET /api/admin/users/{id}` | `users.manage`。列表传 `keyword,roleCode,status,page,pageSize`，返回 `items,total`。详情可查本企业已停用账号 |
| `PATCH /api/admin/users/{id}/roles`、`PATCH /api/admin/users/{id}/status` | `users.manage`。传 `expectedVersion=authVersion` 及 `roleCodes[]` 或 `status`（`ENABLED`、`DISABLED`）。`roleCodes` 必须恰好包含一个目标角色，其他数量返回 `400 USER_ROLE_INVALID_REQUEST`。非 `ADMIN` 的管理人只可授予或撤销权限全部包含在本人权限内的普通岗位。授予或撤销 `ADMIN`、启停持有 `ADMIN` 的账号都须由系统管理员办理，越权返回 `403 ROLE_FORBIDDEN`。 |
| `GET /api/admin/roles`、`POST /api/admin/roles`、`PUT /api/admin/roles/{id}` | 读取需 `roles.manage` 或 `users.manage`。写需 `roles.manage`。写入 `roleCode,roleName,enabled,permissions[]`，更新加 `expectedVersion`。目录中 `fixed=true` 的权限在编辑时只读。`policy.execution.manage` 随启用的采购、管理员岗位生效，已有采购账号也自动获得。其他角色只能组合已登记且本人可授予的可选权限 |
| `GET /api/admin/users/platform-assignments`、`GET /api/admin/users/platform-candidates` | `platforms.manage`。前者返回团队 `version,members[],currentSubmitterId,activeDelegation`。后者按 `keyword,page,pageSize` 查候选，`canSubmit` 标明能否担任主办或备班 |
| `PUT /api/admin/users/platform-assignments/{perspective}/{platformCode}` | `platforms.manage`。传 `expectedVersion,members:[{userId,memberKind}]`，按平台整组保存，空数组清空，成功返回 204 |
| 上述平台地址追加 `/delegations` | `GET` 按新到旧查询替班历史。`POST` 传 `expectedVersion,backupUserId,endAt` 立即启用替班，截止时间按北京时间精确到秒。办理权限为 `platforms.manage`，写入成功返回 204 |
| 上述平台地址追加 `/delegations/{id}/end` | `POST` 传 `expectedVersion` 提前结束该次替班，成功返回 204。历史记录包括办理人、有效时段和结束原因 |
| `GET /api/admin/policy-review-settings/candidates` | `review.manage`。按 `reviewGroup`、`name,department,page,pageSize` 查合格人员。`PRODUCT` 查初审产品运营（岗位码 `PRODUCT_OPS`），`PURCHASE` 查终审采购，`ADMIN` 查可担任补提统筹人的管理员 |
| `GET /api/admin/policy-review-settings`、`PUT /api/admin/policy-review-settings` | `review.manage`。读 `version,brands,policyChatConfigured,lateRecipient`。写 `expectedVersion,brands[]` 整组替换。OPPO手机、一加手机均传 `brandId,purchaseUserId,productMode="BY_SERIES",brandProductUserId=null,series:[{seriesId,productUserId}]`。省略的品牌或系列解除预设 |
| `PUT /api/admin/policy-review-settings/late-recipient` | `review.manage`。传 `expectedVersion` 和 `userId`。指定时 `userId` 为字符串 ID，清除时为 `null`。收件人与品牌分工共用版本。指定不合格账号返回 `400 POLICY_REVIEW_SETTINGS_INVALID`，保留原收件人和版本 |

## 边界条件与冲突处理

- **身份变化。** 普通查询过滤 `is_deleted=0`。登录按身份读出已停用记录并拒绝。重复登录保留已分配的岗位。每次业务请求重新鉴权。禁止修改本人岗位、停用自己、移除最后一名有效管理员、修改受保护的 `ADMIN` 或重命名角色编码。旧账号、团队或设置版本返回 409，重新读取后确认。
- **角色调整。** 弹窗先读取账号详情并预选当前角色，选中另一个启用角色后可确认。遇到 `409 USER_ROLE_CONFLICT` 时，保留所选角色并重新读取账号。仍需调整时，再点「确认调整」按最新 `authVersion` 提交。目标账号恢复已有会话时会读到新角色和权限。[弹窗用例](../../frontend/tests/components/AdminUsers.test.js) · [接口用例](../../backend/src/test/java/com/company/policy/controller/UserRoleControllerTest.java)
- **平台范围。** `RETAIL` 允许 `KUAISHOU,PDD,JD,DOUYIN,TMALL,TAOBAO,ZHAOSHANG,DEWU,UNICOM,YUN_UNICOM,GOV_ENTERPRISE`，其中 `ZHAOSHANG` 显示为「招行」。零售的「联通」和「云联通」各自分配成员及提交人。`BILLION` 允许 `PDD,TAOBAO,UNICOM`。两渠道的 `PDD` 分属两个团队。新增渠道平台需同步前后端选项、通知名称和已确认的数据库约束。[渠道白名单](../../backend/src/main/java/com/company/policy/support/policy/PolicyFormValidation.java) · [DDL](../sql/schema.sql)
- **填报时找不到云联通。** 管理员在「平台分工」筛选「零售渠道」，打开「云联通」，勾选运营，设为「日常主办」并点「保存分工」。正常当班时，该运营的填报平台列表会返回 `YUN_UNICOM`。已有主办临时离岗时，可为云联通启用备班。仅负责「联通」的账号保存云联通草稿时，接口返回 `403 POLICY_PLATFORM_FORBIDDEN`。
- **平台资格。** 保存非空团队时，从具备 `policy.apply` 的启用运营中选一名日常主办，可选多名备班候选。共同成员须是启用的运营，并具备 `policy.apply`、`policy.read.platform_submitted` 或 `subsidy.read.platform` 之一。成员重复、无资格或主办人数错误返回 400 `USER_PLATFORMS_INVALID`。撤权后允许团队暂缺主办。永久交接时登记平台交接群通知，点名有效的交出人与接任人。
- **临时替班。** 在「系统管理 → 平台分工」选平台和备班，设置晚于当前时刻的截止时间。确认即生效，截止秒仍由备班提报，下一秒恢复有效主办。管理员可提前结束。主办变更、当班人员被停用或失去资格等情况会结束安排，恢复账号后如需替班要重新启用。跨平台合报按表单本次选择逐一校验当班资格。退回待办仍发给原申请人，重提和在审撤回的办理条件见[政策流程](policy.md)。
- **两位管理员同时办理。** 弹窗固定打开时的班次和版本。如果另一位管理员已结束该班并另开一班，页面显示最新分工。先点「已核对最新分工」，再决定是否办理新班次。先前填写的截止时间与候选选择可供核对。
- **指定和更换审核人。** 管理员在「政策审核设置」逐行选人。首次指定点「确认选择」即保存。更换或清除已有审核人时，弹窗列出适用范围、原审核人和调整结果，点「确认更换」或「确认清除」后生效。「返回选择」保留候选人。两品牌互换采购等需要配套的调整，在分工补齐后一次保存。遇到版本冲突，弹窗保留本次选人，重新读取名单后按最新分工核对。[页面用例](../../frontend/tests/components/PolicyReviewSettings.test.js)
- **品牌与系列。** 每个配置品牌一名终审采购，每名采购至多一个品牌。未分配品牌时采购商品目录为空。采购须有 `policy.purchase.decide_assigned`，系列初审人须有 `policy.product.decide_assigned`，且具备相应岗位。新系列可暂不设人。需要该节点时，缺人、自审或两关同人均阻止提交。重复分配采购、重复品牌或跨品牌系列返回 400 `POLICY_REVIEW_SETTINGS_INVALID`，整次保存回滚。
- **在审与补提。** 预设调整只影响后续首提和重提，办理在审单仍校验原指派及当前资格。全公司至多一名补提统筹人，须为本企业启用的系统管理员（`ADMIN`）且有非空飞书 `open_id`，可不属任何平台。补提时若未配置或已失效，返回 409 `POLICY_LATE_RECIPIENT_UNAVAILABLE`。随轮冻结收件人，采购终审通过才登记该轮私聊，发送前再次核实其管理员资格。
- **统筹人显示「未指定」。** 原收件人缺少管理员岗位、账号已停用或缺少飞书身份时，读取设置返回 `lateRecipient: null`。打开「系统管理 → 政策审核设置 → 补提通知」，选择本企业已启用且已绑定飞书的管理员，点「保存收件人」后再补提。
