---
title: 工具与子智能体参考
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-16
verified_commit: working-tree
scope: domain + case + infrastructure + cute-tool
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 工具与子智能体参考

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/AgentDispatchTool.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java`
  - `cute-tool/cute_tool/api/sandbox_routes.py`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/inbox/SessionInboxPort.java`
- 关键数据表 / 事件字段：`tool_call_id`、`session_inbox`、`memoryScope`、`root / parent scope`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentDispatchTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/run/SessionInboxWakeAdapterTest.java`
  - `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistryInputRequiredTest.java`
- 已知漂移：部分 zread 专题只作为能力线索；进入正式事实前必须核代码路径。

## 字段 / 契约来源

| 工具组 | 代码入口 | 边界 |
|---|---|---|
| Java 内置工具 | `AgentToolCollectionFactory.java`、`runtime/tool/common/` | 在 Java runtime 侧适配 |
| MCP 工具 | `McpRegistry.java`、`McpToolExecutor.java` | clientScope 缺省 SHARED，InputRequired 复用 HITL |
| Skill Runtime | `skills_search` / `skill_view` 相关工具 | 程序性记忆入口，不作为长期事实源 |
| Python 工具 | `cute-tool/cute_tool/api/`、`cute_tool/tool/` | FastAPI 暴露，Java 通过端口调用 |
| 子 Agent | `AgentDispatchTool.java`、`SessionInboxPort.java` | 独立会话 / run，结果落 inbox |

## 默认值来源

- 工具集合由 `AgentToolCollectionFactory` 按本轮 Agent 类型与权限构造。
- MCP scope 缺省 `SHARED`；未知工具返回 `UNKNOWN_TOOL` 结构化失败，不能返回 `null` 或静默当成功。
  `detail.candidates` 只对保守等价名给提示：忽略大小写、下划线、连字符和空格后完全相同，最多 3 个，并按当前上下文白名单过滤；
  候选只查 `toolMap`/`mcpToolMap`，不含 deferred 目录；消息附 `Did you mean: ...`，但绝不自动执行别名。
- 子 Agent memory scope 由 `AgentContext` 推导，不继承父记忆。

## 影响范围

工具改动会影响模型可见工具、权限边界、执行观测、Ledger 事实、产物归属和 HITL 语义。

## 保护测试

- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentDispatchTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/tool/ToolCollectionWhitelistTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/tool/ToolCollectionUnknownToolHintTest.java`
- `Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/run/SessionInboxWakeAdapterTest.java`
- `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistryInputRequiredTest.java`

## 修改检查清单

1. 确认工具入口、执行边界和失败模式。
2. 确认是否进入 Ledger 或只用于实时 UI。
3. 确认子 Agent scope 与产物归属。
4. 确认 MCP 隐藏状态不外泄。
5. 更新能力地图与 known-drift。

## 适用范围

本文给出工具生态和子 Agent 能力的索引，不展开每个工具的实现细节。

## 工具分层

| 层 | 代表对象 | 职责 |
|---|---|---|
| 工具目录 | `ToolCollection`、`AgentToolCollectionFactory` | 提供本轮可用工具快照 |
| Java 内置工具 | `bash`、`web_fetch`、`code_execution`、`todo_write` 等 | 在 Java 运行时侧适配；旧 PascalCase / `_tool` 名称只作入口 alias |
| MCP 工具 | `tool_search`、`tool_describe`、`tool_call`、`McpToolExecutor` | 外部工具发现与调用；外部 MCP 名保持 `mcp__server__tool` |
| Skill 工具 | `skills_search`、`skill_view` | 检索与加载程序性记忆 |
| Python 工具 | DeepSearch、MRAG、NL2SQL、沙箱、DocGen | 重型工具和产物生成 |

## 子智能体

| 对象 | 职责 |
|---|---|
| `AgentDispatchTool` | 解析 Agent 参数并调用 `SubAgentRunner.launch` |
| `SubAgentRunner` | 统一 `launch -> run | start`；前台返回 `completed`，后台 ready 后返回 `async_launched` |
| `SubAgentReadyGate` | 子会话落库、身份绑定与 `subagent_start` 广播完成后放行后台 ACK |
| `AgentOutputFormatter` | 模型可见 `completed / async_launched` JSON 与 ZCode 文本格式化；不含 `outputFile` |
| `BackgroundSubAgentExecutor` | 后台执行子任务、任务表/Inbox/通知/UI 结算 |
| `SessionInboxPort` | 跨 run、跨重启结果回传 |
| `BackgroundTaskAutoContinuationApplicationService` | 空闲后唤醒父会话 |
| `SubAgentResult` | 子任务结果与结算 |

## 不变量

1. 子 Agent 是协议层真实子会话，不是父会话里的临时片段。
2. 子会话不继承父工作记忆；审计和授权可通过 root / parent 穿透。
3. 后台任务结果以 Session Inbox 为事实源，内存队列只做即时唤醒。
4. UI 结算与账本结算是两条路径，不能互相冒充。
5. 创建前拒绝统一返回 `status: "failed"` + 错误，不暴露 `agentId` / `childSessionId` / `childRequestId`；模型面不再输出 `ok` / `tool` / `agentCreated` / `resumable` / `retryable`。
6. 后台 `agent` 只有等子会话落库、身份绑定并广播 `subagent_start` 后才返回 `status: "async_launched"` + `isAsync: true`；setup 失败不得留下 running 任务。
7. 后台 ACK 即父工具调用完成，终态由后台任务表、Session Inbox、`subagent_end` 与完成通知独立承载，不回写原工具调用账本行；历史旧协议只读兼容。
8. 不创建临时 Agent 产物目录或 `metadata.json` / `output.txt` / `task.output`；模型可见 JSON/文本不含 `outputFile` / `canReadOutputFile` / `output_file`。
9. `send_message` 的 `to` / `summary` / `message` 均必填，输出 `status` / `messageId` / `agentId` / `delivery`（`queued` / `steered` / `resumed_background`）/ `message`，续跑附 `taskId`；对不存在的子会话返回“从未成功创建”，无工作记忆返回“无可恢复工作记忆”，记忆查询异常不得伪装成无记忆。
10. `task_stop` 模型面用 `oneOf` 表达 `agent_id`（子 Agent 的 `agentId`）或 `session_id`（shell 会话）恰好二选一，不增加 `not`，不暴露 `recursive`；旧 `task_id` 仅作为执行入口 deprecated alias 并记录 WARN 日志；`agent_list` 保留原参数、执行逻辑与返回结构，仅用于按需查询，不承担轮询等待；后台完成由通知自动回传。
11. `agent` 的 `description` 与 `prompt` 必填，空 `description` 直接失败；`subagent_type` 可选，从 `SubAgentRegistry` 动态生成稳定排序 enum，省略时使用 `general-purpose`。同轮并行派发时直接调用多个 `agent`；直系子节点数量不设配额，同树同时存活限 10、树深限 2。
12. 未知工具必须返回 `UNKNOWN_TOOL` 结构化失败，不返回 `null`，也不静默当成功；执行前仅对工具名做 trim、去末尾问号与 `ToolNameAliases` 显式旧名归一化，精确 canonical 名优先，不再按大小写或自动 CamelCase→snake_case 猜测。
13. `exit_plan_mode` 的 `plan` 必填，执行只认 `plan` 参数，不再从 `.cute/plan.md` 或 state 兜底；工具仍负责写入 `.cute/plan.md`。
14. `image_generation` 不再接受模型入参 `mode`；`fileNames` 非空即图生图、为空即文生图，`maskFileNames` 非空但 `fileNames` 为空时在调用网关前失败。

## 初始语料线索

- `16-gong-ju-fa-xian-yu-mcp-ji-cheng.md`
- `17-skill-runtime-yu-cheng-xu-xing-ji-yi.md`
- `18-liu-lan-qi-yao-kong-yu-opencli.md`
- `19-fastapi-gong-ju-fu-wu-jie-gou.md`
- `23-dai-ma-sha-xiang-yu-e2b-ji-cheng.md`
