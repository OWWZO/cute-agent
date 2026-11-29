---
title: 协作模式与 Agent Profile 选择
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: normal/cluster mode + agent profile selection
source_zread:
supersedes:
superseded_by:
---

# 协作模式与 Agent Profile 选择

## 它解决什么问题

本文说明一次请求走 `normal` 还是 `cluster`，以及普通模式下怎样从已启用子 Agent 目录选择 agentKey。

## 当前系统怎么做

`CollaborationMode` 定义协作模式。`GptQueryApplicationService` 和 `AgentExecutionCommandMapper` 在后端校验并持久化模式。前端 `AgentProfilePicker` 和 `agentMode.ts` 负责选择与归一化。

cluster 模式固定协调者，普通模式允许选择 agent profile。已有 run 会锁定模式，避免运行中改变语义。

## 模块边界

- `domain/.../runtime/enums/CollaborationMode.java`
- `case/.../agent/query/GptQueryApplicationService.java`
- `case/.../agent/query/mapper/AgentExecutionCommandMapper.java`
- `ui/src/components/AgentProfilePicker.tsx`
- `ui/src/utils/agentMode.ts`

## 主调用链

1. 前端选择协作模式和 agent profile。
2. `agentMode.ts` 归一化请求参数。
3. 后端 mapper 转成 execution command。
4. `GptQueryApplicationService` 校验模式和 profile 可用性。
5. session 持久化模式。
6. run 执行期间锁定模式。

## 关键不变量

- cluster 模式固定协调者，不接受普通 profile 覆盖。
- 普通模式只能选已启用子 Agent。
- 已有 run 的模式不能被前端改掉。
- 默认值必须与前后端一致。
- 不合法 profile 要 fail-closed，不能静默回退到高权限 Agent。

## 已知偏差

- 本文只描述协作模式，不重复子 Agent 运行时上限和工具过滤，那些见 `subagent-runtime-invariants.md`。

## 相关决策

- 模式选择前置到提交请求。
- 后端拥有最终校验权。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/enums/CollaborationMode.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/GptQueryApplicationService.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/mapper/AgentExecutionCommandMapper.java`
  - `ui/src/components/AgentProfilePicker.tsx`
  - `ui/src/utils/agentMode.ts`
- 保护测试：
  - `ui/src/utils/agentMode.test.ts`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SubAgentDefinitionRepositoryTest.java`
- 修改检查清单：
  - 是否改变模式枚举？
  - 是否让 cluster 接受普通 profile？
  - 是否允许运行中改模式？
  - 是否同步前端归一化？
