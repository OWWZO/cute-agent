# 子 Agent

两面：智能体组里的子 Agent 角色管理视图，以及对话执行中派发子 Agent
时的 Agent 树/轨迹呈现。源码：`ui/src/pages/SubAgentAdmin/index.tsx`
（draftSync.ts 草稿同步）、`ui/src/pages/Home/AgentTreeDialog.tsx`、
`ui/src/components/agentTree/`；路由 `/?view=sub-agents`，
旧地址 `/workspace/sub-agents` 重定向至此。

## Sub-features

- `subagent-roles` 角色列表查看（名称、描述；空库种子编码曾现乱码，待复验）。
- `subagent-edit` 新建/编辑角色，草稿同步不丢（draftSync）。
- `subagent-dispatch` 对话中主 Agent 派发子 Agent，树形轨迹可见。
- `subagent-single-stop` 单停一个子 Agent 不影响其余（据记忆已修复，待复验）。
- `subagent-replay` 历史会话回放子 Agent 轨迹不重放错位（据记忆单轮重放已修复）。

## How to get to it (user POV)

- 侧栏「智能体」组子 Agent 项，或直达 `/?view=sub-agents`。
- 对话中发需派发的任务，从执行轨迹/Agent 树入口看子 Agent（入口文案待回填）。

## Driving it with browser

Preconditions: 已登录；角色管理面不需要模型；派发面需要模型且占并发。

- **角色列表。** 打开视图，角色卡/行渲染完整、无乱码、无空白封面类破图。
- **编辑草稿。** 改一个角色描述，切走再切回，草稿按预期保留或同步；
  保存后刷新仍在。改完恢复原值。
- **派发。** 在对话发一条明确需并行子任务的指令，Agent 树出现子节点、
  状态流转、终态汇总回主回复。
- **单停。** 派发两个子 Agent 时停掉一个，另一个继续并完成（触发方式待回填）。
- **Proof。** 角色列表帧、编辑保存帧、Agent 树展开帧。

## Gotchas

- 空库种子角色名乱码是已知历史问题（Instabox 首轮验收），
  新环境必查，不要默认种子正常。
- 子 Agent 生命周期（完成只做一半能否唤醒同一个）是王的设计偏好，
  当前实现到哪一步待验（无证据），不要按偏好写结论。
- 待验（无证据）：角色字段全集、派发触发的最小指令、单停入口位置。

- 实测（2027-01-02，截图 034c-subagent-wake）：子 Agent 唤醒验收通过；运行中两条指导排队合并注入活测通过。空库种子角色名乱码仍是新环境必查项。
