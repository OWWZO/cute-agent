---
title: 协作模式与 Agent Profile 选择
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-22
verified_commit: working-tree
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
首轮请求未显式携带 `collaborationMode` 时，后端沿用会话已持久化的模式（只有新建会话才回落 `normal`），
不能用 `NORMAL` 静默覆盖已有的 `cluster`；只有显式传入时才校验并更新会话模式。

子 Agent 的 profile 同时决定 `agent` 工具描述里的候选清单：`AgentToolDescriptionBuilder.describe(registry)`
按注册表输出 `- <agentType>: <whenToUse> (Tools: <effective tools>)`，`subagent_type` 省略时使用
`general-purpose`；`agent` schema 中 `subagent_type` 保持可选，并从注册表动态生成稳定排序的 enum；`description` 与 `prompt` 必填，空 `description` 直接失败。effective tools 会过滤显式 disallowed 工具，并强制剔除 `enter_plan_mode` / `exit_plan_mode`；
子 Agent 工具池装配（`SubAgentToolFilter`）执行同一条 disallow 规则，避免工具描述与实际能力不一致。
派发入口与前后台输出契约见 `docs/architecture/runtime/subagent-spawn.md`，工具契约见 `docs/reference/tool-catalog.md`。

## 模块边界

- `domain/.../runtime/enums/CollaborationMode.java`
- `domain/.../runtime/tool/common/AgentToolDescriptionBuilder.java`
- `domain/.../runtime/subagent/SubAgentToolFilter.java`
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
- 首轮未显式传 `collaborationMode` 时不得覆盖会话已存模式。
- 默认值必须与前后端一致。
- 不合法 profile 要 fail-closed，不能静默回退到高权限 Agent。
- `agent` 工具描述中的 profile 清单必须来自当前注册表，子 Agent 强制不能使用 `enter_plan_mode` / `exit_plan_mode`。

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
