---
title: 工具层误判失败、重复加载与 Agent 状态隔离修复计划
status: draft
owner: wwz
created: 2026-11-23
last_reviewed: 2026-12-02
scope: Cute-agent / 工具失败判定 + skill_view 重复加载 + Agent 状态隔离 + 工具报错可诊断性
supersedes:
superseded_by:
---

# 工具层误判失败、重复加载与 Agent 状态隔离修复计划

> 2026-12-22 核查确认已完成/已被后续重构覆盖（文档状态未回填），归档。

> 目标：修复「工具成功却记成 HTTP 403 失败」「同一 skill 在同一会话被反复读取」「参数缺失报错
> 无法自诊断」三类工具层缺陷，把文件读取、OpenUI 目录、skill 加载三种状态改为按 Agent 隔离，
> 并给 Responses 协议下「工具调用被静默丢弃」补上可观测性。
>
> 结论先行：五个原始现象里 **只有 1 条是框架真 bug（P0，会污染执行事实）**，2 条是缺护栏，
> 2 条属于模型行为或用户脚本，本轮不改。协议升级（Spring AI 2.1 / Responses）不是这五条
> 现象的成因，但它引入了 1 个静默失败点，本轮只补日志、不改语义。

## 1. 背景

一次 S&P500 双均线回测会话（`session-1795441687436-4578`，run `2726`）暴露了 5 个「怪问题」。
用户据此怀疑：是不是最近两个提交（Spring AI 升到 2.1、切到 Responses 协议）把执行事实记错了。

核对结论：

- 账本本身是自洽的。41 次工具调用 = 41 个 `tool_call_id` = 41 条 `ai_agent_tool_invocation`
  = 41 条 working memory TOOL 行，一对一，没有重复也没有丢失。
- 但账本**确实会记错失败状态**，且这次就发生了一次，只是不在用户列的 5 条里。
- 协议升级不是这 5 条的成因。升级前（`run 2668`，11-21）同参数重复更严重：单个 `workspace_glob`
  被调 39 次。全库统计升级前重复率 1.048、升级后 1.136，升级没有让它变好，但它本来就不是升级带来的。

## 2. 现象与定性

| 编号 | 现象 | 定性 | 责任层 | 本轮处理 |
| --- | --- | --- | --- | --- |
| A | 工具成功却被记成 `tool result reports HTTP 403` | **缺陷（P0）**：正文子串误判污染执行事实 | 后端工具管线 | 修 |
| B | 同一会话内 `skill_view` 被同参数调用 6 次 | 缺陷（P1）：缺「已加载」护栏 | 后端工具层 | 修 |
| B2 | 状态文件按工作区共享，子 Agent 靠开关跳过 | 缺陷（P1）：状态粒度错误 | 后端状态存储 | 修 |
| C | `workspace_list` 对空目录只回 `(empty directory)` | 缺陷（P2）：反馈不完整，诱导反复试探 | 后端观测投影 | 修 |
| D | `path is required` 无法自诊断 | 缺陷（P3）：报错不带已收到键名 | 后端工具层 | 修 |
| E | `workspace_edit` 写入字面 `\n` | **非缺陷**：模型双重转义，工具按字面写入是对的 | 模型行为 | 只改描述 |
| F | 回测脚本 `cd backtest` 后路径假设错误 | **非缺陷**：用户脚本自身 bug | 用户脚本 | 不改 |
| G | 参数矩阵 `KeyError: '100'` | **非缺陷**：短均线 ≥ 长均线被跳过，31 组合属正确 | 用户脚本 | 不改 |
| H | Responses 下工具参数拼不完整会被静默丢弃 | 潜在风险（P4）：未触发，但无日志 | 流式解析 | 只补日志 |

## 3. 证据

### 3.1 P0：403 误判（确定缺陷）

代码位置：`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java:659`

```java
if (lower.contains("403") || lower.contains("forbidden")) {
    return "tool result reports HTTP 403";
}
```

这段是全文子串匹配，会把工具正文里的数字和行号当成 HTTP 状态码。

本次会话的两条受害记录：

| 工具行 id | 工具 | 账本状态 | `error_msg` | `tool_result` 实际内容 |
| --- | --- | --- | --- | --- |
| 22651 | `workspace_read` | `status=2` 失败 | `tool result reports HTTP 403` | `"ok":true`，完整 2966 行 JSON |
| 22660 | `workspace_read` | `status=2` 失败 | `tool result reports HTTP 403` | `"ok":true`，完整 490 行 Python |

触发原因是文件正文里出现了 `403 | borderWidth:2`（`build_report.py` 的代码行号）和含 `403` 的数字
（`results.json`）。同一行记录里 `tool_result` 写着 `ok:true`、`error_msg` 写着 HTTP 403，自相矛盾。

全库影响面（截至 2026-11-23）：

- `error_msg='tool result reports HTTP 403'` 共 **46 行**
- 其中 `tool_result` 里是 `"ok":true` 的有 **45 行**，即绝大多数是误判
- 按工具分布：`workspace_read` 15、`code_mode` 10、`WebSearch` 7、`host_cli` 4、`WebFetch` 3、
  `bash` 2、其余各 1
- 首次出现日期 2026-11-18，来源提交 `0c9cc833 refactor(tools): 收敛工具观测正文与失败投影`，
  **早于 11-23 16:21 的协议切换 5 天**

注意其中有一小部分是真故障，不能一刀切：

- `bash` 2 行：正文确实是 `meta:403`、`403 Access Denied`，是真实 HTTP 403
- `code_mode` 10 行里至少 1 行（id 21883）正文是 `"ok":false`，是真实失败
- `WebFetch` 3 行：正文是 `"ok":true`，但工具内部已把 403 归类成 `failureClass=access_forbidden`

这决定了修法：**不能简单删掉 403 判断**，必须区分「结构化字段声明的失败」和「正文里恰好出现 403」。

### 3.2 P1：skill_view 重复加载

同一 run 内 6 次同参数调用，分属 6 个不同 LLM 轮次，`tool_call_id` 全不同：

| 工具行 id | `llm_invocation_id` | 时间 | 参数 |
| --- | --- | --- | --- |
| 22630 | 17527 | 21:48:29 | `{"name":"html-report-design-system"}` |
| 22632 | 17528 | 21:48:35 | 同上 |
| 22634 | 17529 | 21:48:51 | 同上 |
| 22638 | 17530 | 21:49:24 | 同上 |
| 22641 | 17531 | 21:49:31 | 同上 |
| 22643 | 17532 | 21:49:44 | 同上 |

每次返回 9811 字符完整内容，6 次共约 59 KB 重复注入上下文。模型侧看到的是完整内容，不是截断，
所以不是「没读全才重读」，而是「每轮都重新确认一遍」。

同期配套动作显示真实动因：每次 `skill_view` 后面都跟着一次 `workspace_list`，而工作区当时是空的
（返回 `(empty directory)` 或只有 `.cute`），`backtest/` 目录直到 21:51 才出现。模型在等一件
还没发生的事，工具层没有给它「这个技能你已经读过了」的信号。

仓库里已有同类护栏可复用：

- `GetUiComponentsTool.ALREADY_LOADED_OBSERVATION`（重复调用时只替换 `llmObservation`，
  保留 `toolResult` / `llmData`）
- `ReactTurnCloseSupport.persistOpenUiCatalogState`（轮末持久化）
- `PrepareAgentContextAssembly.hydrateOpenUiCatalogState`（轮首恢复）
- `BaseAgent.clearReloadGuardsAfterCompaction`（压缩后清理）

但现有三个状态存储（`WorkspaceReadStateStore`、`OpenUiCatalogLoadStateStore`、
本轮要新增的 `SkillViewLoadStateStore`）粒度是错的，不能直接照抄。详见 3.3。

### 3.3 P1-2：状态粒度错误（确定缺陷）

现有实现把状态文件放在**工作区根**下，再用 `isSubAgent()` 决定子 Agent 是否跳过：

| 存储 | 文件位置 | 子 Agent 行为 |
| --- | --- | --- |
| `WorkspaceReadStateStore` | `{workspaceRoot}/.cute/read-state.json` | 跳过，只留内存 |
| `OpenUiCatalogLoadStateStore` | `{workspaceRoot}/.cute/openui-catalog-loaded.json` | 跳过，只留内存 |

这等于「全工作区共享一份，再用开关决定谁能用」。两个具体后果：

1. 子 Agent 永远无法跨轮记住自己读过什么，因为它的状态从不落盘。
2. 一旦某个会话没被正确标记为子 Agent，它就会和父会话共用同一份文件。

第 2 条的触发条件是真实存在的。用户从会话树点进子会话时，身份来自活跃任务：

```java
// PrepareAgentContextAssembly.java:241-251
Optional<RuntimeBackgroundTask> activeTask =
        tasklistPersistencePort.findActiveBackgroundTaskByChildSessionId(context.getSessionId());
activeTask.ifPresent(task -> bindActiveSubAgentTask(context, task));
```

而这条 SQL 只查运行中的任务（`background_task_mapper.xml:56-64`）：

```sql
WHERE child_session_id = #{childSessionId}
  AND status = 'running'
  AND deleted = 0
```

任务已结束时 `subAgentId` 不会被设置，`isSubAgent()` 返回 false。但此时工作区根已经
按血缘解析到了父会话目录（`WorkspaceService.resolveSessionWorkspaceRoot` 沿
`parent_session_id` 上溯）。结果就是：**一个没有子 Agent 标记的会话，用着父会话的工作区**，
于是读写的是父会话那一份状态文件。

正确做法是把粒度反过来：状态属于 Agent，不属于工作区。详见 Phase 2。

### 3.4 为什么身份用 sessionId 而不是 subAgentId

`SubAgentContextFactory.newChildSessionId()` 生成的是**确定性** id：

```java
public static String newChildSessionId(String agentId) {
    String id = CHILD_SESSION_ID_PREFIX + agentId;  // "sub_" + agentId
    return id.length() <= 64 ? id : id.substring(0, 64);
}
```

这带来一个关键性质：

| 场景 | sessionId |
| --- | --- |
| 子 Agent 被父 Agent 派发 | `sub_<agentId>` |
| 用户从会话树点进同一子会话 | `sub_<agentId>`，完全一致 |
| 子 Agent 任务结束后用户再进来 | `sub_<agentId>`，仍然一致 |

所以用 `sessionId` 做身份，用户独立打开子会话时天然能对上它自己那份状态，
不需要任何映射表，也不依赖「任务是否还在运行」。这正好消掉了 3.3 里那个漏洞。

另需说明：`AgentContext.forkForParallelTask` 看起来像并行 Agent，但它**在生产代码中
没有任何调用点**（只有 `src/test` 在用）。真实的并行工具由 `ToolExecutionPipeline`
把多个 `ToolCall` 交给线程池并发执行，**共用同一个 `AgentContext`**，不做 fork。
因此本轮不需要为 fork 设计额外身份维度。

### 3.5 P2：空目录文案

`ToolObservationFormatter.java:299` 对 `entries` 为空的 `workspace_list` 返回 `(empty directory)`。
现有测试 `ToolObservationFormatterTest` 未固定该文案，改动不影响既有断言。

### 3.6 P3：参数缺失报错

`AbstractWorkspacePathTool.java:50` 与 `:58` 都只抛 `path is required`，不带已收到的键名。
本次会话 `workspace_write`（id 22657）的 `input_json` 是合法完整 JSON，只是没有 `path` 键
（只有 `intent` 23 字和 `content` 22022 字），模型下一轮无从判断自己漏了什么。

### 3.7 P4：Responses 静默丢弃

`StreamResponseHandler.java:895` 的 `ToolCallAccumulator.toToolCall()`：

```java
if (!isCompleteObject(normalizedArguments)) {
    return null;
}
```

参数拼不成完整 JSON 时，该工具调用被直接丢弃且不打日志。本次 41/41 全部执行，未触发。
该闸门随 `4d8fd951` 引入。它不是这 5 条现象的成因，但属于「出问题查不到」的隐患。

## 4. 目标与非目标

### 4.1 目标

- 工具正文里出现 `403`、`1.94034`、`403 | borderWidth` 时，不再被判成 HTTP 403 失败。
- 真正的 HTTP 403（正文明确 `HTTP 403 Forbidden`、`status: 403` 或结构化 `ok:false`）仍然判失败。
- 每个 Agent、每个子 Agent 各有一份独立的状态目录（文件读取、OpenUI 目录、skill 加载）。
- 用户独立打开子会话时，能接上该子 Agent 自己那份状态。
- 同一 Agent 内重复 `skill_view` 时，只返回简短提示，不重复注入正文。
- 空目录反馈明确告知「可直接写入，无需反复列目录」。
- 参数缺失报错带上已收到的键名。
- Responses 工具参数不完整时留下可检索的 warn 日志。
- 每个修复都有可独立运行的回归测试。

### 4.2 非目标

- 不改 Spring AI 版本、不改协议默认值、不改 `ApiMode` 策略。
- 不改数据库 schema、不新增迁移。
- 不自动反转义 `\n`（会破坏「有人真想写字符串 `\n`」的语义）。
- 不按工具名 + 参数做全局去重执行（会改变语义，掩盖模型决策问题）。
- 不限制只读工具调用次数（会掩盖真实问题）。
- 不为 `forkForParallelTask` 设计额外身份维度（该方法是生产代码里的孤儿，见 3.4）。
- 不迁移旧的 `.cute/read-state.json` 与 `.cute/openui-catalog-loaded.json`（见 2.5）。
- 不批量改写历史 46 条误判账本（只出清单，需人工确认后再动）。
- 不顺手重构无关的 Agent、Memory、UI 模块。

## 5. 成功标准

- `ToolExecutionTruthfulnessTest` 新增用例：正文含 `1.94034`、`403 | borderWidth` 判成功；
  正文含 `HTTP 403 Forbidden`、结构化 `ok:false` 判失败。
- `AgentStateIsolationTest` 通过：主 Agent 与子 Agent 状态目录不同、互不可见、
  用户直聊子会话能读回自己的状态、压缩只清自己。
- `SkillViewTool` 新增用例：同 context 第二次同参数调用返回 `ALREADY_LOADED_OBSERVATION`，
  且 `toolResult` / `llmData` 仍保留完整内容；子 Agent 首次读取不受主 Agent 影响；
  `file_path` 分支独立；同批次并发只真正加载一次。
- `ToolObservationFormatterTest` 新增用例：空目录返回中文新文案。
- `AbstractWorkspacePathTool` 相关测试新增用例：缺 `path` 时报错包含已收到键名。
- `mvn test -pl Cute-agent-domain -am -DskipTests=false` 与
  `mvn test -pl Cute-agent-app -am -Dtest='SkillToolTest,AgentStateIsolationTest' -DskipTests=false` 全绿。

## 6. 实施顺序

### Phase 1：P0 收敛 403 失败判定

#### 问题

全文子串匹配把工具正文里的数字和行号当成 HTTP 状态码，导致成功结果被记成失败，
污染 `ai_agent_tool_invocation.status` 和 `error_msg`。

#### 改动

只改 `ToolExecutionPipeline.toolFailureSignal` 中的 403 规则，方法签名、递归结构和调用点
全部保持不变。

**必须保留递归。** 现有递归扫 `Map` / `Iterable` 全部 value 的行为不是多余设计：
`code_mode`（id 22382）的真实失败就是靠嵌套的 `{"bsk":{...,"ok":false,...}}` 捕获的。
去掉递归会漏掉这类真实失败，属于倒退。

因此只做一处最小替换——把第 659 行的宽松子串改成带 HTTP 上下文的严格匹配：

```java
// 改前
if (lower.contains("403") || lower.contains("forbidden")) {
    return "tool result reports HTTP 403";
}

// 改后
if (looksLikeHttp403(text)) {
    return "tool result reports HTTP 403";
}
```

新增私有静态方法 `looksLikeHttp403(String)`，用三条正则任一命中即判失败：

| 正则 | 命中示例 | 说明 |
| --- | --- | --- |
| `(?i)\bhttp(?:/[\d.]+)?[\s:]*403\b` | `HTTP 403`、`HTTP/1.1 403`、`HTTP 403 Forbidden` | 覆盖带版本号的响应行 |
| `(?i)\bstatus["']?\s*[:=]\s*["']?403\b` | `status: 403`、`status=403`、`"status":403`、`"status": "403"` | 结构化状态字段 |
| `(?i)\b403\s+forbidden\b` | `403 forbidden`、`403 Forbidden` | 状态码 + 原因短语 |

再加一条**双条件窄规则**，专门救 `bash` / `curl` 的原始输出：

| 条件 | 命中示例 |
| --- | --- |
| 同时含 `403` 与 `Access Denied`（忽略大小写） | `... 403 text/html 400  Access Denied Access Denied ...` |

用代码而非单条正则表达，可读性更好：

```java
if (text.contains("403") && lower.contains("access denied")) {
    return "tool result reports HTTP 403";
}
```

这条必须两个条件同时成立，单独出现 `403` 或单独出现 `Access Denied` 都不算。
误伤概率极低：要同时出现状态码和这句拒绝文案，基本只可能是真的被拒。

另外，`toolFailureSignal` 扫描 `Map` 时先看 `status` 字段（值为 403 直接判失败）。
递归是按 value 遍历的，`{"status":403}` 不会把键名带进正则，所以结构化结果需要单独判断。

必须**不**命中的真实样本（取自本机账本，全部是误判来源）：

| 样本 | 来源 | 说明 |
| --- | --- | --- |
| `1.94034` | `results.json` 夏普比率 | 小数里恰好含 403 |
| `403 \| borderWidth:2` | `build_report.py` 行号 | 行号前缀 |
| `unique 403 raw bytes` | `code_execution` 统计行 | 计数里含 403 |
| `"title":"# 403"` | `deep_search` 网页标题 | 标题就是 403 |
| `...a8a40369308a6517...` | 浏览器输出里的 SHA-256 | 哈希片段 |
| `meta:403` | `bash` 抓取结果 | 远端状态，非工具失败 |

最后一条依赖 `\b` 词边界：哈希里的 `403` 前后都是十六进制字符，因此不会命中。
注意 `meta:403` 不含 `Access Denied`，所以双条件窄规则也不会命中它——这条仍然按「不算失败」处理。

同时删除对 `forbidden` 的单独判断。真实失败几乎都会带 `403` 数字或结构化 `ok:false`；
只写 `forbidden` 而无状态码的场景极少，且保留它正是误判来源之一。

保留不变的部分：

- `ok == false` 判 `tool result ok=false`（最高优先级，先于 403）
- `MCP_COOLDOWN:` 前缀判断保持原样、保持最先
- `connection failed` / 连接失败、pytest 未执行两条规则不动
- 递归遍历 `Map` / `Iterable` 不动

注意：`bash` 的 `meta:403` 属于裸数字，改后不再判失败。这是可接受的取舍——`bash` 工具自身
已经通过退出码表达失败，正文里的 403 是它抓取到的远端状态，不是工具失败。若后续确认需要保留，
可在 `bash` 的结果结构里显式带 `httpStatus` 字段，而不是靠正文猜。

`bash` id 21725 的正文是 `https://www.mdpi.com/... 403 text/html 400 Access Denied`。
这是 curl 抓到真实 403 后的原始输出，格式里没有 `HTTP` 前缀、没有 `Forbidden` 字样，
靠三条正则都命中不了，**但会被上面的双条件窄规则捕获，继续判失败**。这条是本次唯一
「看起来要翻成成功、实际必须保留失败」的样本，已按用户要求用窄规则兜住。

另一个需要接受的取舍：`code_mode` 正文里出现的远端 403（如抓取 x.com 时的登录页）改后不再
判失败。这类结果的外层通常是 `ok:true` / `exit_code:0`，工具本身确实成功了。

#### 测试

文件：`Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionTruthfulnessTest.java`

新增 8 个用例，全部取自本机账本的真实样本：

| 用例 | 输入 | 期望 |
| --- | --- | --- |
| 小数含 403 | `{"ok":true,"metrics":{"sharpe":1.94034}}` | `failed=false` |
| 行号含 403 | `{"ok":true,"content":"403 \| borderWidth:2"}` | `failed=false` |
| 统计行含 403 | `{"ok":true,"stdout":"unique 403 raw bytes"}` | `failed=false` |
| 哈希含 403 | `{"ok":true,"data":"...a8a40369308a6517..."}` | `failed=false` |
| 真实 HTTP 403（带版本） | `{"ok":false,"message":"HTTP/1.1 403 Forbidden"}` | `failed=true` |
| 真实 HTTP 403（无版本） | `{"ok":false,"error":"HTTP 403 Forbidden"}` | `failed=true` |
| 结构化 status | `{"status":403}` | `failed=true` |
| 既有 ok=false 回归 | `{"ok":false,"message":"soft failure"}` | 保持 `failed=true` |

再加 3 个用例覆盖双条件窄规则：

| 用例 | 输入 | 期望 |
| --- | --- | --- |
| curl 原始 403 | `{"ok":true,"stdout":"https://x 403 text/html 400  Access Denied"}` | `failed=true` |
| 只有 Access Denied | `{"ok":true,"stdout":"Access Denied"}` | `failed=false` |
| 只有裸 403 计数 | `{"ok":true,"stdout":"meta:403"}` | `failed=false` |

同时保留现有 `failureTextInToolResultIsHardFailureEvenWhenStatusIsSuccess`（正文
`code_execution 403 forbidden`）——它仍应判失败，因为含 `403 forbidden` 组合。

#### 风险

`code_mode` 有 10 条历史记录依赖旧行为。改后：

- 3 条外层 `ok:true` 的翻成成功，这是正确结果
- 2 条外层 `ok:false` 仍判失败（`ok=false` 规则先命中）
- 其余是正文里带远端 403 的，改后不再判失败

`WebFetch` 的 3 条会继续判失败：它的 `message` 是「目标网页返回 HTTP 403 Forbidden」，
命中 `http...403` 正则。这符合语义——抓取确实失败了，且工具自己已标 `failureClass=access_forbidden`。

### Phase 2：P1 状态按 Agent 隔离

#### 问题

三个状态存储都把文件放在工作区根，再用 `isSubAgent()` 决定子 Agent 跳过（见 3.3）。
这导致子 Agent 永远无法跨轮记住自己的状态，且未标记的子会话会与父会话共用文件。

目标：**每个 Agent、每个子 Agent 都有属于自己的一份状态，各用各的；
用户独立打开子会话时也能正常接上。**

#### 改动

**2.1 状态目录按 Agent 分**

新增一个极小的公共工具（建议放在 `Cute-agent-domain/.../runtime/tool/state/AgentStatePaths.java`）：

```java
public final class AgentStatePaths {
    // {workspaceRoot}/.cute/agent-state/{safeSessionId}/
    public static Path agentStateDir(String workspaceRoot, String sessionId);
    // 文件名安全处理，复用 WorkspacePaths 里已有的非法字符正则
    public static String safeSessionId(String sessionId);
}
```

目录结构：

```
{workspaceRoot}/.cute/agent-state/
    session-1795441687436-4578/     <- 主 Agent
        read-state.json
        openui-catalog-loaded.json
        skill-view-loaded.json
    sub_agent-a1b2/                 <- 子 Agent A
        read-state.json
        ...
    sub_agent-c3d4/                 <- 子 Agent B
        ...
```

身份 = `context.getSessionId()`。理由见 3.4。

**2.2 三个存储统一改造**

共同规则：

- 路径从 `{workspaceRoot}/.cute/xxx.json` 改为 `{workspaceRoot}/.cute/agent-state/{safeSessionId}/xxx.json`
- **删除所有 `isSubAgent()` 跳过逻辑**
- `sessionId` 为空时不落盘（只留内存），与现有对空 `workspaceRoot` 的处理一致

| 存储 | 文件 | 改动 |
| --- | --- | --- |
| `WorkspaceReadStateStore` | `read-state.json` | `storeFile()` 改用 `AgentStatePaths`；`persist` / `hydrate` / `clear` / `clearPersisted` 去掉 `isSubAgent()` |
| `OpenUiCatalogLoadStateStore` | `openui-catalog-loaded.json` | 同上；`AgentContext.loadedOpenUiCatalogVersion` 继续作为内存态 |
| `SkillViewLoadStateStore`（新增） | `skill-view-loaded.json` | 结构对齐另两个；key = `skillName` 或 `skillName#file_path`；value = 内容 hash |

**2.3 子 Agent 链路要单独接**

子 Agent 走 `SubAgentRunner`，**完全不经过** `PrepareAgentContextAssembly`
和 `ReactTurnCloseSupport`。只改主链路覆盖不到子 Agent。

需要在 `SubAgentRunner` 补两个动作：

1. child context 建好后、开始跑之前：hydrate 三个存储
2. 子 Agent 收尾时（与 `persistSubWorkingMemory` 同一段收口）：persist 三个存储

**2.4 压缩后只清自己的**

`BaseAgent.clearReloadGuardsAfterCompaction` 现在清的是工作区根的文件。
改为清当前 `sessionId` 对应目录下的三个文件，不影响其他 Agent。

`clearPersisted(String workspaceRoot)` 这类「按工作区根清理」的签名会失去意义，
改为按 `(workspaceRoot, sessionId)` 清理。注意它被 pre-run 压缩调用，
那时没有 `AgentContext`，调用方需要显式传 `sessionId`。

**2.5 旧文件处理**

旧的 `.cute/read-state.json` 和 `.cute/openui-catalog-loaded.json` 直接忽略，不迁移。
代价是升级后第一次会重新读一次文件、重新加载一次 OpenUI 目录，之后恢复正常。
不写迁移脚本。

#### 测试

新增文件：`Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentStateIsolationTest.java`

| 用例 | 期望 |
| --- | --- |
| 主 Agent 与子 Agent 目录不同 | 两个 `Path` 不相等，且都在 `agent-state/` 下 |
| 子 Agent 落盘 | `sub_xxx/read-state.json` 存在，父目录下没有同名文件 |
| 用户直聊子会话读到自己的状态 | 用 `sub_xxx` 建 context，hydrate 能读回子 Agent 写的内容 |
| 主 Agent 读不到子 Agent 状态 | 主 context hydrate 后不包含子 Agent 的条目 |
| sessionId 为空 | 不抛异常、不落盘 |
| 压缩只清自己 | 清 `sub_xxx` 后，`session-xxx` 的文件仍在 |

需要调整语义的现有测试（它们现在断言「子 Agent 不落盘」，要反过来）：

- `WorkspaceReadStateCrossTurnTest`
- `OpenUiCatalogLoadStateStoreTest`
- `GetUiComponentsToolTest`

#### 风险

- **磁盘文件变多**：每 Agent 一个目录、三个文件。子 Agent 通常个位数，可忽略。
- **路径长度**：`sessionId` 最长 64 字符（子会话截断到 64），加固定前缀仍在 Windows
  260 字符限制内；`agent-state` 比原来的 `.cute` 多 12 字符，需用真实 `workspaceRoot`
  在测试里验证一次。
- **切换后首次全量重读**：见 2.5，只发生一次。

### Phase 3：P1 skill_view 已加载护栏

#### 问题

同一会话内同参数重复加载，重复注入约 59 KB 正文，且不改变模型下一轮决策。

#### 改动

依赖 Phase 2 的 `SkillViewLoadStateStore`。

1. `SkillViewTool` 增加 `loadStateStore` 依赖
   - `skillKey = skillName`（无 `file_path`）或 `skillName + "#" + file_path`
   - 内容 hash 与已记录一致时返回 stub
2. stub 构造照抄 `GetUiComponentsTool.stubPayload`：
   - `toolResult` / `llmData` 保留完整内容（账本和 UI 不丢数据）
   - 只把 `llmObservation` 替换成 `ALREADY_LOADED_OBSERVATION`
3. 并发占位：同一批次可能有两个相同调用并发执行。按 key 在 `AgentContext` 里
   `putIfAbsent` 一个 `CompletableFuture` 占位：只有占位成功的那一路真正加载，另一路
   等待并复用它的结果（正文仍完整保留，只替换 `llmObservation`）。加载失败或超时则回退为自己加载
4. `AgentContext` 新增内存态 `loadedSkillViewKeys`（`Map<String,String>`，
   `@JSONField(serialize=false)`），子 Agent / fork 构造时置空
5. `AgentToolCollectionFactory.registerSkillTools` 注入新 store

`ALREADY_LOADED_OBSERVATION` 文案（含压缩逃生口）：

```
This skill was already loaded earlier in this session; its full content is in the
earlier tool_result. Reuse that instead of calling skill_view again. If that
tool_result is no longer in your context (for example after compaction), call
skill_view once to reload it.
```

#### 测试

文件：`Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/SkillToolTest.java`

| 用例 | 期望 |
| --- | --- |
| 同 context 二次调用同 name | 第二次 `llmObservation` 等于 `ALREADY_LOADED_OBSERVATION` |
| 二次调用仍保留正文 | 第二次 `llmData.content` 与第一次一致 |
| 不同 `file_path` | 各自独立，不互相 stub |
| skill 内容变化 | hash 不一致时重新返回全文 |
| 子 Agent 独立 | 主 Agent 读过不影响子 Agent 首次读取 |
| 同批次并发两次相同调用 | 只有一次真正加载 |

#### 风险

- 模型可能真的需要重读，逃生口已在文案里给出。
- 压缩后会清空状态，模型可正常重读。

### Phase 4：P2 空目录文案

#### 改动

`ToolObservationFormatter.java:299` 的 `"(empty directory)"` 改为中文：

```
（空目录）会话刚开始时工作区是空的，可以直接写入文件，不需要反复列目录确认。
```

只改这一行返回值，不动其他分支。

#### 测试

`ToolObservationFormatterTest` 新增一个用例，断言空 `entries` 返回上述文案且包含 `可以直接写入`。

#### 风险

该文案会进入模型上下文，长度从 17 字符涨到约 36 字符。仅空目录场景触发，影响可忽略。

### Phase 5：P3 参数缺失报错可诊断

#### 改动

`AbstractWorkspacePathTool.java:50` 与 `:58` 两处，把固定字符串改为带键名：

```java
"path is required (received keys: " + params.keySet() + "; required: [path])"
```

`requireAllowedPath` 同时接受 `path` 和 `file_path`，报错里 required 写 `[path] or [file_path]`。

#### 测试

新增 `AbstractWorkspacePathToolTest`（或用现有 workspace 工具测试），断言：

- 传 `{"intent":"x","content":"y"}` 时报错包含 `received keys` 和 `intent`
- 报错包含 `required`

#### 风险

报错文本会进入账本 `error_msg`（`trimText(..., 2000)`），长度仍远低于上限。

### Phase 6：P4 Responses 静默丢弃补日志

#### 改动

`StreamResponseHandler.ToolCallAccumulator.toToolCall()` 在 `isCompleteObject` 返回 false 时，
打一条 warn，带 `name`、已累积参数长度、参数尾部 120 字符：

```java
log.warn("{} drop incomplete tool call: name={}, argsLength={}, tail={}",
        requestId, name, normalizedArguments.length(), StringUtils.right(normalizedArguments, 120));
```

不改返回 `null` 的语义，不改任何判定逻辑。

#### 测试

新增用例：喂入被截断的参数 delta，断言最终 `toolCalls` 为空且日志包含 `drop incomplete tool call`。
若现有测试基建不便断言日志，则退化为断言行为不变（仍为空）+ 代码评审确认日志存在。

#### 风险

无行为变化。日志量取决于异常频率，正常会话为零。

### Phase 7：P5 workspace_edit 描述补充

#### 改动

`WorkspaceEditTool.getDescription()` 在 Usage 列表末尾追加一条：

```
- new_string 按字面写入，不解析反斜杠转义；需要换行请直接写真实换行。
```

只加一行文案，不改行为。

#### 测试

`WorkspaceReadToolDescriptionTest` 同目录下新增断言，或直接在现有描述测试里补一条 `contains`。

## 7. 历史数据处置（不在本轮自动执行）

46 条 `error_msg='tool result reports HTTP 403'` 中，45 条 `tool_result` 是 `ok:true`。
建议流程：

1. 先 dry-run 出清单（run_id、tool 行 id、tool_name、时间）
2. 只翻「`tool_result` 含 `ok:true` 且 `error_msg` 为 403 误判」的行
3. 人工确认后再执行，不静默改库

`bash` 的 2 条真实 403、`code_mode` 的 `ok:false` 行、以及 `WebFetch` 的 3 条真实抓取失败，
都必须排除。翻库前先按工具名 + `tool_result` 内容逐条人工确认。

## 8. 验证命令

```bash
# 领域层全量（含 ToolExecutionTruthfulnessTest / ToolObservationFormatterTest）
mvn test -pl Cute-agent-domain -am -DskipTests=false

# 工具层定向
mvn test -pl Cute-agent-app -am -Dtest='SkillToolTest,AgentStateIsolationTest' -DskipTests=false

# 状态隔离相关存量测试
mvn test -pl Cute-agent-app -am -Dtest='WorkspaceReadStateCrossTurnTest,OpenUiCatalogLoadStateStoreTest,GetUiComponentsToolTest' -DskipTests=false

# 编译快速反馈
mvn -pl Cute-agent-domain -am compile -DskipTests
```

## 9. 回滚方式

七个 Phase 相互独立，均可用单个 commit 回滚。全部无数据库迁移。
Phase 2 回滚后旧状态文件会被重新使用，升级期间多读一次的影响自动消失。

## 10. 待确认

已确认（2026-11-23 ~ 11-24）：

1. **Phase 1 窄规则**：采用 `403` + `Access Denied` 双条件窄规则，`bash` 的 curl 原始 403
   继续判失败。
2. **Phase 3 提示语**：`ALREADY_LOADED_OBSERVATION` 包含压缩逃生口。
3. **Phase 2 状态粒度**：改为每个 Agent 一个状态目录，`WorkspaceReadStateStore`、
   `OpenUiCatalogLoadStateStore`、新增的 `SkillViewLoadStateStore` 三处一起改。
4. **Phase 4 文案语言**：用中文。

无待确认项。

## 11. 后续修订（2026-12-02）

Phase 1 的「保留全量递归」只适用于普通工具。`WebSearch` / `web_search` 已在
`ToolExecutionPipeline` 中改为按工具名隔离的窄判定：只检查顶层 `ok`、`status` 和
`error` / `errorMsg` / `error_message`，不递归扫描 `hits[].title/snippet/url` 与 `summary`。
原因是搜索结果正文本身就是不可信数据，命中标题或摘要里的 `HTTP 403` 会把成功搜索误判成失败；
真实 provider 失败仍由 `WebSearchTool` 返回的失败 payload 表达。其他工具继续保留递归扫描。
详见 `docs/architecture/tool-execution-truthfulness-contract.md`。
