---
title: BaseTool 无状态与上下文感知描述契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: domain tool base interface and collection factory
source_zread:
supersedes:
superseded_by:
---

# BaseTool 无状态与上下文感知描述契约

## 适用范围

`BaseTool` 是所有内置工具的基础接口。工具实例会被多个 Agent 并发共享，因此工具对象本身不能持有请求级状态。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/BaseTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolCollection.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/subagent/StatelessToolSharingTest.java`
- 已知漂移：
  - `docs/reference/deferred-tool-discovery-contract.md` 只说明延迟工具目录如何读取 BaseTool。

## 无状态约束

工具类实例在 AgentToolCollectionFactory 装配后可被多个 Agent 复用：

- 不要在工具实例字段中保存 `AgentContext`。
- 不要把 `sessionId`、`requestId`、用户身份等请求级数据放进实例字段。
- 不要用 static 字段保存运行时状态。
- 请求状态只能通过 `execute(input, context)` 的 `context` 参数传递。

并发共享测试锁定该约束，避免某个子 Agent 的上下文污染另一个 Agent。

## description 与 schema

工具可以有两组描述/schema：

- 无上下文版本：用于目录发现、延迟注册、外部工具清单。
- 上下文感知版本：用于运行时根据会话能力、权限、模型配置裁剪后的工具暴露。

两组不能分叉到“语义不同”的程度：

- 工具名必须一致。
- 参数名与核心约束必须一致。
- 运行时版本可以裁剪能力或补充上下文相关说明，但不能把无上下文版本承诺的能力悄悄改名。

## 关键不变量

- 工具实例是共享资源，不是一次请求的上下文容器。
- 上下文只能从参数进入。
- 延迟注册期快照与运行时暴露给模型的工具说明必须一致。
- static 可变状态禁止用于请求数据。

## 变更记录

- 2026-11-29：根据第 32 轮只读审计新增。
