---
title: Catalog 与管理后台
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: admin controllers + catalog + model/mcp/skill/subagent config
source_zread:
supersedes:
superseded_by:
---

# Catalog 与管理后台

## 它解决什么问题

本文说明模型、API、MCP、Skill、子 Agent 等配置如何在管理后台读写，以及如何影响 Agent 运行时可见能力。

## 当前系统怎么做

后端 AdminController 负责配置 CRUD，前端 ModelAdmin、ToolCatalog、SubAgentAdmin、CapabilityLibrary 等页面负责展示与编辑。运行时通过 catalog、registry、port adapter 读取这些配置。

配置写入不是单纯数据库修改，它通常还涉及缓存失效、registry 刷新、能力快照更新和后续 run 可见性。

## 模块边界

- `trigger/.../http/admin/`：管理接口。
- `trigger/.../http/catalog/CatalogController.java`：目录查询。
- `case/.../application/catalog/`：模型、MCP、Skill、子 Agent 用例。
- `infrastructure/.../adapter/repository/catalog/`：持久化适配。
- `ui/src/pages/ModelAdmin/`、`ToolCatalog/`、`SubAgentAdmin/`、`CapabilityLibrary/`：前端页面。

## 主调用链

1. 管理页修改配置。
2. AdminController 校验入参和管理员权限。
3. Application service 写库并使缓存失效。
4. Registry / catalog 在后续请求读取新配置。
5. 已运行 session 通常不会因为配置变化立即改变能力快照，除非有明确 refresh。

## 普通用户 Catalog 写链路

`CatalogController` 不止提供查询：普通用户目录还包含 `/models`、`/sub-agents`、`/mcps` 创建入口，
以及 `/capabilities` 聚合能力视图。Skill 目录提供 `parse-package`、`upload`、`create`、`import-url`
四类入口，分别覆盖包预览、包上传、手工创建和 URL 导入。

`SkillCatalogApplicationService` 在包预览与上传前做 ZIP 校验，避免把任意压缩包交给解析链路。
模型配置变更要触发缓存失效；MCP 配置变更需要 `McpRuntimeReloadAdapter.reloadEnabledMcps()`
刷新运行时 registry。registry 不可用时 reload 跳过并告警，不能假装刷新成功。

这条链路与管理后台 CRUD 共用运行时效果：写库本身不算生效，必须完成缓存失效或 registry reload。

## 关键不变量

- 管理员接口必须走认证和管理角色校验。
- 写配置后必须处理缓存失效，否则运行时仍看到旧模型/MCP。
- Skill 和子 Agent 配置要考虑安全校验与白名单。
- 前端页面隐藏不等于后端授权。
- 配置变更对已有 session 和新 session 的影响要区分。

## 已知偏差

- API 目录只列 Controller 名单；字段细节仍需看 VO 和前端页面。
- 部分 catalog 变更语义散落在 active plans 中，当前以 Controller / application service / 测试为准。

## 相关决策

- 管理接口集中在 admin 包。
- catalog 作为运行时能力读取入口。
- 配置刷新与运行中 session 解耦，避免热更新造成不可预测行为。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/AiClientModelAdminController.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/AiClientToolMcpAdminController.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/SkillAdminController.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ConversationSessionAuthorizationServiceTest.java`
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/catalog/model/ModelConfigApplicationServiceTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillScriptDiscovererSecurityTest.java`
- 修改检查清单：
  - 是否更新缓存失效？
  - 是否影响新 session 能力快照？
  - 是否绕过管理员权限？
  - 是否同步前端页面字段？
