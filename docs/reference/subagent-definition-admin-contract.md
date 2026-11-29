---
title: 可配置子 Agent 定义管理契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: subagent definition CRUD, validation and runtime reload
source_zread:
supersedes:
superseded_by:
---

# 可配置子 Agent 定义管理契约

## 它解决什么问题

子 Agent 运行时不变量文档说明硬上限和权限边界，Catalog 总览说明通用管理端流程，但可配置子 Agent 定义还有独立的管理契约：agentKey 格式、内置 Agent 禁改、工具白名单展示、toolPolicyMode 和写后重载。本文补齐这层。

## 适用范围

- `/api/v1/admin/sub-agent-definitions/*` 管理接口。
- `SubAgentDefinitionAdminApplicationService` 的输入校验与 reload。
- 管理页看到的工具目录与真正生效权限的差别。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/SubAgentDefinitionAdminController.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/subagent/SubAgentDefinitionAdminApplicationService.java`
  - `ui/src/pages/SubAgentAdmin/index.tsx`
- 保护测试：
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/subagent/SubAgentDefinitionAdminApplicationServiceTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SubAgentDefinitionRepositoryTest.java`

## HTTP 接口

- `GET /query-list`：返回全部定义；服务返回 null 时稳定输出空列表。
- `GET /{agentKey}`：不存在时返回 `ILLEGAL_PARAMETER` 而不是成功空数据。
- `POST /create`、`PUT /update`：把 `IllegalArgumentException` 映射为参数错误。
- `DELETE /{agentKey}` 与 `DELETE /delete?agentKey=`：软删除。
- `POST /reload`：返回实际生效的定义数量。
- `GET /tool-catalog`：返回管理端静态工具白名单。

VO 转领域命令时，`allowedTools`、`disallowedTools`、`deferredTools` 去空、trim 并用 `LinkedHashSet` 去重，保持插入顺序；响应层把 Set 转回 List，避免 null 分支扩散到页面。

## 定义校验

`agentKey` 必须匹配 `^[a-zA-Z][a-zA-Z0-9_/-]{1,62}$`：字母开头，长度 2–63，只能含字母数字下划线斜杠连字符。

其他规则：

- `whenToUse` 与 `systemPrompt` 不能为空。
- `maxSteps` 为空或正整数。
- `toolPolicyMode` 只能是 `inherit` 或 `custom`，缺省 `inherit`。
- `status` 归一化：null 为 1，0 为 0，其他为 1。
- `general-purpose` 是内置 Agent，禁止覆盖或删除。
- create 时 agentKey 已存在会拒绝；update 时不存在会拒绝。

写操作成功后调用 `subAgentDefinitionLoader.reload()`，让运行时注册表立即替换。

## 草稿同步保护

管理页的草稿同步由 `draftSync.ts` / `draftSyncEffect.ts` 保护：

- `draftsEqual` 用内容比较，不用对象引用；服务端快照每次都会生成新对象。
- `shouldSyncDraft` 只在选中项变化、没有上次同步快照、或当前草稿与上次快照内容一致时允许同步。
- 如果用户已经把草稿改成未保存内容，刷新列表不会用服务端快照覆盖它。
- `useSelectedDraftSync` 通过 ref 读取 draft，避免 `setDraft` 反过来触发 effect 循环。

## 工具目录的语义

`tool-catalog` 包含 workspace、搜索、代码 / skill / 媒体、LTM / session、plan mode / task、docgen、docread、canvas 等工具名，以及 `*`。

这只是管理页的静态白名单展示，不代表每个子 Agent 都能用全部工具。运行时仍由定义中的 allowed / disallowed / deferred 集合与 `SubAgentToolFilter` 共同决定；Agent 派发、PlanMode 写入口、LTM 等会被全局剥离。

## 关键不变量

- agentKey 是稳定标识，创建后不能重复创建。
- 内置 general-purpose 不能被管理端覆盖。
- 后台配置变化必须 reload 后才生效。
- 工具目录只用于提示，不是运行时授权结果。
- 非法输入返回明确参数错误，不写半条配置。

## 修改检查清单

- 是否改变 agentKey 正则或内置 Agent 名单？
- 是否改变 toolPolicyMode 取值？
- 是否改变工具目录？
- 是否改变写后 reload 时机？
- 是否更新管理页展示与运行时过滤的一致性？

## 相关文档

- `docs/architecture/catalog-and-admin.md`
- `docs/architecture/subagent-runtime-invariants.md`
- `docs/reference/tools-and-subagents.md`
- `docs/reference/subagent-definition-seed-migration-contract.md`
