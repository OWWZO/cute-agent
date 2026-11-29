---
title: 模型连接测试与 Responses probe 边界契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: admin model test connection + responses probe persistence/gate
source_zread:
supersedes:
superseded_by:
---

# 模型连接测试与 Responses probe 边界契约

## 它解决什么问题

模型探测门禁文档说明 Responses probe 如何参与模型选择，管理后台文档说明 CRUD 概览，但普通“连接测试”与 Responses probe 很容易混淆。本文区分两者的入口、结果、持久化语义和排障用途。

## 适用范围

- `/api/v1/admin/ai-client-model/test/{modelId}` 与 `/test-by-id/{id}`。
- `/api/v1/admin/ai-client-model/{modelId}/probe-responses` 与 `/probe-responses-by-id/{id}`。
- `ModelConfigApplicationService` 的 CRUD、probe 结果保留与选择门禁。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/AiClientModelAdminController.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/catalog/model/ModelConfigApplicationService.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/adapter/port/catalog/ModelConnectionTestAdapter.java`
- 保护测试：
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/catalog/model/ModelConfigApplicationServiceTest.java`

## 普通连接测试

入口：

- `POST /api/v1/admin/ai-client-model/test/{modelId}`：按模型 ID 解析配置。
- `POST /api/v1/admin/ai-client-model/test-by-id/{id}`：按数据库记录 ID 解析配置，内部转成 `__db_binding__:<id>` 绑定引用。

`ModelConnectionTestAdapter` 从 `LlmModelCatalog` 解析引用。模型必须启用且 API Key 配齐，否则返回“找不到可用模型配置”。解析成功后发一条最简单的 `ping` 消息到已完成 settings 的 completion 端口，返回：

- `ok`：是否成功。
- `ms`：耗时；失败为 `0`。
- `message`：`连接成功` 或 `连接失败，请查看服务端日志`。

连接测试是一次性诊断，不写 `responsesProbeStatus`，不改变模型是否可选。

## Responses probe

入口：

- `POST /api/v1/admin/ai-client-model/{modelId}/probe-responses`
- `POST /api/v1/admin/ai-client-model/probe-responses-by-id/{id}`

probe 只由 `IResponsesModelProbePort` 执行，并持久化到模型记录：

- 成功：`responsesProbeStatus = PASSED`、`responsesProbeAt = now`、`responsesProbeError = null`。
- 失败：`FAILED`，并记录脱敏后的错误信息。
- 端口未装配：接口失败，不伪造 PASSED。

probe 绑定的是 `apiId + modelId`。`testByRecordId` 使用记录绑定，避免多个数据库记录共用同一 modelId 时探测错记录。

## CRUD 与 probe 结果保留

- 新建模型时普通 CRUD 强制写 `NOT_CHECKED`，忽略客户端传入的 probe 结果。
- 更新时若 `apiId` 或 `modelId` 明确变化，旧 probe 结果重置为 `NOT_CHECKED`。
- 未变化或本次未带该字段时保留旧结果；字段名变化不应擦掉 PASSED。
- 多个记录共用 modelId 时，按 modelId 更新或删除会被拒绝，要求改用记录 ID。
- 创建、更新、删除成功后调用 `modelRuntimePort.invalidateAll()`，让运行时重新加载模型目录。

## 选择门禁

`ModelConfigApplicationService.isSelectable(apiMode, model)` 委托 `ResponsesProbePolicy`：

- `chat_completions`：空 probe 状态仍可选。
- `responses`：只有明确 `PASSED` 的模型可选；`NOT_REQUIRED` 也不解锁。

这与普通连接测试的区别是：连接成功只证明当前 completion 端口可用，不证明 Responses 协议可用。

## 关键不变量

- 普通连接测试不持久化探测状态。
- Responses probe 只能由专用端口写入。
- 模型端点变化必须作废旧 probe。
- Responses 选择门禁 fail closed。

## 修改检查清单

- 是否改变连接测试请求或结果字段？
- 是否改变 `__db_binding__` 绑定语义？
- 是否改变 probe 状态写入或失效条件？
- 是否改变 `isSelectable` 门禁？
- 是否同步 `ModelConfigApplicationServiceTest`？

## 相关文档

- `docs/architecture/model-probe-and-selection-gate.md`
- `docs/architecture/catalog-and-admin.md`
- `docs/reference/api-catalog.md`
