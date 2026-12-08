# 吉客云商品只读对接

## 业务场景与目标

采购在 ERP 发起商品导入，后台按一个账套、一个品牌拉取当前 SKU 原文。凭证、签名与续拉游标由后端持有。任务结束后，采购可另行发起清洗。新建的标准商品统一为「待上架」，由管理员或负责该品牌的采购在商品中心批量上架后供政策选品使用。内部 API、原始 SKU 与标准商品 ID 的映射见[商品目录手册](../architecture/catalog.md)。

## 数据模型与接口定义

服务端向 `https://open.jackyun.com/open/openapi/do` 发起表单 POST，`method=erp-goods.goods.sku.search`、`version=v1.0`、`contenttype=json`。`timestamp` 用北京时间 `yyyy-MM-dd HH:mm:ss`。按键排序后使用原始 `bizcontent` 签名，再编码表单。ISV 的 `token` 在签名后加入。[请求与解析](../../backend/src/main/java/com/company/policy/service/impl/JackyunGoodsServiceImpl.java) · [签名](../../backend/src/main/java/com/company/policy/support/jackyun/JackyunRequestSigner.java)

| `bizcontent` | 当前协议 |
| --- | --- |
| 分区与分页 | `brandName` 精确取 `OPPO手机` 或 `一加手机`。`isIncludeBlockup=1` 保留停用来源。`pageIndex=0`，`pageSize` 为 1–50，导入任务每页 50。每个品牌与查询阶段的 `lastMaxId` 从数字 0 开始，下一页使用上一页末条 `skuId`。短页仍需续拉，空页才结束该阶段 |
| 查询范围 | `FULL` 不传时间。`CREATED` 传 `startDate/endDate`。`MODIFIED` 先按 `startDateModifiedGoods/endDateModifiedGoods` 查货品修改，再从 0 按 `startDateModifiedSku/endDateModifiedSku` 查 SKU 修改。按日取北京时间当天 00:00:00 至 23:59:59 |
| `cols` 白名单 | 原文 `goodsName,goodsNo,skuName,cateName,goodsField4,goodsField1,goodsField5,cateFullName`。分区和标识 `brandName,skuId`。修改时间 `gmtModified,goodsGmtModified` 为 Unix 毫秒。状态 `isBlockup,isPackageGood` 取 0、1 或空 |
| 响应 | HTTP 200 且业务 `code` 为整数 200。`result.data` 接受数组、单条对象或显式 null（空页）。每条的品牌必须等于请求值，`skuId` 接受 JSON 整数或十进制文本，须为可存入 Java `long` 的正整数，并从传入游标起严格递增。修改日查询还需核对本阶段对应的修改时间属于指定日期 |

### 后端配置

默认值与范围来自公开配置样例和校验代码。环境变量注入、修改后重启及通用连接超时见[开发与运行](../workflows/development.md)。[配置样例](../../backend/.env.example) · [Spring 映射](../../backend/src/main/resources/application.yml) · [吉客云参数校验](../../backend/src/main/java/com/company/policy/common/config/JackyunProperties.java)

| 变量 | 默认值 | 用途与边界 |
| --- | --- | --- |
| `JACKYUN_APP_KEY`、`JACKYUN_APP_SECRET` | 空 | 两项均需填写才可导入。只通过环境变量或受忽略的本地配置提供 |
| `JACKYUN_TOKEN` | 空 | ISV 应用填商家授权 token，自研应用可留空 |
| `JACKYUN_SOURCE_KEY` | `jackyun` | 服务端账套标识，1–64 个英文字母、数字、下划线或连字符。有任务或来源后保持稳定 |
| `JACKYUN_IMPORT_INTERVAL_SECONDS` | 5 秒 | 上游分页请求间隔，允许 2–600 秒 |
| `JACKYUN_IMPORT_MAX_PAGES` | 2000 | 单任务最多读取页数，须为正整数。达到上限且仍需读取时任务暂停 |
| `JACKYUN_IMPORT_SCHEDULING_ENABLED`、`JACKYUN_CLEAN_SCHEDULING_ENABLED` | 均为 `true` | 分别控制导入和清洗执行器。设为 `false` 并重启后保留已保存任务，停止自动领取 |
| `JACKYUN_IMPORT_POLL_INTERVAL_MS`、`JACKYUN_CLEAN_POLL_INTERVAL_MS` | 均为 2000 毫秒 | 各执行器检查本地任务的间隔，允许 1000–60000 毫秒 |
| `JACKYUN_REQUEST_TIMEOUT_SECONDS` | 20 秒 | 吉客云单次请求超时，允许 1–60 秒 |

## 边界条件与冲突处理

- **分页暂存，整批入库。** 上游调用在数据库事务外执行。每页写入前核验任务版本、租约和执行者，在同一事务保存暂存原文、去重计数和新游标。确认最后一个阶段结束后，按原顺序一次事务更新正式来源和建档日证据，再清除暂存。发布中任一写入失败，正式来源整体回滚，任务可从已暂存的断点处理。跨阶段重复的 SKU 在本任务只计一个 `contentCount`，`readCount` 累计已读取并暂存的条次。[导入执行器](../../backend/src/main/java/com/company/policy/service/impl/GoodsSyncServiceImpl.java)
- **整批取消。** 取消成功会同时清除该任务的暂存并将 `contentCount` 归零。已成功批次的 SKU、建档日和映射保留。取消和最终入库争用同一任务锁，完成后收到的取消请求返回状态冲突。已取消或被接管的执行者丢弃迟到的上游响应。
- **原文重放与更新。** 同一 SKU 的任一已知修改时间较库中更早时，保留现有原文。内容相同只维护必要的任务引用和建档日证据。仅时间戳变化只更新来源时间。业务字段变更保存前后值并排入待清洗，人工已排除的来源保留排除。不同品牌或账套命中同一既有 SKU，分别记 `CATALOG_SKU_BRAND_CONFLICT`、`CATALOG_SKU_SOURCE_CONFLICT`，保留原关联。
- **来源纠错。** 清洗建档要求政策名 `goodsField1`、系列 `goodsField4`、分类名 `cateName` 和 SKU 名 `skuName` 齐全。政策名末尾可带大写 `A`。清洗时先取下该标记，再识别末尾配置，并用配置前的完整机型核对分类。例如「Find X9s Pro 12+256A」的分类应为「Find X9s Pro」，SKU 名应与「12+256」等值，入库机型为「Find X9s Pro（A）」。常规政策名「一加Ace5 至尊版 16+1T」的完整机型仍为「一加Ace5 至尊版」。系列直接取 `goodsField4`，例如「一加Ace系列」。机型、容量或系列归属核对失败时，ERP 保留导入原文和差异原因。来源方在吉客云修正后，采购重新导入该 SKU，再次发起清洗。[商品清洗规则](../architecture/catalog.md)
- **暂停与续跑。** 配置无效时，ERP 启动或续跑返回 `503 CATALOG_IMPORT_NOT_CONFIGURED`。上游 HTTP 429 记 `JACKYUN_RATE_LIMITED` 并暂停，按 `Retry-After` 至少冷却 300 秒，同时满足配置的请求间隔。上游 HTTP 异常、业务码非 200、响应格式不合法分别记 `JACKYUN_HTTP_ERROR`、`JACKYUN_BUSINESS_ERROR`、`JACKYUN_INVALID_RESPONSE`，通常至少冷却 60 秒。核对错误码后按原断点续跑。达到 `CATALOG_PAGE_LIMIT` 须先核对规模及页数限制。日志只记录本地任务编号与脱敏错误，不保存完整上游响应。
