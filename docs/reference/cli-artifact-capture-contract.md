---
title: CLI 产物捕获与物化契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: host_cli + browser + agent_browser artifact capture
source_zread:
supersedes:
superseded_by:
---

# CLI 产物捕获与物化契约

## 它解决什么问题

说明 host_cli、browser、agent_browser 产生文件时，Java 侧怎样规划 capture root、加锁、校验路径、登记 artifact、发文件事件，并向模型返回不泄露绝对路径的结果。

## 适用范围

- 已知下载命令的 capture root 注入与目录级 lease。
- 文件产物物化、上限、部分成功和失败原因。
- workspace diff 兜底与符号链接防护。
- 前端 `file` 事件和 artifact 绑定。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/cli/CliArtifactCaptureCoordinator.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/cli/CliArtifactMaterializer.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/cli/HostCliTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/AgentBrowserTool.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/CliArtifactCaptureCoordinatorTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/CliArtifactMaterializerTest.java`

## 字段 / 契约来源

`CliArtifactCaptureCoordinator.plan` 只把已知下载命令识别为 artifact command。普通 browser 原语创建 ordinary plan，不创建 lease。

下载命令如果没有显式 output，会注入 `.cute-artifacts/<tool>/<captureId>`；如果有 output，必须是 workspace 内相对路径。词法路径和真实路径都要落在 workspace 内，符号链接逃逸会被拒绝。

`CliArtifactCaptureCoordinator.acquire` 用规范化后的绝对 capture root 作为锁键，因此同一个逻辑目录下的两种相对写法会共享同一把锁。历史 workspace diff fallback 使用 workspace 级 lease。

`CliArtifactMaterializer` 是物化唯一入口。默认上限是 20 个文件、单文件 64MB、总量 256MB；快照遍历深度最多 4，diff 候选最多 200。成功项一定有 downloadUrl；失败项不进 registry。

## 默认值与不变量

- 只有下载命令进入 capture 流程，浏览器状态查询不能被串行化。
- capture root 必须在 workspace 内，且不能通过符号链接逃逸。
- 同一 capture root 并发调用互斥，不同 root 可并行。
- 单个文件失败不中断其它文件。
- 绝对路径、`..` 逃逸、符号链接、文件过大、总数超限都会产生结构化失败。
- artifact 绑定到当前 toolCallId，并通过一次 `file` 事件广播给前端。
- 事件和 LLM 结果都不能泄露宿主机绝对路径。

## 修改检查清单

- 是否改变下载命令识别规则？
- 是否改变 capture root 注入或 workspace 边界？
- 是否改变锁粒度导致误串行或竞态？
- 是否保持部分成功语义？
- 是否仍不泄露绝对路径？
- 是否同步前端 file 事件解析？
