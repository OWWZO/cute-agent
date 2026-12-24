# 任务计划书：错误分类 + errorHint

## 一、背景与目标

### 现状

agent 调用 `bsk` 命令失败时，看到的输出只有一行：

```
Error: cdp_failed: Detached while handling command
```

或者：

```
Error: not_found: tab 42 not found
```

**问题**：agent 无法判断这个失败是：

- 可以安全重试（例如 CDP 还没 attach 上，页面代码根本没跑）
- 还是**绝不能重试**（例如命令执行到一半 debugger 掉了，页面可能已经点过了）

于是 agent 只能二选一：盲目重试（可能重复提交表单）或直接放弃（可能本可以成功）。

### 目标

让 agent 看到失败时，同时拿到**「能不能安全重试」**和**「下一步该做什么」**两个信息。

对齐 OpenCLI 扩展 `browser-extension/src/background.ts:1849-1875` 的两层设计：

| 层 | 作用 | 例子 |
|---|---|---|
| `errorCode` | 机器可读的失败类别，决定重试安全性 | `detached_mid_command` |
| `errorHint` | 给 agent 的自然语言指引 | `Inspect the page state before retrying; a blind re-run may submit twice.` |

### 非目标

- **不做**命令幂等日志（当前链路无传输层重试，见附录 A）
- **不做** BSK 协议层的 errorCode 扩展（不改 Rust 枚举，见 §四决策 1）
- **不做** `runWithSessionRecovery` 的修改（已核实正则精确，见附录 B）

---

## 二、现状核实（已完成，非假设）

| 结论 | 证据 |
|---|---|
| agent 看到的错误格式是 `code: message` 单行 | `adapter-host/src/bsk-cli.ts:327-334` `errorText()` |
| `BskRpcError` 只有 `code` / `message` / `data`，**没有 hint 字段** | `adapter-host/src/bsk/errors.ts:41-45` |
| BSK 扩展的错误码共 12 个，全是「发生了什么」，**没有「能否重试」维度** | `apps/extension/src/transport/types.ts:8-20` |
| BSK 扩展有 `RpcError.data.reason` 机制（已有 5 个 reason） | `apps/extension/src/transport/types.ts:22-28` |
| `errorText` 是**唯一**的错误出口，所有 CLI 失败都经过它 | `bsk-cli.ts:1223` `process.stderr.write(...)` |
| `BrowserTool` 把 CLI 失败收敛成 `opencli_execution_failed`，**丢失原始 code** | `BrowserTool.java:422-423` |

### 关键发现：错误信息在 Java 层被压平

```
扩展 {code:"cdp_failed", message:"Detached while handling command"}
  → Java 网关原样转发（BskCliRelay 不改 error body）
  → adapter-host 拿到 BskRpcError
  → CLI 输出 "Error: cdp_failed: Detached while handling command"
  → BrowserTool 捕获非零退出码 → 收敛成 "opencli_execution_failed"
  → agent 看到 ToolResultPayload.errorMsg = "opencli_execution_failed"
```

**最后一步把 code 和 message 全丢了。** 这是本次任务要解决的核心问题之一。

---

## 三、设计

### 3.1 分类表（`adapter-host/src/bsk/errors.ts` 新增）

新建 `classifyFailure(error): FailureClass`，把 `(code, message)` 映射成重试安全性：

```ts
export type FailureClass =
  | 'safe_to_retry'      // 失败发生在任何页面代码执行之前
  | 'unsafe_to_retry'    // 执行中途失败，结果未知
  | 'retry_after_fix'    // 需要先修正参数/状态
  | 'fatal';             // 重试无用

export interface FailureInfo {
  class: FailureClass;
  hint: string;
}
```

映射规则：

| 匹配条件 | class | hint |
|---|---|---|
| `cdp_failed` + `/Detached while handling command\|Inspected target navigated\|Target closed/` | `unsafe_to_retry` | `The page changed while the command was running. Inspect the page state before retrying; a blind re-run may repeat a write.` |
| `cdp_failed` + `/attach failed\|Debugger is not attached/` | `safe_to_retry` | `The debugger could not attach before any page code ran. Retrying is safe.` |
| `cdp_failed` + `/timed out/` | `unsafe_to_retry` | 同上（超时可能已经执行） |
| `not_found` + `/tab .* not found\|No tab with id/` | `safe_to_retry` | `The tab is gone. Re-run observe to pick a live tab, or create one with tab create.` |
| `not_found` + `/ref .* unknown/` | `retry_after_fix` | `The element reference is stale (the page changed). Run observe again to get fresh refs.` |
| `not_found` + `/session .* unknown/` | `safe_to_retry` | （已有自愈，提示保留即可） |
| `permission_denied` | `retry_after_fix` | `The tab is outside this session's Agent Window. Borrow it with tab borrow first.` |
| `invalid_params` | `retry_after_fix` | `Fix the arguments before retrying.` |
| `timeout` | `unsafe_to_retry` | `The command may still be running. Inspect the page before retrying.` |
| `extension_disconnected` | `safe_to_retry` | `The browser extension disconnected. Reconnect it, then retry; the previous command did not run.` |
| `cancelled` / `user_aborted` | `fatal` | `The user or caller cancelled this command.` |
| 其它 | `fatal` | `Retrying the same command is unlikely to help.` |

**为什么 `timeout` 归 `unsafe_to_retry`**：超时时命令可能已经执行完、只是应答丢了。这与 OpenCLI 把 `cdp_timeout` 归入 mid-execution 的判断一致。

### 3.2 输出格式（`bsk-cli.ts` 修改）

`errorText()` 改为：

```
Error: cdp_failed: Detached while handling command
Hint: The page changed while the command was running. Inspect the page state before retrying; a blind re-run may repeat a write.
Retry: unsafe
```

**设计理由**：

- 保留原有 `code: message` 第一行——不破坏现有任何解析
- `Hint:` 给 agent 自然语言指引
- `Retry:` 给机器可读的类别，agent 可以据此决策

`--json` 模式下改为结构化输出（已有 `root.json` 分支，见 `bsk-cli.ts:503-507`）：

```json
{
  "error": {
    "code": "cdp_failed",
    "message": "Detached while handling command",
    "retry": "unsafe",
    "hint": "The page changed while the command was running. ..."
  }
}
```

### 3.3 Java 层保留原始错误（`BrowserTool.java` 修改）

当前 `BrowserTool.java:422-423`：

```java
.failed(Boolean.TRUE)
.errorMsg("opencli_execution_failed")
```

改为从 CLI 的 stderr 里提取第一行 `Error: <code>: <message>`，保留为 `errorMsg`，并单独带 `errorCode`：

```java
.errorMsg(firstErrorLine)          // "cdp_failed: Detached while handling command"
.errorCode(extractedCode)          // "cdp_failed"
```

**风险**：这改变了 `errorMsg` 的内容，可能有前端或 prompt 依赖 `opencli_execution_failed` 这个固定值。**必须先 grep 确认。**

### 3.4 扩展侧：加 `data.reason`（可选，第二阶段）

BSK 已有 `RpcError.data.reason` 机制（5 个值）。可以给高频失败加更精确的 reason，例如：

- `cdp.ts` 的 attach 失败 → `data.reason = "attach_failed"`
- `frames.ts` 的 getFrameGraph 失败 → `data.reason = "frame_graph_failed"`

**但第一阶段不做**——adapter-host 靠 message 正则已经能分类。加 reason 是「更稳」，不是「必需」。

---

## 四、需要你决策的点

### 决策 1：错误分类放在哪一层？

| 方案 | 做法 | 优点 | 缺点 |
|---|---|---|---|
| **A（推荐）** | 只在 `adapter-host` 做，靠 `(code, message)` 正则 | 零协议改动，不碰 Rust | 依赖 message 文本，扩展改文案会失效 |
| B | 扩展侧加 `data.reason`，adapter-host 优先读 reason、回退正则 | 稳定 | 要改 30+ 个 handler，且 Rust 协议无 reason 枚举（是自由字段） |
| C | 扩展侧直接返回 `retry` 字段 | 最直接 | 改协议，Rust 不认，Java 网关要透传 |

**我推荐 A**：先拿到 80% 价值，B 作为后续加固。

### 决策 2：`errorMsg` 内容要不要改？

改 `BrowserTool.errorMsg` 会影响 agent 看到的内容。**需要先 grep 确认没有硬编码依赖。**

### 决策 3：`--json` 模式的错误输出格式

现在是 `Error: ...` 走 stderr。改结构化后，是否要保持 stderr 也输出人类可读版本？

**我建议两者都输出**：stderr 给人看，stdout 的 JSON 给程序解析。

---

## 五、实施步骤

| # | 步骤 | 文件 | 验证 |
|---|---|---|---|
| 1 | grep 确认 `opencli_execution_failed` 无硬编码依赖 | 全仓库 | 无引用或仅测试 |
| 2 | 新增 `classifyFailure()` + 单测 | `adapter-host/src/bsk/errors.ts`、`errors.test.ts` | 覆盖 §3.1 全部 11 条规则 |
| 3 | 改 `errorText()` 输出 Hint/Retry | `adapter-host/src/bsk-cli.ts` | CLI 测试：断言 stderr 三行格式 |
| 4 | `--json` 模式结构化错误 | `adapter-host/src/bsk-cli.ts` | 断言 stdout JSON 结构 |
| 5 | Java 提取原始 code | `BrowserTool.java` | 单测：断言 `errorMsg` / `errorCode` |
| 6 | 端到端验证 | 真实网关 + mock 扩展 | 制造 `detached_mid_command`，看 agent 收到的内容 |

### 每步的成功判据

- 步骤 2：`npx vitest run src/bsk/errors.test.ts` 全过
- 步骤 3：现有 293 个 adapter-host 测试**全过**（不破坏既有输出断言）
- 步骤 5：`mvn -pl Reactor-agent-domain test -Dtest=BrowserTool*Test` 全过
- 步骤 6：agent 能看到 `Hint:` 和 `Retry:`

---

## 六、风险与对策

| 风险 | 对策 |
|---|---|
| 现有测试断言 `Error: <code>: <message>` 精确匹配 | 保持第一行不变，新增行追加在后 |
| `BrowserTool.errorMsg` 改动影响前端 | 步骤 1 先 grep；若有依赖则保留原值，新增 `errorCode` 字段 |
| message 正则随扩展文案变化失效 | 分类表集中在 `classifyFailure()` 一处，改文案只需改一个文件；未匹配一律归 `fatal`（保守） |
| `timeout` 归类争议 | 保守归 `unsafe_to_retry`——宁可让 agent 多检查一次，也不让它重复提交 |

---

## 七、验收标准

1. `bsk --session x click @e1` 遇到 ref 失效时，agent 能看到 `Retry: fix` + `Hint: ... run observe again`
2. `bsk --session x click @e1` 遇到 debugger 中途掉线时，agent 能看到 `Retry: unsafe`
3. `--json` 模式下错误是结构化 JSON
4. `BrowserTool` 的 `errorMsg` 保留原始 code（若决策 2 通过）
5. adapter-host 现有 293 个测试 + 扩展 2445 个测试**零回归**

---

## 附录 A：为什么不做命令幂等日志

| 核实项 | 结果 |
|---|---|
| `adapter-host/src/bsk/client.ts` 有传输重试吗 | **没有** |
| Java 网关 `BskCliRelay` 有重试吗 | **没有** |
| 断连时在飞请求怎么处理 | `failAllPendingForConnection` **明确失败**，不是超时 |
| 扩展断连时会话怎么处理 | `cleanupAfterDisconnect` **立即销毁所有会话** |
| 断连后重试会怎样 | `runWithSessionRecovery` 补建**新会话**——已是安全的重试 |

**结论**：OpenCLI 的 journal 是为「CLI 带同一 id 重试」设计的。我们不重试，前提不存在。**将来若引入传输重试，再补 journal。**

## 附录 B：为什么不动 `runWithSessionRecovery`

| 检查 | 结果 |
|---|---|
| 正则 `/session .* unknown/` | 需要 `session` 在 `unknown` **之前** |
| `ref @e3 unknown for tab 4 in session xhs` 会误匹配吗 | **不会**（实测：`unknown` 在前，`.*` 方向不对） |
| 消息来源 | 仅 `shared.ts:179` / `session.ts:219` / `tabs.ts:238`，格式统一 |

**唯一理论风险**：将来有人写出 `"... unknown ... session X"` 顺序的消息。这需要主动违反现有惯例，不值得为它加复杂度。

## 附录 C：与 OpenCLI 的对照

| OpenCLI | 本次实现 | 差异 |
|---|---|---|
| `classifyExtensionError` 5 个 errorCode | `classifyFailure` 4 个 class | 我们只关心「能否重试」，不新增 errorCode |
| `errorHint` 字符串 | `hint` 字段 | 一致 |
| `UNKNOWN_OUTCOME_HINT` 常量 | 复用在 `unsafe_to_retry` 的 hint 里 | 一致 |
| 扩展侧直接产生 errorCode | adapter-host 靠 message 分类 | 我们不改协议（决策 1） |
