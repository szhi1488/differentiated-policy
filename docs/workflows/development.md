# 开发、部署与验收

## 业务场景与目标

按根目录 [Agent Loop](../../AGENTS.md#agent-loop) 推进。交付前逐项核对。

- [ ] **拆任务**　写清操作人、入口、成功后的数据变化和一个应被拒绝的场景。在工作区已有改动中定位涉及的页面、Controller、表和测试。
- [ ] **改代码**　沿现有读写路径改动。接口变更同时核对请求、响应、权限、持久化、当前调用方和手册。
- [ ] **验收**　运行下表中受本次改动影响的检查。对需要实机或目标库的行为分别记录验证环境与结果。
- [ ] **交付**　核对 diff 与需求，报告实际运行结果和未验证项。需要 Git 提交时只纳入本次改动。

| 改动 | 验收方式 |
| --- | --- |
| 前端 | 在 `frontend/` 按锁文件安装依赖，运行 `npm.cmd run check`，依次执行 ESLint、Prettier、Vitest 和 Vite 生产构建。页面或布局用本次构建检查 1440×1000、768×1000、390×844 的首次直达、菜单往返、取消保留输入、加载失败和弹层边界。 |
| 岗位菜单 | 在 `frontend/` 构建后运行 `npm.cmd run preview:qa -- PURCHASE`。岗位和端口为 `OPERATIONS` 4174、`ADMIN` 4175、`GUEST` 4176、`PURCHASE` 4177、`PRODUCT_OPS` 4178。预览模拟会话和访客配置，其他业务 API 返回 501。[预览脚本](../../frontend/scripts/preview-qa.js) |
| 后端 | 在 `backend/` 运行 `mvn.cmd '-Dmaven.repo.local=.local-cache/maven-repository' verify`，检查测试、打包和 Spotless。写操作核对合法写入、越权、旧版本、重复操作和中途失败回滚。H2 仅用于隔离测试，目标 MySQL 由用户在 Navicat 验证。 |
| 财经政策明细 | 在 Navicat 核对首装 23 列、0 行，「品牌、系列、型号」紧跟「商品名称」。按获批单号核对三种适用范围的商品资料、实际平台和补贴条款。用两款同名商品验证匹配与排除只作用于对应型号。另验目录改名后重算、比例上限为 0、改期、撤销、并发终审与写入失败回滚。[财经明细安装与验收](../sql/database-design.md#财经明细安装与验收) |
| 外部集成 | 登录分别核对端内免登、浏览器网页授权、手机扫码确认后进入工作台及刷新恢复。吉客云用只读接口核对返回品牌、SKU、续拉和任务状态。[飞书](../integrations/feishu.md) · [吉客云](../integrations/jackyun.md) |
| 飞书投递调度 | 分别模拟商品导入和清洗占用默认调度线程，再将初审卡入队。核对卡片在商品任务结束前发起首次投递，并记录从入队到首次尝试的耗时。[H2 调度用例](../../backend/src/test/java/com/company/policy/common/config/PolicyDeliverySchedulingTest.java) |
| 纯文档 | 对照当前代码核对路径、命令、接口、字段、枚举、相对链接与 diff。 |

### 审核分工验收

- 管理员打开「政策审核设置」，审核分工标题栏应只有「补提通知」按钮。给已有终审采购的品牌首次指定系列初审人，点「确认选择」即保存，刷新后应看到该人。
- 将该行更换为同名同事，按确认框里的适用范围、部门和 ID 核对两人。点「返回选择」应保留候选人，再点「取消」应保留原分工。此次写请求数应为 0。
- 连点「确认更换」应只发一次 `PUT /api/admin/policy-review-settings`。收到成功回执后，表格才显示新审核人。其他品牌和系列应保留原分工。
- 互换两个品牌的终审采购时，第一处确认后应提示分工尚未保存。第二处确认后应一次保存两处调整，刷新后可见两名采购已对调。
- 清除系列初审人时，在二次确认框打开后让另一名管理员先更换同一行。点「确认清除」应收到 `409 POLICY_REVIEW_SETTINGS_CONFLICT`。点「重新读取名单」应保留「未指定」，核对最新审核人并再次确认后才按新版本提交。[页面用例](../../frontend/tests/components/PolicyReviewSettings.test.js) · [接口用例](../../backend/src/test/java/com/company/policy/controller/PolicyReviewSettingsControllerTest.java)

### 审核记录轮次详情验收

- 在已通过政策的「审核记录」列表，确认「时间调整记录」和「撤销记录」在弹窗顶部各出现一次。原单该轮已办理随单终止时，后者显示「终止记录」。点某轮的「查看内容」后，弹窗内可见页签数和轮次正文中的页签栏数都应为 0。
- 页签名称取自本轮的 `executionClosure.action`。若在批准截止秒办结随单终止（`TERMINATE`），原单在这一秒仍显示「执行期内」，此时已可打开「终止记录」。到下一秒刷新，执行状态显示「已终止」。[按轮详情用例](../../frontend/tests/components/PolicyReviewRound.test.js)
- 从审核记录第 2 页打开一轮，核对补贴和附件均属于该轮。点「返回审核记录」应回到第 2 页，顶部恢复并选中「审核记录」。[审核记录用例](../../frontend/tests/components/AdminPolicyHistory.test.js)

### 政策公共类与时间边界

- 申请办理通过 `PolicyApplyService` 接口调用。复用单号、时间或分页时直接使用对应的公共类，例如 `PolicyNumber.format(42)` 得到 `ZC-000042`。政策分页由 `PolicyQueryValidation.offset` 调用 `Pagination.offset`，保留错误码 `POLICY_VALIDATION_FAILED`。
- 政策单号统一由 `PolicyNumber.format(id)` 生成。申请、审核、改期和通知都使用此格式，ID 超过六位时完整显示。政策分页和筛选共用 `PolicyQueryValidation`。[公共类目录](../../backend/src/main/java/com/company/policy/support/policy)
- 注入 `PolicyTimes`，调用 `now()` 取得应用 `Clock` 对应的北京时间，精确到秒。一次政策列表查询或提交预览共用同一时刻。正式提交在取得商品和申请行锁后重新取时，审核流程写入后再核对替班资格。[申请提交](../../backend/src/main/java/com/company/policy/service/impl/PolicyApplyServiceImpl.java)
- 两张政策同时截止时，同一次列表回读的时段状态应一致。让替班提交等在申请行锁上，截止秒释放锁应能提交，晚一秒释放锁应返回 `POLICY_PLATFORM_FORBIDDEN`，草稿版本、明细和审核轮次均应保持原状。[集成用例](../../backend/src/test/java/com/company/policy/service/PolicyReviewSubmissionIntegrationTest.java)

### 平台替班验收

- 将零售京东的替班截止设为 18:00:00。核对平台分工返回的 `currentSubmitterId`，18:00:00 应为本次替班人，18:00:01 应恢复为仍有资格的日常主办。[替班接口用例](../../backend/src/test/java/com/company/policy/controller/PlatformDelegationControllerTest.java)
- 浏览器设为纽约时区，取北京时间 12 月 2 日 00:37。「今天结束」应填入 12 月 2 日 23:59:59，「明天结束」应填入 12 月 3 日 23:59:59。展开面板修改日期和秒数，按 Esc 应保留原值，点「使用所选时间」应带回所选秒数。[截止时间组件用例](../../frontend/tests/components/DelegationCutoffField.test.js)
- 在 950×684 窗口和 390×844 窄屏展开选择器，滚动到替班记录末尾，底部按钮应始终可见。启用时若遇到分工版本冲突，候选人和截止时间应保留，核对最新分工后须再次点「启用替班」。[弹窗用例](../../frontend/tests/components/AdminUsers.test.js)

### 商品批量改状态验收

- 勾选 5 件商品，其中 2 件已是目标状态。点「确认修改」，二次确认框应显示实际要改的 3 件及目标状态。点「返回调整」后仍选中 5 件，商品状态保持原值。
- 再点「确认修改」应重新核对件数。连点二次确认框的「确定修改」只发出一次写请求，`expectedVersion` 取本次核对返回的 `scopeVersion`。若实际需修改 0 件，页面直接提示并结束本次操作。
- 二次确认期间，若其他人改动了匹配商品的销售状态，提交应返回 `409 CATALOG_GOODS_BATCH_CHANGED`，整批修改不生效。核对保留的选择后可重新发起确认。[页面用例](../../frontend/tests/components/CatalogBatchStatus.test.js) · [接口用例](../../backend/src/test/java/com/company/policy/controller/GoodsSyncIntegrationTest.java)

### 申请表验收

| 在申请页做什么 | 应看到什么 |
| --- | --- |
| 在空白申请中按品牌、系列选到机型，关闭选品后重开并重复选择 | 首开读取品牌和商品第一页。重开弹窗时发 1 次商品分页请求，选回原机型全程新增 0 次目录请求。清空表单新建申请后，首次选品重新读取品牌。[申请表用例](../../frontend/tests/integration/ApplicantLayout.test.js) |
| 跨页勾选商品，切换筛选后让新查询失败 | 清除上次筛选的总数，保留已勾选的商品。重试后以新查询为准，迟到的旧响应不能改写列表、总数或页码。[选品用例](../../frontend/tests/unit/usePolicyGoodsPicker.test.js) |
| 修改表单并上传临时附件，再切换到另一个 `policyId`，包括浏览器前进、后退 | 先弹出确认。取消后保留原地址、输入和附件，也不会读取目标单。确认离开后才加载目标单。 |
| 同时选多个附件，其中一个上传失败 | 上传结束后可保存表单和成功上传的文件。失败项保留在当前页面供重试。重试成功或移除失败项后可正式提交，重新打开时只回填已绑定的附件。 |
| 已存固定补贴 `10.00`，改填 `12.` 并补写备注后点「保存草稿」 | 新备注存入草稿，草稿金额仍为 `10.00`。输入框保留 `12.`，页面提示金额未保存。补成 `12.50` 再保存，草稿金额更新为 `12.50`。 |
| 在两个窗口编辑同一张草稿，或初审人分工缺失 | 不同字段的修改可一起保存。同一项在两边都改过时，先保存独立改动，在按钮旁提示该项，保留当前输入。再次点保存可采用本页的值。初审人分工缺失时提示送审失败，仍可保存。 |
| 提交后模拟响应丢失 | 按原单号和预期轮次读取冻结快照，核对表单、逐段选单、补提原因和改期证明。暂时读不到结果时保留地址、表单和附件。再次点原按钮先查上次结果。证实提交成功且页面没有后续编辑时，清空表单并回到 `/apply`。期间补写的备注与添加的附件留在原页面。 |
| 从「我的提交」撤回时遇到冲突或未收到结果 | 原因保留，点「重新核对本轮」。若已撤回即结束，仍可办理时再点「确认撤回」。若产品初审已通过，由当轮采购处理。 |
| 将固定补贴切换为比例补贴，留空每台补贴上限后保存草稿 | 草稿可保存，重新打开可继续填写上限。正式提交须为全部比例方案补齐上限，可填 `0.00` 或 `150.00`。审核详情与该轮提交快照一致。 |
| 把已填上限的比例方案切回固定补贴 | 页面只要求固定金额。保存后，审核详情和机型补贴查询只显示固定金额。 |
| 首轮按每台上限 `99999999.99` 元提交，退回后改为 `0.00` 元，重提并通过 | 首轮快照仍记录 `"99999999.99"`。有效政策和机型补贴时间轴均返回第二轮的 `"0.00"`。[按轮回读用例](../../backend/src/test/java/com/company/policy/controller/GoodsSyncIntegrationTest.java) |

申请页行为见[集成用例](../../frontend/tests/integration/ApplicantLayout.test.js)。涉及平台提交人、审核指派或轮次商品外键的改动，另验[目标 MySQL 约束](../sql/database-design.md#在目标-mysql-验证约束)。

### 运营改期弹窗验收

- 独立改期返回 409 后，让第一次读取候选失败。再点「核对调整」应先重读候选，保留原轮的截止、原因和证明。原单换轮后须移除旧项再选择新轮。若确认后断网，在原确认窗重试应发送相同的请求体和 `Idempotency-Key`。[独立改期用例](../../frontend/tests/integration/ApplicantLayout.test.js)
- 在 1440×1000、768×1000、390×844 窗口用模拟数据验收。仅有 1 张候选时，添加后弹窗随内容收紧。一次添加 12 张时，可滚动到最后一张，底部「核对调整」保持可见。
- 给一张已到期且可延期的政策填好原因，将办理时刻固定在北京时间 09:00:07。新截止填当天 09:00:06 应提示越界，改为 09:00:07 即可核对。点「返回修改」应保留新截止与原因。[截止秒校验用例](../../frontend/tests/components/PolicyAdjustmentEvidence.test.js) · [返回修改用例](../../frontend/tests/components/PolicySubmissionCoverage.test.js)
- 在 950×600 和 844×390 窗口展开日期面板，选择可用日期。必要时在面板内滚动，应能点到「确定」并将所选日期带回当前明细。

### 机型补贴时间轴分界验收

- 在零售和百亿时间轴用相同条件隔几秒查两次。若查询时刻前后的商品、补贴及采用与未采用名单一致，色带应连续，两次查询的固定竖线数量和标签时刻应相同。
- 以北京时间 15:55:06 为查询时刻。若 15:55:07 起改用另一张政策，该秒应标「换段」。若同一政策连续采用至 15:55:07 并在该秒单独截止，该秒应标「截止」，点击仍可查看该单。
- 排查时核对固定竖线与色带是否都使用 `row.displayParts`。在同一条连续色带上分别点选查询当秒和下一秒，右侧明细按 `row.parts` 区分实际与计划。[分界标记](../../frontend/src/utils/policy-timeline-boundaries.js) · [时间轴回归用例](../../frontend/tests/components/PolicySubsidyTimeline.test.js)

### 零售补贴时间轴标记验收

- 在零售时间轴分别查看仅预估、仅内容场、两项都选「是」和两项都选「否」的获批政策。单号旁只显示选「是」的标记。两项都选「是」时，紫色「预估政策」和青绿色「内容场」并列。百亿时间轴省略这两项图例。[标记组合用例](../../frontend/tests/components/PolicySubsidyTimeline.test.js)
- 分别悬停同一张零售单的采用和未采用色带，再点击单号查看时点明细，核对标记与单号旁一致。短色带放不下某项标记的文字时，该项的彩色虚线仍贯穿该段。[色带绘制](../../frontend/src/utils/policy-timeline.js)
- 首轮「是否为内容场」选「否」的零售单退回后，改选「是」并重提获批。首轮快照的 `form.contentScene` 应为 `false`，时间轴响应中该单的 `tracks[].policies[].contentScene` 应为 `true`。[按轮回读用例](../../backend/src/test/java/com/company/policy/controller/GoodsSyncIntegrationTest.java)

### 百亿淘宝与拼多多政策互查验收

- 百亿淘宝和百亿拼多多各提交一张只报本平台、带附件的政策。两组各用一名只属于本组且有查阅权的运营，在「平台政策」筛选对方平台，打开对方的单并下载当轮附件。[页面用例](../../frontend/tests/components/PermissionWorkspaces.test.js)
- 用只负责百亿拼多多且有补贴查询权限的指定提交人核对平台选项。`usage=SUBMIT` 和 `usage=READ` 均只返回百亿拼多多。用该账号保存百亿淘宝草稿，应返回 `403 POLICY_PLATFORM_FORBIDDEN`。
- 保留政策查阅权限，将该账号的分工改为仅负责百亿联通或仅负责零售淘宝。重新查询时，那张只报百亿淘宝的政策应从列表消失，原详情和附件地址均应返回 `404`。[接口用例](../../backend/src/test/java/com/company/policy/controller/GoodsSyncIntegrationTest.java)

### 百亿逐商品选单验收

- 在同一平台提交普通卡 A，整组包含黑白两件商品，再提交仅含白色的指定单 B，B 的有效期落在 A 的有效期内。预览在重叠段只为白色返回冲突，`scope.goodsId` 为白色商品 ID，`action=STACK_OR_CHOOSE`。漏选该段或提交黑色商品的选择时，正式提交应拒绝。
- 第一次验收在白色的冲突段只选 B，获批后该段白色只命中 B，黑色仍命中 A。另用同一组条件验收白色选 A＋B，获批后该段白色命中 A、B 两单，黑色仍只命中 A。两种情况下，B 截止秒仍执行各自的选择，下一秒白色恢复采用仍有效的 A。
- 查询该配置的补贴时间轴，按各条 `goodsIds` 对照黑白商品的实际及计划结果。同名同色的另一 ID 单独核对，后上架商品不会自动纳入获批单。原申报、审核详情仍可核对整组卡和冻结商品范围。
- 将 A 的固定补贴从每台 100 元改为 120 元，B 为每台 150 元。对照同一秒的有效政策查询与时间轴，白色只选 B 时查到 150 元，叠加时分别查到 120 元和 150 元。黑色两次都只查到 120 元，A 的原审核快照仍为 100 元。
- 在白色只选 B 的时段点开 A 的整组行。A 显示「部分采用」，「逐商品审核结果」列出白色采用 B、黑色采用 A。[逐商品明细用例](../../frontend/tests/components/ModelSubsidyResultDetail.test.js)
- 同一批延期涉及零售和百亿，平台、商品和截止秒相同。零售只勾一张，百亿勾两张，按渠道查询应得到各自的名单。漏掉一个渠道、重复提交另一渠道的选择时，整批应被拒绝。[跨渠道延期用例](../../backend/src/test/java/com/company/policy/service/PolicyReviewSubmissionIntegrationTest.java)

### 已批政策整轮撤销验收

- 从台账或当轮详情打开「撤销政策」，填写有效原因后即可确认。连续点击「确认撤销」只发一次写请求，全程无影响预览请求。[弹窗用例](../../frontend/tests/components/PolicyExecutionClosure.test.js)
- 让同一张政策在拼多多和淘宝均有已执行和计划采用的时段，拼多多同时采用另一张政策。撤销后回查历史和计划，拼多多在两个时段都只采用另一张政策，淘宝均无政策补贴。
- 其他政策的历史选单无法回放时，只读接口 `closure-preview` 可返回 `409 POLICY_RECONFIRM_REQUIRED`。用同一账号和版本对该轮直接提交 `close-execution`，应返回 `204`。[接口与回放用例](../../backend/src/test/java/com/company/policy/controller/PolicyExecutionClosureTest.java)
- 准备两笔有证明且流水编号相同的改期和撤销测试记录，分别从两个页签核对原因和下载内容。每个入口只认对应流水的附件。[分表与附件用例](../../backend/src/test/java/com/company/policy/controller/PolicyReviewRoundTest.java)

## 数据模型与接口定义

### 接口和数据对象

- 商品列表的 `PageResponse<T>` 只返回 `items`、`total`。「我的提交」和平台政策的 `PolicyResponse.Page<T>` 还返回 `page`、`pageSize`。审核台账用 `PolicyReviewResponse.Page` 另带 `counts`，按可见范围和其他筛选条件统计各状态。[接口契约用例](../../backend/src/test/java/com/company/policy/ErpApiContractTest.java)
- 商品写入的 `brandId` 用 `@JsonStringId` 将 JSON 字符串读为 Java `Long`。政策补贴的 `fixedAmount`、`maxSubsidyAmount` 用 `TextOnly` 读取十进制字符串，传 JSON 数字时返回 HTTP 400。
- ERP 的 JSON 请求体使用 `dto/` 中的请求类型，响应记录放在 `vo/`。业务 ID 和金额用字符串传输，页码、数量、记录版本和提交轮次用整数。商品编辑和批量状态预览返回的版本凭证须按字符串原样回传。服务端用 `BigDecimal` 校验和处理金额，按轮提交时由 `PolicySnapshotCodec` 显式转换存储字段，历史回读按申请 ID 和提交轮次还原。[快照转换](../../backend/src/main/java/com/company/policy/support/policy/PolicySnapshotCodec.java)
- 内部列表共用 `Pagination.offset` 校验页码与每页条数，并用 `long` 计算起始行。商品目录使用 `page/size`，政策台账使用 `page/pageSize`。错误通过原有 HTTP 状态码以及 `code`、`message` 两个字段返回，各接口保留自己的业务错误码。[分页规则](../../backend/src/main/java/com/company/policy/common/api/Pagination.java) · [错误体](../../backend/src/main/java/com/company/policy/common/api/ApiError.java)

### 改代码

#### 前端分层与请求

- Vue 页面负责展示与编辑，`api/` 定义接口路径、参数和回执，`composables/` 管筛选、分页及业务办理状态，`utils/` 放纯转换和 SDK 适配。共用代码不依赖 `views/`。子组件用事件提交修改，表单按白名单转换为 DTO，ID 和十进制金额按接口契约保留字符串。
- 控件按需加载 Element Plus，复用中文语言包。各岗位共用紧凑页头、白色顶栏和蓝色选中菜单。主内容区使用 `workspace-content-background.png`，左侧导航使用 `workspace-sidebar-waves.png`，波纹随栏宽等比贴底。手机展开菜单时也显示同一张波纹图。业务页面统一主色、边框和圆角，单据状态与可办操作分别展示。商品中心保留统计、分类、筛选和可拖动列宽，政策台账在窄屏按单分行显示。弹层用专用 `popper-class`。[主题变量](../../frontend/src/assets/styles/base.css) · [导航样式](../../frontend/src/layouts/workspace-navigation.css) · [主背景与页头样式](../../frontend/src/assets/styles/brand.css)
- 登录后的政策、补贴、商品和系统管理共用工作台导航。左上角「电商运营平台」沿用侧栏的浅蓝底 `#f5f8fd`、深蓝字 `#203853`。桌面标题区与右侧顶栏的底线齐平，手机展开菜单沿用同一配色。顶栏搜索只列本人可见的菜单。
- 普通筛选列表复用 `useLatestQuery`，将它提供的 `signal` 传到 API。测试用先发后到的响应检查列表、错误、总数和页码，组件卸载后应取消在途读取。列表使用稳定的 key，选品按商品 ID 或配置键保留跨页选择。切换渠道或平台涉及清空表单时先请用户确认，取消则保留原值。[列表查询](../../frontend/src/composables/useLatestQuery.js) · [申请选品](../../frontend/src/composables/usePolicyGoodsPicker.js)
- 申请页按错误码处理 409。草稿版本冲突时自动读取原单。提交返回 `POLICY_REVIEW_ASSIGNEES_MISSING` 时，页面提示申请人联系管理员调整分工，草稿仍可编辑和保存。采购终审遇到 409 时保留审核意见，重读原轮后由采购确认。超时、断网、5xx 或回执与目标不符时核对实际写入结果。独立改期可用原提交编号重试。[申请提交](../../frontend/src/composables/usePolicyDraft.js) · [采购终审](../../frontend/src/composables/useAdminPolicyReview.js) · [独立改期](../../frontend/src/composables/usePolicyTimeAdjustments.js)

#### 后端分层与事务

- Java 按 `Controller → Service → Mapper` 分层。Controller 接收请求 DTO 并返回 VO。商品写入入口使用 `@Valid` 校验请求，政策申请服务调用 `PolicyFormValidation` 校验表单。Service 核验账号、业务范围和状态，控制事务。Mapper 负责查询和条件写入，使用绑定参数和排序白名单。构造器注入服务接口。Service 接口和每个接口方法分别用一句中文 Javadoc 说明用途，同步实际调用方和 OpenAPI 注解。
- 政策计算规则放在 `support/policy`。提交、审核和有效政策查询共用 `PolicyApplicabilityEvaluator` 计算重叠时段及各段采用的政策。[分段与选单规则](../../backend/src/main/java/com/company/policy/support/policy/PolicyApplicabilityEvaluator.java)
- 「我的提交」、平台政策及本人的历史轮次由 [申请查询服务](../../backend/src/main/java/com/company/policy/service/PolicyApplyQueryService.java) 在可重复读的只读事务中回读。本人可编辑详情读取当前草稿，平台详情读取可见的最近正式轮次，指定轮次读取当时冻结的快照。正式提交由 [申请办理服务](../../backend/src/main/java/com/company/policy/service/PolicyApplyService.java) 在同一个写事务内保存主单、轮次快照、平台与商品明细、审核分工和通知记录。
- 条件更新把归属、允许状态、版本和删除标志纳入写操作，审核还核对提交轮次。检查影响行数。同一动作的主表、明细、快照和日志一起提交或回滚，外部网络调用放在本地写事务外。
- 拆分查询服务后，「我的提交」、平台政策和本人的审核记录仍先计数，越过末页直接返回空 `items` 和实际 `total`。正式提交沿用原有事务，将冻结快照写入本轮审核记录，商品明细每批最多写入 500 条。任一批写入行数与预期不符即整轮回滚。

### 启动与部署

| 对象 | 当前配置 |
| --- | --- |
| 开发机 | Node.js 22.12+、npm、JDK 17、Maven 3.8+。在项目根目录分别用两个 PowerShell 运行 `.\scripts\start-backend.ps1`、`.\scripts\start-frontend.ps1`。后端入口为 `PolicyApplication.main`，可在 `/doc.html`、`/v3/api-docs` 查看接口。 |
| 正常停后端 | 启动脚本先打包，再在当前终端直接运行 Java。按一次 `Ctrl+C`，或在部署环境向 Java 发送 `SIGTERM`。网页入口和飞书长连接停止受理新业务，后台调度结束当前批次，投递任务写回当前条目的回执。已开始的数据库事务按业务结果提交或回滚，随后连接池关闭。等 Java 进程退出后再停数据库或主机，服务管理器也须保留这段等待时间。 |
| 环境配置 | 新环境复制 `backend/.env.example` 为被 Git 忽略的 `backend/.env.local.properties`，已有本地配置保留原值。同名环境变量优先，修改后重启后端。新增变量同步样例、Spring 映射和消费代码。[样例](../../backend/.env.example) · [Spring 配置](../../backend/src/main/resources/application.yml) |
| HTTP 与代理 | Vite 默认从 `5173` 同源转发 `/api` 到后端。`SERVER_ADDRESS`、`SERVER_PORT` 默认 `127.0.0.1:8080`。同机代理可沿用此地址，容器按网络调整监听。调用外部服务共用的 `HTTP_CONNECT_TIMEOUT_SECONDS` 默认 5 秒（1 至 60）。 |
| 数据与附件 | `DB_URL`、`DB_USERNAME`、`DB_PASSWORD` 指向目标 MySQL。`POLICY_STORAGE_ROOT` 填稳定根目录，默认项目 `data`。其下 `attachments/<UUID>/` 同时保存 `content` 和 `metadata.json`。迁机时按同一备份时点恢复数据库与完整附件目录。 |

## 边界条件与冲突处理

| 现象 | 处理 |
| --- | --- |
| 点击工作台头像没有下拉菜单 | 在浏览器中检查顶栏的 `.workspace-user`。新版是带 `title="账号菜单"` 的 `button`。若仍是普通 `div`，对比该站点首页和本次构建的 `frontend/dist/index.html` 引用的入口脚本文件名，核对实际提供的前端版本。[工作台顶栏](../../frontend/src/layouts/components/WorkspaceTopbar.vue) |
| 收到错误响应 | `GlobalExceptionHandler` 返回 `{code,message}` 和 `Cache-Control: no-store`。400 核对字段，401 重新登录，403 核对身份、来源或权限，404 核对资源，409 保留输入并按业务错误码处理，502 排查上游，503 核对配置与存储。初次探测会话的 401 由登录页处理。 |
| 随单缩期预览要求重提，或采购确认通过时收到 `409 POLICY_RECONFIRM_REQUIRED` 或 `409 POLICY_NO_EFFECTIVE_PERIOD` | 弹窗显示单号、轮次和原因，焦点落在「返回详情」。返回后本轮仍待审，可点「去驳回」继续。驳回表单保留已填意见，连续点「确认驳回」只提交一次 `REJECT`。[终审弹窗用例](../../frontend/tests/components/AdminPolicyApproval.test.js) · [随单预览用例](../../frontend/tests/components/PolicyReviewClosurePreview.test.js) |
| 写请求的响应正文读不完整 | 已收到 HTTP 409 时，按冲突保留输入并重读原记录。申请提交或采购终审收到 2xx 但回执无法解析或与原单、轮次、版本不符时，按结果待核对处理。[请求层用例](../../frontend/tests/unit/request.test.js) |
| 接口报 500 | 对 `INTERNAL_ERROR`，从响应头复制 `X-Request-Id`，按同一编号查后端 ERROR 日志中的异常类型和代码位置。凭证、Cookie、签名、授权码、请求正文和完整上游响应不进入日志。 |
| 写入超时或结果未知 | 保留输入，先查业务记录或投递回执。已有草稿再次保存时，若已确认上次写入成功且本页内容与草稿一致，直接结束重试。接口已有幂等编号时复用原编号，避免重复写入。 |
| 关闭页面或重启服务 | 关闭客户端只停止页面轮询。已受理的导入、清洗和投递由常驻后端处理，依赖宿主机、数据库和上游服务可用。重启后按开关、持久化状态、断点和租约领取任务；暂停或结束的任务按其业务状态处理。 |
