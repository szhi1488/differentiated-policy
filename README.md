# 差异化政策管理系统

面向单一飞书企业的内部 ERP，覆盖政策申请、按轮审核、机型补贴查询与公司商品目录。项目处于开发阶段。开发规则见 [AGENTS.md](AGENTS.md)，角色权限、接口与数据关系见[项目手册](docs/README.md)。

## 本地启动

1. 安装 Node.js 22.12+、npm、JDK 17、Maven 3.8+。首次整库安装在 Navicat 新建并选中 ERP 自有的 MySQL 8.0.16+ 空库，完整执行一次 [schema.sql](docs/sql/schema.sql)，共建 34 张空表。采购终审将实际采用的补贴及获批商品的品牌、系列、型号写入 23 列的 `policy_subsidy_detail`。已有 ERP 库缺少该表时执行[单表建表脚本](docs/sql/add_finance_policy_detail.sql)。已建 20 列且仍为空表的库执行[品牌、系列、型号加列脚本](docs/sql/add_finance_product_dimensions.sql)。
2. 新环境从 [backend/.env.example](backend/.env.example) 复制一份 `backend/.env.local.properties` 并填写真实值。已有环境复用本地配置，将 `DB_URL` 指向刚建表的数据库。数据库账号使用 `DB_USERNAME`、`DB_PASSWORD`，飞书登录使用 `FEISHU_APP_ID`、`FEISHU_APP_SECRET`、`FEISHU_TENANT_KEY` 和 `FEISHU_ALLOWED_ORIGINS`。修改后重启后端。
3. 在项目根目录打开两个 PowerShell 终端，各运行一个启动脚本。

```powershell
.\scripts\start-backend.ps1
```

```powershell
.\scripts\start-frontend.ps1
```

默认前端为 `http://127.0.0.1:5173`，Vite 将 `/api` 转发到 `127.0.0.1:8080`。后端的 Knife4j 接口文档位于 `/doc.html`。空库的首位管理员需要先完成飞书登录，再按[账号授权步骤](docs/architecture/access.md)办理。手机访问需要手机可达的站点地址。飞书应用主页、可信域名、重定向、回调及内网部署见[飞书接入手册](docs/integrations/feishu.md)。

**停止后端时，在运行后端的终端按一次 `Ctrl+C`，等 PowerShell 提示符返回，再关窗口或停 MySQL。** 后端会停止接收新请求和领取新任务，等已开始的请求、后台批次和飞书卡片回调完成。遇到数据库锁等待时，关服也会等待。服务方式运行时，向 Java 进程发送正常停止信号，并让服务管理器等到进程自行退出。强制结束进程或直接断电会跳过这段等待。

## 开发入口

| 要做的事 | 阅读入口 |
| --- | --- |
| 改页面或验收四个岗位 | [开发与验收](docs/workflows/development.md) · [前端开发入口](frontend/README.md) · [岗位与数据权限](docs/architecture/access.md) |
| 改申请、审核、执行或补贴查询 | [政策手册](docs/architecture/policy.md) |
| 改源商品导入、清洗、标准目录 | [商品手册](docs/architecture/catalog.md) · [吉客云读取协议](docs/integrations/jackyun.md) |
| 核对表结构、快照或投递回执 | [数据字典与脚本](docs/sql/database-design.md) |
| 配置公司政策明细接收库，核对改期、终止、撤销及重启补传 | [阿里云接收表建表 SQL](docs/sql/create_ods_erp_differential_policy_subsidy_detail.sql) · [单向同步配置与验收](docs/sql/database-design.md#公司库政策明细单向同步) |
