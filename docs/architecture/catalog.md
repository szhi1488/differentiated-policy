# 商品导入、清洗与标准目录

## 业务场景与目标

1. 空库首次导入，管理员先在「商品中心 → 数据字典」按吉客云原名添加要导入的品牌（`OPPO手机` 或 `一加手机`），再到「系统管理 → 政策审核设置」指定该品牌的采购。两个品牌都导入时须由不同采购负责。采购在「源商品库 → 导入商品」选择品牌，全量或按建档日导入吉客云原文。采购商品中心也有同一入口。每个任务只导入一个品牌，可在「查看进度」核对已读取条数和暂存的去重 SKU 数。
2. 导入任务成功且有商品入库后，采购可点「去清洗」带入当前品牌。按建档日导入时也会带入相同日期。在「商品清洗与识别」点「开始清洗」，弹窗默认选「指定建档日期」。选定日期后核对本次待清洗数，再确认启动。也可手动选择「该品牌全部已入库商品」。首页可查看运行任务的进度，提交结果待确认时会打开清洗记录供核对。常规商品归类证据一致时自动建档。归类字段缺失、政策名无法唯一拆分或核对不一致时，在「待处理」中点「查看差异」，到吉客云修正后重新导入。颜色不明确或已有映射发生变化时，由采购复核。命中直接排除词的商品自动排除，技术错误按条重试。
3. 管理员在「商品中心」维护公司标准目录。采购可查看本人负责品牌的商品并批量调整其销售状态，申请人按配置选择具体在售商品。政策以标准商品 `goodsId` 确定范围，同型号、容量、颜色的不同原始 SKU 各有商品 ID。[岗位和品牌分工](access.md)

## 数据模型与接口定义

| 数据 | 主键、关联与业务字段 |
| --- | --- |
| 导入与原文 | `goods_sync_job` 保存品牌、阶段和 `last_max_id`。分页原文写入 `goods_sync_stage_item`。全批成功后，吉客云 `skuId` 以十进制字符串写入公司内唯一的 `source_goods_item.sku_id`。本地 `source_goods_item.id` 用于清洗和审核。货号 `goodsNo` 可重复 |
| 导入记录 | `catalog_operation_log` 保存来源变更前后值、导入操作和建档日命中。列表 `createdDate` 只取按建档日导入的命中证据，未命中为空。`gmtModified`、`goodsGmtModified` 分别是 SKU 和货品修改时间，返回 Unix 毫秒 |
| 清洗 | `catalog_clean_job` 保存范围和租约，`catalog_clean_job_item(job_id,source_id,source_version,outcome)` 冻结成员与本轮结果。来源行 `clean_status` 表示本次尝试，`mapping_status`（`UNMAPPED`、`MAPPED`、`EXCLUDED`）与 `goods_id` 表示当前有效映射 |
| 标准目录 | `brand → series → spu`（完整机型）。`goods` 保存 `spu_id,ram,rom,color_id`，颜色取 `color_dict`。已映射来源的 `source_goods_item.goods_id` 唯一，`goods.sku_id` 为可空、非空唯一的 `VARCHAR(19)` ASCII。商品与任务表均为公司共用 |
| 商品配置 | 源商品保留吉客云整段 `skuName`。标准商品将从政策名拆出且与 `skuName` 核对通过的配置分别写入 `ram` 和 `rom`，如 `16+1T` 记为 `16GB`、`1024GB`。政策选品和机型补贴查询按配置归组，两渠道都按实际平台和标准商品 `goodsId` 判断是否叠加 |
| 名称、状态 | 来源商品建档及复用自身商品时，`goodsName → goods.goods_name`（512 字），`goodsField1 → goods.policy_name`（1024 字），原文保留空格和全半角。来源政策名须通过清洗校验才能建档。手工商品建档时可暂缺政策名，管理员可在商品编辑页补齐财经使用的机型配置原名。采购终审通过时每个选中商品都须有政策名，该轮冻结后可按原名对账。销售 `status` 为 1 在售、2 待上架、3 已下架、4 已停产或 NULL 未知 |

商品、来源与任务 ID 在 JSON 中用字符串传输。新增或修改商品时，品牌、系列和颜色 ID 同样传字符串，批量选品的 ID 数组形如 `["123","124"]`。商品和来源列表返回 `items`、`total`。页码 `page` 从 1 开始，`size` 为 1 至 100。超过末页时 `items` 为空数组，`total` 仍是当前筛选下的总数。

| HTTP 接口 | 调用契约 |
| --- | --- |
| `GET /api/admin/catalog/source-brands`，`GET /api/admin/goods-sync/jobs` | 品牌列表需 `catalog.import` 或 `catalog.clean`，返回 `brandNames`。任务列表需 `catalog.import`，返回可见品牌的 `configured,jobs[]` |
| `POST /api/admin/goods-sync/jobs` | `brandName,idempotencyKey`（小写 UUID），`mode` 默认 `FULL`。按日 `CREATED`、`MODIFIED` 必传 `date`（北京时间 `YYYY-MM-DD`），受理返回 202。页面提供全量、按建档日，按修改日由接口发起 |
| `POST /api/admin/goods-sync/jobs/{id}/resume`、`POST /api/admin/goods-sync/jobs/{id}/cancel` | 传确认时的 `recordVersion`。后台领取和暂存分页沿用该版本，暂停、继续、取消或成功入库时版本递增。排队、运行、暂停的导入均可取消，成功后状态为 `CANCELLED`。用同一次成功请求的版本或已取消任务的当前版本重试，返回该任务。取消已入库的任务或使用其他过期版本时返回 `409 CATALOG_JOB_CHANGED`。仅暂停的任务可以续跑，且须配置可用、冷却结束、未达页数上限。 |
| `GET /api/admin/source-goods`，`GET /api/admin/source-goods/{id}` | 列表需 `catalog.import`，按 `brandName,createdDate,keyword,page,size` 查原文。`keyword` 匹配货品名称（`goodsName`）或货号（`goodsNo`）的任意连续片段，忽略字母大小写，最多 128 字符。单条详情需 `catalog.clean`，可核对 `original,candidate,mappingStatus,goodsId` 和最近审核人 |
| `GET /api/admin/catalog/cleaning/preview`，`POST /api/admin/catalog/cleaning/jobs` | 需 `catalog.clean`。预览传 `brandName,createdDate?,includeReviews,keyword,page,size`。确认传品牌、日期、`includeReviews,expectedTotal,requestKey`，受理返回 202。使用预览的 `eligible` 作为 `expectedTotal`，关键词只影响预览行和 `total` |
| `GET /api/admin/catalog/cleaning/jobs`、`GET /api/admin/catalog/cleaning/jobs/active`、`GET /api/admin/catalog/cleaning/jobs/{id}` | 历史、当前、指定任务。无可见运行任务时 `active` 返回 204。任务状态 `RUNNING,COMPLETED,PARTIAL,FAILED`。`REVIEW_REQUIRED` 计为已分流。全员技术失败为 `FAILED`，部分技术失败或有成员跳过为 `PARTIAL` |
| `GET /api/admin/catalog/cleaning/results` | `brandName,createdDate,unknownDate,keyword,status,page,size`。日期与 `unknownDate=true` 互斥。结果页签支持 `PENDING,PASSED,REVIEW_REQUIRED,ERROR,EXCLUDED`，`PASSED` 合并自动和人工通过 |
| `POST /api/admin/source-goods/{id}/review`、`POST /api/admin/source-goods/{id}/clean-retry` | 审核传 `recordVersion,decision`。通过用 `APPROVE` 并传 `target:{seriesName,modelName,spec,colorName}`。前三项须与来源原文解析结果一致，颜色由审核人确认。候选为 `CORRECT_SOURCE` 时，须先在吉客云修正并重新导入清洗。审核不通过用 `EXCLUDE`，免填原因。技术失败重试传 `recordVersion,requestKey`，仅处理 `ERROR` 且来源最近的导入任务已 `SUCCEEDED` |
| `GET /api/admin/catalog/goods`、`GET /api/admin/catalog/goods/summary`、`GET /api/admin/catalog/goods/{id}` | 列表按 `brandName,seriesId,spuId,ram,rom,status,keyword,page,size`，RAM 与 ROM 成对传。公司目录维护权为 `catalog.manage`，采购凭 `catalog.import` 读本人品牌。列表与详情的 `policyName` 为空或全空白时显示「—」 |
| `POST /api/admin/catalog/goods`、`PUT /api/admin/catalog/goods/{id}`、`DELETE /api/admin/catalog/goods/{id}` | 新增填 `name,brandId,seriesId,modelName,ram,rom,colorId,status`。编辑先读详情，再传 `{expectedVersion,product}`，版本取详情的 `editVersion`（64 个小写十六进制字符）。删除成功或商品已不存在均返回 204 |
| `POST /api/admin/catalog/goods/status-batch/preview` | 持 `catalog.manage` 的人员可预览全公司目录。启用的采购岗位凭 `catalog.import` 可预览本人当前负责的品牌。整系列用 `SERIES`，按机型用 `MODEL` 并传完整 `modelName`。两者均传 `brandName,seriesId,toStatus`，可加 `fromStatus` 及 `excludedGoodsIds`，被剔除的商品须在本次范围内。指定商品用 `GOODS`，只传 `scopeType,goodsIds,toStatus`，`goodsIds` 为一个或多个标准商品 ID 字符串。服务端逐件检查品牌范围，任一商品不可操作时整次请求失败。返回匹配数 `matchedCount`、实际需修改数 `changeCount` 和范围版本 `scopeVersion`。 |
| `PUT /api/admin/catalog/goods/status-batch` | 提交相同条件，另传 `expectedVersion`（取预览的 `scopeVersion`）。服务端提交时再次核对品牌分工，品牌已改派或撤销时拒绝写入。成功返回 `changedCount`。预览范围或匹配商品的状态已变化时，返回 `409 CATALOG_GOODS_BATCH_CHANGED`，页面保留选择，再次点击「确认修改」时重新核对。 |
| `GET /api/admin/catalog/dictionary`、`POST /api/admin/catalog/dictionary/{type}`、`PUT /api/admin/catalog/dictionary/{type}/{id}`、`DELETE /api/admin/catalog/dictionary/{type}/{id}` | `type` 为 `brand,series,color`。新增系列传 `parentId`。改名在请求体传 `name,expectedName`，删除在查询参数传 `expectedName` |

申请人选品时，`GET /api/catalog/options` 的 `level` 指定本次读取的在售目录层级（`BRANDS`、`SERIES`、`MODELS` 或 `CONFIGURATIONS`），数据库按传入的 `brandId`、`seriesId`、`spuId` 筛选。空白申请首次打开只读品牌，选择上一级或直接展开下拉框时再读所需层级。同一张申请重开弹窗或切回相同范围会复用已读取的选项。

响应含 `brands`、`series`、`models`、`configurations` 四个数组，仅填充请求的层级。省略 `level` 时优先按 `spuId` 返回配置，其次按 `seriesId` 返回机型，再按 `brandId` 返回系列。四个参数都省略时返回品牌。

`GET /api/catalog/goods` 每次打开重新分页读取在售商品。普通卡选择配置时取齐该范围全部在售 `goodsId`。若所选配置已无在售商品，或全选时发现新增在售配置，弹窗会刷新选项并提示重新勾选。指定卡选择单件。容量使用成对的 `ram,rom` 或重复的 `configuration`（如 `101/16GB/512GB`）。机型补贴查询另用 `GET /api/catalog/subsidy-options` 读取可见范围内各销售状态的机型与配置。

## 边界条件与冲突处理

- **导入幂等。** 同一账套最多一个活动导入任务，暂停也占位。同一发起人使用同一个 `idempotencyKey` 重放相同品牌、模式和日期时取回原任务，参数或发起人不同返回 `409 CATALOG_IDEMPOTENCY_CONFLICT`。上游分页、去重与冷却规则见[吉客云只读对接](../integrations/jackyun.md)。
- **取消导入。** 开始前点「取消」可退出范围选择。受理后点「关闭」会让任务继续在后台运行。点「取消导入」并确认后，该任务整批作废，已暂存的新增 SKU、旧 SKU 的更新及建档日均不进入源商品库。已成功批次的来源、清洗映射和销售状态保留。在途响应也不会写回。取消后的入库数为 0，已读取条数留作任务记录。如需再导入，重新发起一次任务。确认期间若任务暂停或被继续，核对最新进度后再次确认。任务已成功入库时，进度窗显示入库结果。
- **清洗页面。** 采购从侧栏「商品 → 源商品库」打开来源列表。清洗弹窗带入结果列表已应用的品牌和指定建档日期。按「指定建档日期」清洗时，选好品牌和日期才会加载预览。[清洗页面用例](../../frontend/tests/components/CatalogCleaningPage.test.js)
- **人工审核结果待核对。** 遇到版本冲突或未收到与本条来源、审核决定相符的回执时，点「重新读取候选」。同一来源仍待审核时，弹窗保留手填颜色，核对后可再次提交。已处理的来源只展示结果，切换到另一条来源时显示该条候选颜色。[审核弹窗用例](../../frontend/tests/components/CatalogCleaningDetailDialog.test.js)
- **清洗范围。** 只选最近一次正式导入已成功的待清洗 SKU。省略 `createdDate` 可含建档日未知，`includeReviews=true` 可加未映射的待审 SKU。实际数量变化返回 409 `CATALOG_CLEAN_SCOPE_CHANGED`。同键同范围复用原任务，同键不同范围返回 `409 CATALOG_CLEAN_REQUEST_CONFLICT`。不同键但相同范围正在运行时复用该任务，同账套已有其他范围在运行时返回 `409 CATALOG_CLEAN_ACTIVE`。执行时校验租约与 `source_version`，来源变化记 `SKIPPED`，按本轮成员统计。
- **排除。** 分别检查 `goodsName,goodsNo,skuName,cateName,cateFullName,goodsField1,goodsField4,goodsField5`，任一字段包含连续的「工厂代发」「简易演示样机」「全套演示样机」即 `EXCLUDED`。货品编号（`goodsNo`）或货品名称（`goodsName`）去除末尾空白后，以大写 `FIS` 结尾的也直接排除。例如货号 `A11-FIS` 会被排除，`A11-FIS-01` 继续按其他规则清洗。分类名称（`cateName`）去除首尾空白后等于「组合装」时，直接记为「已排除」。候选证据记录命中的字段和值。未命中直接排除规则时，停用、带组合商品标记或命中排除分类的商品交人工审核，例如分类名为「手机组合装」或仅分类路径含「组合装」。
  - 后端先执行直接排除规则，再校验机型和配置。`cateName` 完整匹配「组合装」时，即使政策名或 SKU 名缺失，清洗结果也是「已排除」。
  - 已在「待处理」且尚未建立映射的组合装，采购可在「开始清洗」中勾选「同时重新识别未建立映射的待审商品」。清洗完成后，在「已排除」页签按货号核对结果。
- **归类与校验。** 系列只取 `goodsField4`。所有品牌、系列都从政策名 `goodsField1` 拆出配置。政策名末尾如有大写 `A`，先取下这个标记再拆配置。配置之前的全部文字（含数字、括号、联名名称和任意后缀）是与分类 `cateName` 核对的完整机型，`skuName` 须与配置等值，四个字段均必填。例如「一加Ace5 至尊版 16+256」对应机型「一加Ace5 至尊版」、配置「16+256」。同一品牌内，一个完整机型归属一个系列。「一加Ace5」与「一加Ace5 至尊版」分别建档。「清风蓝」「幻影黑」等颜色取自商品名，各来源 SKU 分别建为商品，初始为待上架。[识别逻辑](../../backend/src/main/java/com/company/policy/support/catalog/CatalogCleaningRule.java)
- **政策名末尾的 A。** 「Find X9s Pro 12+256A」和「Find X9s Pro 12+256」的来源分类都是「Find X9s Pro」，SKU 名都是「12+256」。前者在商品库的机型是「Find X9s Pro（A）」，后者是「Find X9s Pro」。只看政策名去除首尾空白后的最后一个字符，半角 `A` 和全角 `Ａ` 均有效。商品名和政策名按来源原文保存。
  - 若 SKU 名也填成 `12+256A`，清洗结果为「待吉客云修正」。来源方将 SKU 名改为 `12+256` 后，采购重新导入并清洗。
  - 原文正确、仍待审且尚未建立映射的商品，可在「开始清洗」中勾选「同时重新识别未建立映射的待审商品」。如需人工确认颜色，审核时沿用候选机型 `Find X9s Pro（A）`。
- **源数据错误与人工审核。** 归类字段缺失、政策名无法唯一拆分、机型或配置核对有差异，或同品牌完整机型与目录的归属系列冲突时，清洗结果显示「待吉客云修正」（`REVIEW_REQUIRED`，建议操作 `CORRECT_SOURCE`）。采购可查看字段原文及原因，请来源方修正吉客云数据，再导入并发起清洗。例如政策机型是「一加Ace5 至尊版」而分类只填「一加Ace5」，或者政策配置为「16+256」而 SKU 名填「12+256」，均须回吉客云修正。颜色歧义和既有映射变化可由采购复核。审核时服务端按当前原文重新计算归类，保留已办记录的历史结果。
- **来源商品上架。** 吉客云来源经自动清洗或人工审核新建标准商品时，销售状态为「待上架」（`status=2`）。管理员或负责该品牌的采购可在商品中心批量将其改为「在售」（`status=1`），之后申请人即可选用。重新导入并清洗同一映射时保留已设置的销售状态，状态为空时补为「待上架」。
- **批量改状态。** 在「商品中心 → 批量改状态」的大弹窗中，品牌、系列、机型、当前状态和关键词共同筛选同一张商品表。可以逐件勾选、全选本页，或将全部搜索结果加入清单。选「整个系列」或「整个机型」覆盖全部分页，还可在表中取消个别商品。主列表已勾选的商品自动带入，「查看已选」可复核逐件选择的清单。目标状态在顶部收缩栏内设置。收起后栏头显示所选目标状态。管理员可选择任一目录品牌，采购可操作当前分配给自己的品牌。同一系列内，机型按标准机型全名匹配，包含该完整机型下的全部配置和颜色。例如按「一加Ace5」批量上架时，「一加Ace5 至尊版」属于另一个机型。范围覆盖所有分页。上架一批新品时，把当前状态选为「待上架」、目标选为「在售」，然后点击「确认修改」。系统自动核对最新范围，二次确认框显示实际要修改的件数和目标状态。点「确定修改」后统一写入，或点「返回调整」保留选择。已处于目标状态的商品自动跳过；没有需要修改的商品时，页面直接提示。
- **跨页选择。** 逐件勾选时，翻页或重新搜索会保留已选商品。「加入全部匹配」将各页命中的商品并入清单，按商品 ID 去重。点「选整个系列」或「选整个机型」会用当前筛选范围替换原清单，之后仍可逐件取消勾选。
- **来源映射。** 新建或复用自身商品时沿用原 `skuId`。原名缺失或全空白须在吉客云补全并重新导入。重识别保护人工映射，普通待审结果保留旧有效映射。人工确认改配时，在同一事务把 `source_goods_item.goods_id` 切到新商品，先将旧商品的 `sku_id` 置空，再把原始 SKU 写入新商品。直接排除或人工排除时解除原关联并释放旧商品 SKU。改配与排除均保留旧商品及历轮政策引用。人工排除受保护，自动排除后原文变化可重洗。自动建档、来源映射和本轮结果同事务提交，人工办理记录实际审核人、时间、结果。
- **手工商品与引用。** 新增使用已有品牌、系列、颜色。默认选待上架，原始 SKU、货号、来源映射留空。`1T` 与 `1024GB` 统一存 `1024GB`。手工商品按完整机型、RAM、ROM、颜色防重，重复返回 409。映射来源锁定品牌，`policy_goods_detail.goods_id` 引用锁定完整机型、容量和颜色。仅无来源、未引用商品可永久删除。已引用字典禁止改名或删除。删除空系列时，在同一事务清理其无引用机型。版本冲突保留编辑内容，重读后再保存。
- **页面与后台。** 后端执行器独立于页面。源商品库在排队或运行时每次查完等 4 秒。暂停只在弹窗等冷却期间查。清洗页运行时查完等 2.5 秒。任务结束刷新结果并停止，切回可见页核对一次。隐藏或卸载取消在途状态查询和定时器。导入异常暂停时，群通知按批次和暂停版本登记，点名发起人。已续跑的旧暂停失效。清洗结果在清洗页处理，不触发群通知。
