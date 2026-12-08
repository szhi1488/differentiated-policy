# 平台限时替班实施计划

目标是在同一企业、渠道和平台内，以服务端北京时间判定唯一可提报的运营。Vue 3 平台分工页使用 Spring Boot 管理接口，MyBatis 持久保存候选身份和办理记录。实现以[已确认的功能设计](../specs/2026-12-02-platform-submitter-delegation-design.md)为准。

## 分工和接口

- [x] 扩展现有平台成员类别，增加 `BACKUP`。日常主办仍为 `SUBMITTER`。在 MySQL 首装脚本、开发库增量脚本、H2 测试结构同步增加 `platform_delegation` 办理记录，并交付 Navicat 核验说明。
- [x] 在平台分工服务增加启用、提前结束和按平台查询历史。现有平台列表返回 `currentSubmitterId` 和 `activeDelegation`。基于现有平台分工地址追加 `/delegations`（GET 历史、POST 启用）与 `/delegations/{id}/end`（POST 结束）。启用传 `expectedVersion,backupUserId,endAt`，结束传 `expectedVersion`。
- [x] 在平台分工页面配置候选、显示主办和当前提交人、展示历史与办理入口。页面保留版本冲突时的输入并刷新分工。填报页面保留失败输入。
- [x] 在政策提报服务引入按时间判断的提报范围，草稿保存、提交预览和正式提交共用。写操作与人员分工变更串行，等待锁后重新取时。原单改期资格继续取日常主办。

## 验证

- [x] 使用管理、填报入口验证首尾秒、越权、两人并发、操作回滚、资格丢失后再恢复，以及退回原单按本次所选平台重提。
- [x] 在本地模拟 API 下，使用 Edge 检查 1440×1000、768×1000 和 390×844 的平台分工页、弹窗与路由往返。前端 `npm.cmd run check` 通过，504 项测试通过。后端 `mvn.cmd '-Dmaven.repo.local=.local-cache/maven-repository' verify` 通过，722 项测试通过，目标 MySQL 和吉客云实连 2 项跳过。
- [x] 已核对替班建表定义、接口、手册与本次改动，目标 MySQL 的验收步骤见 [Navicat 增量脚本](../../sql/add_platform_delegation.sql)。
