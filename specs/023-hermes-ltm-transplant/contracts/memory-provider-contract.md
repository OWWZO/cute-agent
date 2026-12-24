# Contract: MemoryProvider SPI

## 目的

定义可插拔长期记忆后端的领域端口。实现位于 `infrastructure`，编排位于 `domain` 的 `LtmManager`。

## 接口语义（逻辑）

| 方法 | 时机 | 失败策略 |
|------|------|----------|
| `name()` | 注册 | — |
| `isExternal()` | 注册守卫 | 第二个 external 拒绝 |
| `isAvailable()` | 启动 | false 则不激活 |
| `initialize(sessionId, ownerId, ownerType, platform, ...)` | Agent/会话启动 | 记日志，降级 |
| `systemPromptBlock()` | 系统提示装配 | 空串跳过 |
| `prefetch(query, sessionId)` | 每轮前 | 超时/异常 → 空 |
| `queuePrefetch(query, sessionId)` | 每轮后 | 异步，可丢 |
| `syncTurn(user, assistant, sessionId, messages?)` | 完整 turn 后 | 异步；中断 turn 不调用 |
| `onSessionEnd(messages)` | 会话结束 | 可慢，须在 switch 前完成语义 |
| `onSessionSwitch(newSessionId, parent?, reset, rewound)` | 切会话 | 更新内部 session 绑定 |
| `onPreCompress(messages)` | 压缩前 | 返回可并入抢救文本 |
| `onMemoryWrite(action, target, content, metadata)` | 内置写成功后 | 失败不阻断 |
| `getToolSchemas()` / `handleToolCall(...)` | 工具面 | 不得占用 core tool 名 |
| `shutdown()` | 进程/Agent 销毁 | 有界 drain |

## 运行时约束

1. 同一 `LtmManager` 实例：`external=true` 的 active provider ≤ 1  
2. Builtin provider 始终可存在且 `external=false`  
3. Prefetch 默认超时（配置，建议 8s）  
4. Sync 串行后台 worker，避免乱序  

## 配置键

- `memory.ltm.provider` = `none|holographic|openviking`
- `memory.ltm.prefetch-timeout-ms`
)
