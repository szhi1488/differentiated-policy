# 飞书登录、审核回调与通知投递

## 业务场景与目标

| 场景 | 从哪里办理 |
| --- | --- |
| 员工登录 ERP | 飞书客户端先恢复会话，必要时用 JS-SDK 免登。普通浏览器可在当前站点扫码或跳转网页授权，均从同一首页回调。 |
| 产品运营初审 | 在私聊卡上点通过或拒绝，ERP 校验操作者和当前轮次。采购从工作台进入 ERP 终审，退回由原申请人从「我的提交」办理。运营成功撤回时旧卡即时失去办理资格。已发送的消息和待办由投递队列更新或结办，发送回执仅作为投递证据。卡片、群通知和个人待办不嵌入业务跳转。[通知触发条件与收件人](../architecture/policy.md) |
| 政策群公告 | 终审通过用蓝色，开始执行用绿色，延期与截止提前用橙色，撤销用红色，到期用灰色。卡片加粗机型、容量、颜色及实际补贴条款。固定补贴展示每台金额，比例补贴展示申报比例、计算基数和每台补贴上限（元）。末尾按本次收件名单点名。随单终止计入新单的终审通过公告。[飞书卡片富文本](https://open.feishu.cn/document/feishu-cards/feishu-card-cardkit/components/markdown) |
| 同一业务群的另外两类通知 | 渠道平台的指定提交人变化时发「平台分工变更」，点名有效的交出人与接任人。商品导入异常暂停时点名批次发起人。[平台分工](../architecture/access.md#边界条件与冲突处理) · [商品导入](../architecture/catalog.md#边界条件与冲突处理) |
| 验收登录和回调 | 分别记录端内免登、网页授权、真实手机扫码确认后的工作台及刷新恢复。回调核对当前指派、处理结果和 ERP 轮次，实际送达核对飞书回执。真实手机扫码进入当前工作台、目标 MySQL 及正式部署配置仍待现场联调。 |

## 数据模型与接口定义

| 动作 | 接口与参数 |
| --- | --- |
| 恢复会话 | `GET /api/auth/session` 返回 `{user,expiresAt}`。服务端按 `(tenant_key,open_id)` 读 `user_info`，返回当前 `user.roleCodes`、`user.permissions`。新用户初始岗位为 `OPERATIONS`。 |
| 端内初始化 | `GET /api/feishu/config` 取 `appId,sdkEnabled`。向 `POST /api/feishu/js-sdk/signature` 传 `{url}`，只去掉 fragment，保留原始 query。`h5sdk.config` 成功且 `ready` 到达后再申请授权。 |
| 端内免登 | `POST /api/auth/challenge` 取 `state`，调用 `tt.requestAccess`。将 `{code,state}` 交给 `POST /api/auth/feishu/login`。仅当方法不存在或返回错误码 `103` 时兼容 `requestAuthCode`。 |
| 浏览器授权 | 先处理已有 OAuth 回调，再恢复会话。选择网页授权或扫码后，`POST /api/auth/feishu/browser/authorize` 返回 `authorizationUrl`。二维码使用 Passport 入口，仅接收当前 iframe 且来源为 `https://passport.feishu.cn` 的 `tmp_code`。两种方式都回到站点根路径 `/`，清除地址栏授权参数后向 `POST /api/auth/feishu/browser/login` 传 `{code,state}`。 |
| 退出登录 | 在工作台右上角点击头像、姓名或下拉箭头，在账号菜单中选择「退出登录」。登录页先显示「正在退出登录…」，收到 `POST /api/auth/logout` 的 204 回执后显示「已退出登录」。结果未确认时可点「重试退出」。重复退出仍返回 204，原会话再访问 `GET /api/auth/session` 返回 401。飞书客户端和外部浏览器各自持有 ERP 会话。 |
| 接收审核决定 | HTTP 模式用 `POST /callbacks/feishu/policy-review`，网关保留原始正文和飞书签名头。长连接模式由常驻后端主动连飞书，用同一应用订阅并发布 `card.action.trigger`。 |

### 政策群卡片的正文与投递

六种政策群卡均为单栏只读卡，保留 ERP 公告的完整正文和顺序。以 **OPPO Reno17 Pro 12GB+256GB 初雪白** 为例，平台和数量用常规字重，补贴条款整段加粗。叠加原单的机型配置和补贴条款也按相同方式加粗。

- 京东：**固定补贴 35.00 元**，数量 80 台
- 拼多多：**补贴比例 4.50%（计算基数：到手价），每台补贴上限 150.00 元**，数量 60 台

开始执行卡突出实际采用的平台，改期卡突出新截止，延期另加粗接续起点。撤销卡突出撤销追溯起点，到期卡在原有的一行提醒中突出结束原因和实际截止。叠加段加粗参与单号，只沿用旧单时突出「本次申请未在本段采用」。

群里保留的两张「政策已终止执行」分别来自两轮手工排版演示。正式投递时，随单终止的原单号和截止变更列在新单的「采购终审通过」卡内。

六种政策群卡片均通过 `POST /open-apis/im/v1/messages?receive_id_type=chat_id` 发送。`msg_type` 为 `interactive`，`content` 为包含 `"schema":"2.0"` 的 JSON 字符串。卡尾按去重的 `open_id` 点名，名单中有人未加入目标群时，系统在发送前拦下整张卡。[投递用例](../../backend/src/test/java/com/company/policy/service/impl/FeishuWorkflowClientTest.java)

### 飞书后台与 ERP 配置

| 用途 | 变量与填写规则 |
| --- | --- |
| 应用与企业 | `FEISHU_APP_ID`、`FEISHU_APP_SECRET`、`FEISHU_TENANT_KEY` 对应当前环境。只有服务端读取密钥。`FEISHU_REQUEST_TIMEOUT_SECONDS` 默认 10 秒（1 至 60）。 |
| 站点和会话 | 在飞书后台登记桌面和移动主页、H5 可信域名及带末尾 `/` 的首页重定向 URL。`FEISHU_ALLOWED_ORIGINS` 填实际 Origin，多个用英文逗号分隔，各项都不带路径与末尾斜线。`SESSION_COOKIE_SECURE` 在 HTTPS 时填 `true`，本地 HTTP 调试用 `false`。 |
| 审核回调 | `FEISHU_POLICY_CALLBACK_MODE` 默认 `http`，需配置 `FEISHU_CALLBACK_ENCRYPT_KEY` 和 `FEISHU_CALLBACK_VERIFICATION_TOKEN`。内网可用 `long_connection`，通过同一应用的 App ID 和 Secret 建立连接。 |
| 消息与个人待办 | 群投递使用 `FEISHU_POLICY_CHAT_ID`。`POLICY_REVIEW_DELIVERY_ENABLED` 默认 `false`。`POLICY_REVIEW_DELIVERY_POLL_MS` 设置一轮投递结束到下一轮开始的间隔，默认 3000 毫秒。回调接收与后台投递分别配置，送达以 `policy_review_delivery` 的实际回执为准。 |

开启后台投递后，每个 ERP 实例用一个专用线程发送审核卡、群通知和个人待办。商品导入或清洗运行期间也可领取通知。每轮逐条领取并处理最多 10 条到期记录，取空时立即结束本轮。[投递调度](../../backend/src/main/java/com/company/policy/common/config/PolicyDeliveryScheduling.java)

## 边界条件与冲突处理

- **登录和写请求。** `state` 绑定 Cookie、180 秒有效且只能消费一次。服务端核验企业与账号，完成用户落库后轮换 Session ID。用户 token 不下发前端、不持久化。`POLICY_SESSION` 设 HttpOnly、SameSite=Lax，闲置期限 30 分钟，绝对期限取 2 小时与上游 token 有效期的较短者。
- **退出后刷新或返回。** 退出成功后，浏览器在 `localStorage` 写入 `policy.auth.signed-out`。同源工作台标签页同步退出，刷新或返回时停在登录页，迟到的会话响应也会被忽略。手动登录成功后清除标记。禁用本地存储时，只有当前页面能记住退出状态。[会话与路由用例](../../frontend/tests/integration/App.test.js)
- **接口授权。** `/api/**` 默认核验会话，写请求还要求可信 `Origin` 和 `X-Policy-Request: 1`。前端按权限展示菜单，Service 核对当前资格及数据归属。停用账号或企业不符时拒绝访问。岗位或身份变化时重取权限、清理暂存表单和附件。新企业单独配置有效账号和管理员。
- **回调失败。** 核对工作台真实入口的 Origin、回调根路径、Cookie Secure 和同源代理。上次的 code/state 失效后重新授权。登录页本身打不开时，从受影响设备核对连通性、代理及 TUN 路由；保留来源与 state 校验。服务重启后，原内存会话需重新登录。

### 初审卡上的指定单品

原单按整组配置申报，提交时组内只有一件商品。新单指定同一件商品并叠加进入初审时，卡片的「手机配置」显示机型、容量和颜色。缺少颜色时显示商品编号。新单的申报数量留空时显示「数量未填写」，填 0 时显示「数量 0 台」。

ERP「我的初审记录」和采购终审群公告的「叠加政策」也显示该件商品。核对派单时，从各参与单的「审核记录」打开对应轮次的「查看内容」，比较整单选品。[按商品 ID 分流的规则与得物示例](../architecture/policy.md#边界条件与冲突处理)

### 补提后统筹人未收到提醒

1. 查本轮审核进度。运营提交时冻结统筹人，待审时由当前审核人接收办理通知。采购终审通过后，系统才为该轮登记发给统筹人的补提私聊。
2. 已获批时，在同一企业按 `P/{申请ID}/LATE_SUBMISSION/{提交轮次}` 查 `policy_review_delivery.notice_key`，核对 `delivery_status`、`last_error` 和 `receipt_id`。仍待投递时核对 `POLICY_REVIEW_DELIVERY_ENABLED`。投递失败时核对本轮 `lateSubmission.recipientId` 对应账号是否启用、是否仍有系统管理员岗位（`ADMIN`）和有效的飞书身份。
3. 首次投递时，若本轮统筹人已停用或已失去管理员岗位，该条私聊记为 `FAILED`。更换统筹人只影响此后首次提交或重新提交的补提轮次，已提交轮次仍以各自快照中的收件人为准。

### 发送结果未知时怎样重试

- 新发卡片（`SEND_CARD`）或群消息（`GROUP_MESSAGE`）距首次尝试须严格小于 55 分钟，创建待办（`CREATE_TASK`）须严格小于 4 分钟。首次尝试计入上限，同一投递最多尝试 5 次。
- 自动重试沿用原投递编号，实际收件人或群（`requestRecipient`）与请求内容摘要（`requestFingerprint`）必须与原请求一致。达到时间或次数上限、收件目标改变、请求摘要改变，任一情况发生且回执仍不确定时，保留 `UNKNOWN`，停止自动重发，按原投递记录核对飞书回执。
- 运营撤回后，已发邀请若暂缺回执，保留原投递记录并等待核实。取得原消息 ID 或任务 GUID 后，继续更新原卡片或结办原待办。人工核对及补记使用[撤回投递回执核对脚本](../sql/reconcile_withdrawn_delivery.sql)。
- 更新已发卡片（`UPDATE_CARD`）用原消息 ID，结办已有待办（`CLOSE_TASK`）用原任务 GUID。这两类按原对象处理的动作不受上述创建时限约束。

### 多实例暂停与恢复

1. **暂停外发。** 将共享该投递队列的所有实例设为 `POLICY_REVIEW_DELIVERY_ENABLED=false` 并重启，保持 ERP 和既有卡片回调在线。核对暂停前已发出的请求及回执，保留队列记录。新卡、卡面更新、群通知和待办留待恢复；已发且当前轮次与指派仍有效的初审卡可以继续办理。
2. **恢复外发。** 先核对所有投递实例的软件版本一致，再核对企业、目标群、在途记录的飞书回执，以及当前政策轮次、指派和收件人资格。确认后设置 `POLICY_REVIEW_DELIVERY_ENABLED=true` 并重启。后台按当前有效期恢复调度，发送前复核适用条件。

开关本身不授权发送测试消息。[工程运行](../workflows/development.md)
