---
title: Agent 级工具重载状态隔离契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: workspace_read + OpenUI catalog + skill_view cross-turn sidecars
source_zread:
supersedes:
superseded_by:
---

# Agent 级工具重载状态隔离契约

## 它解决什么问题

说明三类跨轮工具状态怎样按 Agent / session 落到 sidecar 文件，怎样在轮首恢复、轮末保存、压缩后清理，并保证父子 Agent 不共享状态。

## 适用范围

- `AgentStatePaths`
- `WorkspaceReadStateStore` / read-state sidecar
- `OpenUiCatalogLoadStateStore` / OpenUI catalog load-state sidecar
- `SkillViewLoadStateStore` / skill-view load-state sidecar
- 轮首 hydrate 与轮末 persist。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/state/AgentStatePaths.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceReadStateStore.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/openui/OpenUiCatalogLoadStateStore.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/state/SkillViewLoadStateStore.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/support/PrepareAgentContextAssembly.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/support/ReactTurnCloseSupport.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentStateIsolationTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceReadStateCrossTurnTest.java`

## 字段 / 契约来源

状态目录是 `{workspaceRoot}/.cute/agent-state/{safeSessionId}/`。sessionId 经 `WorkspacePaths.sanitizePathSegment` 归一化，`.` / `..` 会被替换，避免路径逃逸。

read-state sidecar 只保存文件绝对路径、mtime、读取范围、lineCount 和 contentHash，不保存文件正文。skill-view load-state sidecar 只保存 skill 名或 `skill名#路径` 到内容 hash 的映射。OpenUI catalog load-state sidecar 只保存 catalog version 与 loadedAt。

轮首 `PrepareAgentContextAssembly` 依次 hydrate read-state、OpenUI catalog、skill view；轮末 `ReactTurnCloseSupport` 依次 persist。运行中压缩成功后只清当前 Agent 的状态；pre-run 压缩没有 AgentContext 时，按 `(workspaceRoot, sessionId)` 删除 sidecar。

## 默认值与不变量

- 父 Agent 与子 Agent 不共享 sidecar；身份是 sessionId。
- workspaceRoot 或 sessionId 为空时只保留内存状态，不落盘。
- 空快照必须删除旧 JSON，避免下一轮 hydrate 读回已 clear 的状态。
- hydrate / persist / clear 失败只记 warning 并降级，不阻断主链路。
- sidecar 不进入 MySQL、Execution Ledger 或 artifact registry。
- 压缩后必须清理，避免正文已离开上下文但仍被“已读/已加载”围栏挡住。

## 修改检查清单

- 是否改变状态目录或 sessionId 归一化？
- 是否让父/子 Agent 共享状态文件？
- 是否把文件正文或 skill 正文写进 sidecar？
- 是否遗漏空快照删除？
- 是否改变 hydrate / persist / clear 时机？
- 是否同步隔离测试？
