---
title: Composer 模型选择与思考能力推断契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: composer model catalog + model picker + thinking capability
source_zread:
supersedes:
superseded_by:
---

# Composer 模型选择与思考能力推断契约

## 它解决什么问题

输入框的模型选择不是简单读取目录第一项：它要在会话历史模型、sessionStorage 暂存值和当前可用目录之间做回退，并据此推断思考开关。本文说明这套用户可见行为，避免刷新或模型下架后出现“选了但没生效”。

## 适用范围

- 对话输入框 `ModelPicker`。
- `useComposerModelCatalog` 的目录加载、过滤、选择和回退。
- 思考能力开关的推断。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `ui/src/components/GeneralInput/useComposerModelCatalog.ts`
  - `ui/src/components/GeneralInput/ModelPicker.tsx`
  - `ui/src/services/catalog.ts`
- 保护测试：
  - `ui/src/components/GeneralInput/useComposerModelCatalog.test.ts`
- 已知漂移：
  - `docs/reference/tool-catalog.md` 只列工具，不描述输入框模型选择行为。

## 目录过滤

`getEnabledCatalogModels` 只保留 `status === 1` 的模型，并按 `modelId` 去重。重复 `modelId` 保留第一次出现项。目录接口失败时不阻断对话，前端使用空列表，表示让后端使用默认模型。

## 初始选择顺序

`resolveInitialCatalogModel(enabled, sessionModel, storedModel)` 按以下顺序选第一个仍可用的候选：

1. 会话库值 `sessionModel`：用户上次在该会话使用的模型。
2. `sessionStorage` 中 `cute:selected-model:${sessionId}` 的暂存值。
3. 当前启用目录的第一个 `modelId`。

候选可用判定支持 `modelId` 或 `modelName` 匹配。库值和暂存值都必须通过 enabled 校验；模型下架后不能继续选中。走目录首项回退时，会把回退结果写回 sessionStorage，便于后续保持一致。

用户手动切换模型时，同时更新 React state 和该会话的 sessionStorage key。

## 思考能力推断

`supportsThinking` 为 true 的条件：

- 当前模型元数据 `supportsThinking === 1`；或
- 模型名 / 选中值匹配 `grok`、`o1`、`o3`、`reason`、`r1`（忽略大小写）。

这是无 i18n / 无能力注册表场景下的前端推断，不应被当作后端能力契约。精确能力仍以模型服务与后端 catalog 为准。

图片输入能力同样以后端模型元数据为准：`ai_client_model.supports_image`（管理台/DTO/`AgentContext.supportsImage`）为 1 时 `workspace_read` 才允许返回图片媒体块；默认 0 时不按模型名猜测，直接返回 `read_image_unsupported_model`。

## 关键不变量

- 停用模型不进入选择列表。
- 会话库值优先于暂存值。
- 任何候选都必须通过当前 enabled 目录校验。
- 目录失败不能阻断输入框。
- 思考能力只是前端推断，不替代服务端能力声明。
- sessionStorage key 必须按 sessionId 隔离。

## 修改检查清单

- 是否改变初始选择优先级？
- 是否让停用模型仍可被选中？
- 是否改变 sessionStorage key 或 scope？
- 是否改变思考能力正则或字段来源？
- 是否同步 `useComposerModelCatalog.test.ts`？

## 相关文档

- `docs/architecture/frontend-architecture.md`
- `docs/architecture/model-probe-and-selection-gate.md`
- `docs/reference/configuration-catalog.md`
