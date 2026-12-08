# 前端开发入口

前端采用 Vue 3、Vite、Vue Router 和 Element Plus。Node.js 要求 22.12+。从项目根目录运行 `.\scripts\start-frontend.ps1`，脚本会在缺少依赖时执行 `npm ci`。环境和后端启动见[项目 README](../README.md)。

| 要改什么                     | 从哪里开始                                                                                                                  |
| ---------------------------- | --------------------------------------------------------------------------------------------------------------------------- |
| 会话、权限和菜单             | [路由入口](src/router/index.js) · [飞书登录](../docs/integrations/feishu.md) · [岗位与权限](../docs/architecture/access.md) |
| 申请表单、审核和机型补贴查询 | [申请页面](src/views/apply/PolicyApplicationPage.vue) · [政策手册](../docs/architecture/policy.md)                          |
| 商品导入、清洗和标准目录     | [商品页面](src/views/admin/catalog) · [商品手册](../docs/architecture/catalog.md)                                           |
| 请求、错误、构建和预览       | [公共请求层](src/api/request.js) · [开发与验收](../docs/workflows/development.md)                                           |

在 `frontend/` 执行 `npm.cmd run check`，依次检查 ESLint、Prettier、Vitest 和生产构建。组件交互看 `tests/components/`，路由与工作台联动看 `tests/integration/`，纯规则看 `tests/unit/`。构建后用 `npm.cmd run preview:qa -- OPERATIONS` 预览模拟工作台，可将岗位参数换成 `ADMIN`、`PURCHASE`、`PRODUCT_OPS` 或 `GUEST`。真实授权和业务提交按对应环境核验。
