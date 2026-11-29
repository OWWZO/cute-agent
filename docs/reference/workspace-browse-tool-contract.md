---
title: 工作区浏览工具契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: domain workspace browse tools
source_zread:
supersedes:
superseded_by:
---

# 工作区浏览工具契约

## 适用范围

本文覆盖 Agent 高频使用的 `workspace_list`、`workspace_glob`、`workspace_grep` 以及路径参数归一化规则。`docs/architecture/workspace-and-artifacts.md` 负责工作区、产物和预览总览。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/AbstractWorkspacePathTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceListTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceGlobTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceGrepTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceService.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspacePathGuard.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceRuntimeOptions.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/AbstractWorkspacePathToolTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceFileAccessToolTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceListDepthBoundaryTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceReadToolRelativePathTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/WorkspacePathsTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/WorkspaceRootLineageTest.java`
- 已知漂移：
  - `docs/reference/tool-catalog.md` 只有工具目录条目。

## 路径契约

`AbstractWorkspacePathTool` 兼容 `path` 与 `file_path`；两者都为空时返回带 received keys 的明确错误，而不是泛化失败。

Agent 可见路径规则：

- 无前缀：会话工作区相对路径。
- `skills/...`：全局技能库。
- 不向模型注入宿主绝对路径。

`WorkspacePathGuard` 保证候选路径落在允许 root 内；没有 root、path 为空、越界都抛 `WorkspaceAccessException`。只读路径与可写路径分别解析，不能混用。

## workspace_list

- 缺省 path 为工作区根。
- `max_depth` 默认 2，最小 1。
- 最大条目数由 `WorkspaceRuntimeOptions.getMaxListEntries()` 限制。
- 超过预算时返回 `truncated=true`。

## workspace_glob

- `path` 必须是目录；文件应改用 `workspace_read`。
- `pattern` 是 glob，由 `AbstractWorkspacePathTool.globToRegex()` 转成正则。
- 最大结果数由 `getMaxGlobResults()` 限制；扫描预算不足也会标记 `truncated=true`。
- 工具说明明确禁止用 shell 命令替代工作区浏览工具。

## workspace_grep

- `path` 可以是文件或目录，缺省为工作区根。
- `regex=false` 时用 `Pattern.quote()` 做字面量匹配。
- `regex=true` 时使用用户正则。
- `case_sensitive=false` 时加 `CASE_INSENSITIVE`。
- 最大匹配数由 `getMaxGrepMatches()` 限制，单行长度由 `getMaxReadChars()` 限制。
- 达到预算后标记 `truncated=true`。

## 关键不变量

- 路径必须解析到允许 root，符号链接和 `..` 不能绕过。
- `path` / `file_path` 兼容但不能静默吞掉双重缺失。
- 只读浏览工具不能写入工作区。
- 所有预算截断必须显式标记。
- Agent 不应使用 shell grep/rg 访问会话工作区。

## 变更记录

- 2026-11-29：根据第 34 轮只读审计新增。
