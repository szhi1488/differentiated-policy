-- 用途：在阿里云公司库创建 ERP 政策补贴明细接收表，供计算服务只读查询。
-- 1. 在 Navicat 选中公司 ods 库，确认 MySQL 8.0.16+、账号有 CREATE 权限、下方表名尚未使用。
--    可先单独执行 SELECT DATABASE(), VERSION(); 核对库名和版本。
-- 2. 执行下方 CREATE TABLE。预期新建一张 23 个业务列的 InnoDB 空表。
--    字段、业务唯一键、查询索引和校验规则与 ERP 的 policy_subsidy_detail 一致。

CREATE TABLE ods_erp_differential_policy_subsidy_detail (
  政策编号       VARCHAR(32)   NOT NULL COMMENT '对外政策单号，同一编号可有多个时段和适用范围',
  政策名         VARCHAR(1024) NOT NULL COMMENT '公司 BI 的机型配置分类原名',
  商品名称       VARCHAR(512)  NOT NULL DEFAULT '' COMMENT '配置通用留空，指定和排除填写公司完整商品名称',
  品牌           VARCHAR(50)   NOT NULL COMMENT '获批商品快照的品牌',
  系列           VARCHAR(64)   NOT NULL COMMENT '获批商品快照的系列',
  型号           VARCHAR(100)  NOT NULL COMMENT '获批商品快照的型号',
  适用范围       ENUM('配置通用','指定商品','通用排除') NOT NULL,
  开始时间       DATETIME(0)   NOT NULL COMMENT '实际采用开始时间，北京时间，含本秒',
  截止时间       DATETIME(0)   NOT NULL COMMENT '实际采用截止时间，北京时间，含本秒',
  渠道           ENUM('零售补贴','百亿补贴') NOT NULL,
  平台           VARCHAR(32)   NOT NULL COMMENT '公司业务名称，例如快手、拼多多',
  核销类型       ENUM('销售','激活') DEFAULT NULL COMMENT '零售必填销售或激活，排除行沿用被排除原单；百亿为 NULL',
  补贴方式       ENUM('固定金额','比例') DEFAULT NULL,
  固定金额元     DECIMAL(10,2) DEFAULT NULL,
  补贴比例       DECIMAL(5,2)  DEFAULT NULL COMMENT '申报百分数原值，10 表示 10%，每台按对应计算基数计算到分，再与补贴上限元取较小值',
  计算基数       ENUM('零售价','政策价','到手价','地补实际','商家配控') DEFAULT NULL,
  补贴上限元     DECIMAL(10,2) DEFAULT NULL COMMENT '比例条款的每台补贴上限，非负，可为 0。固定金额和通用排除行填 NULL',
  适用国补       TINYINT       DEFAULT NULL COMMENT '零售 1 适用、0 不适用。国补、地补、自补均为 0 表示无，仅匹配无补贴场景的订单',
  适用地补       TINYINT       DEFAULT NULL,
  适用自补       TINYINT       DEFAULT NULL,
  是否预估       TINYINT       DEFAULT NULL COMMENT '零售 1 是、0 否',
  平台申报数量   INT           DEFAULT NULL COMMENT '指定商品可填，0 表示申报数量为零，空值表示未提供',
  是否为内容场   TINYINT       DEFAULT NULL COMMENT '获批零售整单标记，1 是、0 否，通用排除沿用原单。百亿为 NULL',

  -- 对完整业务名称做表达式唯一索引，长名称可完整保留，表格里只显示上面的业务列。
  UNIQUE KEY uq_policy_scope (
    政策编号, 渠道, 平台, 适用范围, 开始时间,
    (CAST(SHA2(RTRIM(政策名), 256) AS CHAR(64) CHARACTER SET ascii)),
    (CAST(SHA2(RTRIM(商品名称), 256) AS CHAR(64) CHARACTER SET ascii)),
    品牌, 系列, 型号
  ),
  KEY ix_bi_lookup (政策名(100), 渠道, 平台, 开始时间, 截止时间),

  CONSTRAINT ck_ods_erp_differential_policy_subsidy_detail_dimensions CHECK (
    REGEXP_LIKE(品牌, '[^[:space:]]') AND REGEXP_LIKE(系列, '[^[:space:]]') AND REGEXP_LIKE(型号, '[^[:space:]]')
  ),
  CONSTRAINT ck_ods_erp_differential_policy_subsidy_detail_identity CHECK (
    CHAR_LENGTH(TRIM(政策编号)) > 0 AND CHAR_LENGTH(TRIM(政策名)) > 0
    AND CHAR_LENGTH(TRIM(平台)) > 0 AND 开始时间 <= 截止时间
    AND ((适用范围 = '配置通用' AND OCTET_LENGTH(商品名称) = 0)
      OR (适用范围 IN ('指定商品','通用排除') AND CHAR_LENGTH(TRIM(商品名称)) > 0))
  ),
  CONSTRAINT ck_ods_erp_differential_policy_subsidy_detail_subsidy CHECK (
    (适用范围 = '通用排除' AND 补贴方式 IS NULL AND 固定金额元 IS NULL AND 补贴比例 IS NULL
      AND 计算基数 IS NULL AND 补贴上限元 IS NULL)
    OR (适用范围 <> '通用排除' AND 补贴方式 IS NOT NULL AND (
      (补贴方式 = '固定金额' AND 固定金额元 IS NOT NULL AND 固定金额元 >= 0
        AND 补贴比例 IS NULL AND 计算基数 IS NULL AND 补贴上限元 IS NULL)
      OR (补贴方式 = '比例' AND 固定金额元 IS NULL
        AND 补贴比例 IS NOT NULL AND 补贴比例 >= 0 AND 计算基数 IS NOT NULL
        AND 补贴上限元 IS NOT NULL AND 补贴上限元 >= 0)
    ))
  ),
  CONSTRAINT ck_ods_erp_differential_policy_subsidy_detail_verification CHECK (
    (
      (渠道 = '零售补贴'
        AND 核销类型 IS NOT NULL AND 核销类型 IN ('销售','激活')
        AND 是否为内容场 IS NOT NULL AND 是否为内容场 IN (0,1))
      OR (渠道 = '百亿补贴'
        AND 核销类型 IS NULL AND 是否为内容场 IS NULL
        AND 平台 <> '云联通')
    )
    AND (
      ((适用范围 = '通用排除' OR 渠道 = '百亿补贴')
        AND 适用国补 IS NULL AND 适用地补 IS NULL AND 适用自补 IS NULL AND 是否预估 IS NULL)
      OR (适用范围 <> '通用排除' AND 渠道 = '零售补贴'
        AND 适用国补 IS NOT NULL AND 适用国补 IN (0,1) AND 适用地补 IS NOT NULL AND 适用地补 IN (0,1)
        AND 适用自补 IS NOT NULL AND 适用自补 IN (0,1)
        AND 是否预估 IS NOT NULL AND 是否预估 IN (0,1))
    )
  ),
  CONSTRAINT ck_ods_erp_differential_policy_subsidy_detail_quantity CHECK (平台申报数量 IS NULL OR (适用范围 = '指定商品' AND 平台申报数量 >= 0))
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='财经 BI 政策补贴明细，记录获批政策实际采用的平台、商品、时段和补贴条款';

-- 联调时可在 Navicat 单独执行下面的查询（去掉行首注释）。
-- SHOW CREATE TABLE ods_erp_differential_policy_subsidy_detail;
-- SHOW FULL COLUMNS FROM ods_erp_differential_policy_subsidy_detail;
-- 3. 为 ERP 上传账号开通本表 SELECT、INSERT、DELETE，计算服务账号只需 SELECT。
--    配置接收库并启用 ERP 上传后，选择一个实际获批单号，分别在两端核对 23 列明细。
-- SELECT * FROM ods_erp_differential_policy_subsidy_detail
-- WHERE 政策编号 = 'ZC-000004' ORDER BY 开始时间, 截止时间, 平台, 适用范围, 商品名称;
-- 4. 在 ERP 连续办理两次改期，接收库应反映最后一次生效的截止秒。撤销时核对原单及恢复的旧单。
--    并发核对时用一条 SELECT 同时查询相关单号，单次查询应只见提交前或提交后的整组明细。
-- 5. 接收表有代表性数据后检查执行计划，按单号查询的候选索引应包含 uq_policy_scope。
-- EXPLAIN SELECT * FROM ods_erp_differential_policy_subsidy_detail WHERE 政策编号 = 'ZC-000004';
