# 038 · openui 修复意图（repair intent）

**状态**：已实施（2026-10-18。v4：意图只剩 REPLACE 块，ARG 废弃；③ 整段兜底停用，改为重试循环。
2026-11-15 v5：最终校验失败时保留最后一帧已渲染界面，不再切回原文）
**日期**：2026-10-18
**上游**：`036-openui-integration-execution.md` §6（Autofix 接入）、`037-openui-program-persistence.md`
**方案版本**：v4（全量输入 + REPLACE 意图 + 重试循环）。v1 是"只发几条语句 + 整条重写"，已废弃，理由见 §2.2。

---

## 1 · 方案

```text
前端：isRenderableProgram() = false
  ↓ 整段原文 + 错误信息
模型（主 agent 模型目录）
  ↓ 修改意图：改哪条语句、改哪个位置、从什么改成什么
前端：按意图增量改原文 → 全量 parse 验收
  ├─ 通过 → 采用 + 意图落库
  └─ 不过 → 带失败原因重试（有上限）→ 仍失败 → 保留最后一帧（v5）
```

关键点：**输入是全量，输出是意图**。

- 输入全量 → 模型看得到引用关系、`$` 状态声明、整体布局，不会瞎猜
- 输出意图 → 模型只给 SEARCH/REPLACE 块，**能动的范围被 `SEARCH` 的长度上限框死**，
  碰不到块之外的任何字符

### 1.1 兜底策略变更（v3，2026-10-18 定）

**③ Thesys 整段修复不再启用**。② 验收不过 → **带失败原因重试**：

- 重试上限：`intent-max-retries`（默认 2，即同一错误最多 3 次模型调用）
- 重试请求必须带回失败反馈：哪条意图被作废、为什么（SEARCH 不唯一 / SEARCH
  对不上 / 不唯一 / 最终 parse 的错误信息）——失败反馈是重试成功率的主要来源
- 每轮重试都**从原始原文重新应用**，失败轮的意图全部丢弃；只有最终通过验收那轮的意图落库
- 重试耗尽仍失败 → 保留最后一帧已渲染界面；没有历史帧时才显示“暂不可用”（v5）
- Thesys 链路代码保留、配置不启用，未来要恢复只改开关

连带修正：原 v2 规定 `incomplete` 的程序直走 ③。③ 停用后，`incomplete` 也交给
② 尽力而为——意图只剩 REPLACE 块（v4），**不需要 statementId**，模型拿全量原文 +
`no-root` 信息仍可输出 SEARCH/REPLACE。修不好就是降级，不会更糟。

### 1.2 展示层静默收口（v5，2026-11-15）

修复算法不变，只调整最终校验失败时的展示顺序：

1. 流式阶段照常把已到达的程序交给 Renderer，让用户先看到界面。
2. 程序块结束后校验失败，**不把错误的最终文本重新交给 Renderer，也不卸载 Renderer**；
   继续使用最后一帧实际产出 `root` 的程序和原流式状态。
3. AutoFix 在后台执行；修复结果通过前端全量 parse 验收后，才原位替换成修复版并结束流式状态。
4. 修复彻底失败仍保留最后一帧；只有首次打开历史消息、本来就没有可保留画面时，
   才显示“正在准备界面/暂不可用”，原始内容收进按需展开入口。

## 2 · 为什么是这个形状

### 2.1 四种方案的取舍

| 方案 | 输入 | 输出 | 模型上下文 | 失控风险 |
|---|---|---|---|---|
| ③ 整段 Autofix（现役） | 全量 | 全量 | 好 | 有 |
| v1 只发几条 + 整条重写 | 几条 | 几条 | **差** | 有 |
| 参数级 patch（曾用名 ARG） | 几条 | 极少量 | **差** | 小 |
| **v4 全量 + REPLACE 块（本方案）** | **全量** | **少量** | **好** | **中，靠 §5.1 约束压** |

v1 的问题是上下文：只给一条语句，模型不知道 `$op` 的取值域、`$display` 在哪声明，只能猜。
v4 保留了 v1 的输出优势，同时把上下文补回来。

**v4 相对 v2/v3 的取舍（用户拍板）**：删掉 ARG（结构化参数意图），只留 REPLACE 块。
代价是放弃了 ARG 的"零漂移"优势——模型只能填一个参数值、结构上碰不到别处的保护没了，
漂移防线完全落在 §5.1 的外挂约束上。换来的是**只有一种意图格式**：模型不用在两种
op 之间挑（真实数据里它大概率偷懒全用 REPLACE），解析、测试、重放各少一整套分支。

### 2.2 为什么废弃 v1（实测得出的理由）

见 §3.4：**parser 只验语法和类型，不验语义**。"能渲染" ≠ "还是原来那个界面"。
只要给模型"重写整条语句"的自由，它就能顺手改运算符、简化参数、删减内容，而验收全部放行。

v2 用**限制模型的输出形态**（只能给意图，不能重写）从根上消掉这类风险——
前端按意图精确执行，模型碰不到意图之外的任何字符。

v4 只留 REPLACE 后，这个"从根上消掉"降级为"用约束压住"：§3.4 的语义漂移风险
（改运算符、简化参数、删减内容）重新回到 REPLACE 能表达的范围内，
**§5.1 的五条外挂约束成了唯一防线，一条都不能省**。

## 3 · 硬约束

### 3.1 后端没有 parser

`@openuidev/lang-core` 是 Node 包，只存在于 `ui/`。Java 侧只有 `OpenUiResources` 那几份静态
文本，**无法判断一段 DSL 能否渲染**。

推论：**验收和意图执行都必须在前端做**。后端只能透传模型的意图输出。

### 3.2 `incomplete` 的程序拿不到 statementId

实测（用 `spec.json` + `createParser` 跑四种坏程序）：

| 场景 | `errors[].statementId` |
|---|---|
| `unknown-component`（用了不存在的组件） | 有 |
| `type-mismatch`（如 `Text` 的 size 越界） | 有 |
| `excess-args`（参数过多） | 有 |
| **解析中断（`incomplete: true`）** | **无**，只有一条 `no-root` |

这条与方案无关，是 parser 的天花板。`incomplete` 的走本地纠偏（①），② 用 REPLACE 尽力而为（§1.1）。

### 3.3 组件库有两份，该用哪份

| 文件 | 大小 | 形态 | 给谁 |
|---|---|---|---|
| `openui-cloud-config.txt` | 53KB | `]]>openui:config` JSON | 只给 Thesys |
| `components-extended.txt` | 13.6KB | 自然语言签名 | 给模型 |
| `prompt-resident.txt` | 10.2KB | 语法 + action 说明 | 给模型 |

通用模型用后两份（合计 ≈24KB）。

### 3.4 验收的盲区（实测，这是 v2 存在的理由）

| 模型干了什么 | `isRenderableProgram` |
|---|---|
| 把 `$op == "+"` 改成 `$op == "add"` | **通过** |
| 丢掉 `Text` 后 5 个参数（semibold / tabularNums 全没） | **通过** |
| 语句和它的引用一起删掉 | **通过** |
| `Text` 换成 `Title` | 挡住 |
| 删掉语句但引用还在 | 挡住 |

**结论**：语法验收挡得住"崩坏"，挡不住"静默改成另一个界面"。
所以不能只靠验收，必须限制模型能动的范围。

## 4 · 数据流

```text
前端（有 parser）
  1. isRenderableProgram() → false
  2. normalizeOpenUiProgram()                 ← ① 已落地，命中就结束
  3. diagnoseProgram() → { errors[].{code,message,statementId,path}, orphaned, incomplete }
     └─ POST /api/agent/openui/repair { program, mode:"intent", diagnosis }
        （incomplete 也照发：REPLACE 块不需要 statementId，见 §1.1）
后端（无 parser）
  4. system = prompt-resident.txt + components-extended.txt（≈24KB）
     user   = 整段原文 + 逐条错误说明
  5. LlmCompletionPort.complete() → 模型输出 SEARCH/REPLACE 块
  6. 原样透传（后端不做任何改写，也不做"像不像 DSL"的正则判断）
前端
  7. applyIntents(原文, blocks)    ← 切块 + 五条约束校验 + 从后往前替换
  8. isRenderableProgram(结果)    ← 通过才采用
  9. 不过 → 带失败原因重试（上限见 §1.1）→ 仍失败 → 保留最后一帧（v5）
```

## 5 · 意图格式：只有 REPLACE 块

块式、零 JSON 转义。DSL 里全是双引号（`$op == "÷"`），JSON 转义小模型必翻车。

REPLACE 用 edit tool 形态（模型在训练数据里见过，比自造格式稳）：

```
<<<<<<< SEARCH
Text($display + "", "3xl", null, "semibold", false, false, true)
=======
Text($display + "", "lg", null, "semibold", false, false, true)
>>>>>>> REPLACE
```

- **替换**：SEARCH/REPLACE 常规用法
- **插入**：SEARCH 当锚点、REPLACE 带新内容
- **删除**：REPLACE 为空
- **这不是 JSON**：纯文本块式格式，DSL 原文零转义；是否改 JSON 见 §10.7
- **op 白名单**：只认 SEARCH/REPLACE 块；块外的其余行一律丢弃（允许模型多说废话）
- **SEARCH 匹配本身就是防幻觉闸门**：模型凭记忆复述的原文与实际对不上 → 整块作废，
  不会改到别处。v2 的 `ARG ... from` 字段不再需要。

### 5.1 `REPLACE` 必须外挂的约束

字符串替换给了模型"改任意范围"的自由，§3.4 的语义漂移风险全部回到它身上——
**v4 只剩这一道防线，五条约束一条都不能省**：

1. **`SEARCH` 必须在原文中唯一出现** —— 不唯一就作废。这是防"替换到别处"的唯一可靠手段。
2. **`SEARCH` 长度上限**（不超过一条语句）—— 挡住"整段重写"，把漂移风险关进笼子。
   ARG 删掉后这条是**唯一**限制模型改动范围的机制，建议从严执行。
3. **替换块数量上限**（建议 ≤3）。
4. 多个块**不得重叠**，按出现位置**从后往前**应用（避免前一块的替换破坏后一块的定位）。
5. 应用后照常过 `isRenderableProgram`。

### 5.2 已知失败模式：`SEARCH` 对不上

edit tool 的头号失败就是 "search block not found" —— 模型凭记忆复述的原文与实际有出入
（缩进、空格、引号写法）。这是**失败率**问题不是**安全**问题：对不上就作废该条、
本轮结束统一验收，不过则进重试循环（§1.1）。

可选缓解（先看真实失败率再决定是否做）：空白归一化后重试、让模型附带行号辅助定位。

## 6 · 后端

### 6.1 复用主 agent 的模型目录（用户选型）

已确认的接口（都在 `domain/.../runtime/llm/`）：

- `LlmModelCatalog.resolve(String modelRef)` → `Optional<LLMSettings>`，
  传 `LlmModelCatalog.DEFAULT_MODEL`（`"default"`）取默认绑定；真相源是 DB 管理台，不是 yml。
- `LlmCompletionPort.complete(LlmRequest)` → `LlmResponse`，非流式。
- `LlmRequest` / `LlmMessage` / `LlmResponse` 都是 `@Builder(toBuilder = true)`。
- `RoleType` = `USER` / `SYSTEM` / `ASSISTANT` / `TOOL`。

**不污染账本**：`SpringAiLlmCompletionAdapter`（`LlmCompletionPort` 的实现）里没有任何
Ledger / `LlmInvocation*` 引用——写账本是上层 `LLM` 门面干的事。

注入 `LlmCompletionPort` 即可，由 Spring 决定具体实现（可能带 `LlmResilientCompletionPort`
重试装饰），不要在 autofix 里自己挑。

### 6.2 新增类

| 位置 | 内容 |
|---|---|
| `domain/.../runtime/openui/OpenUiIntentParser.java` | 把模型输出解析成 REPLACE 块列表（块外内容一律丢弃） |
| `domain/.../runtime/openui/OpenUiRepairIntent.java` | 意图 record（searchText / replaceText） |
| `domain/.../runtime/openui/OpenUiDiagnosis.java` | 前端诊断的入参模型 |
| `OpenUiAutofixService` | 加 `mode` 分派：`intent` 走新链路，`whole` 保留但不启用 |

配置项：`autobots.autoagent.openui.autofix.intent-enabled`（默认关，灰度用）。

### 6.3 Prompt 要点

- system：`prompt-resident.txt` + `components-extended.txt` 全文
- user：整段原文 + 逐条错误（code / message）+ 意图格式说明 + 2 个 REPLACE 块示例
- 明确要求：
  - 只输出 SEARCH/REPLACE 块，不要解释、不要代码块围栏
  - **最小修改**：SEARCH 只圈出报错的那一小段，其他一律不要动
  - 修不了的错误就别输出块（重试耗尽后降级）
- `temperature = 0`（修 DSL 要确定性）

## 7 · 前端 `applyIntents()`

```ts
function applyIntents(source: string, blocks: ReplaceBlock[]): string | null
```

先逐块校验、后统一应用（任一块校验失败则该块作废，不回滚已通过的）：

1. **解析块**：从模型输出中按 `<<<<<<< SEARCH` / `=======` / `>>>>>>> REPLACE` 切块，
   块结构残缺（缺标记、无分隔）整块丢弃
2. **唯一性校验**：`SEARCH` 文本在原文中出现次数必须为 1，否则整块作废
3. **长度校验**：`SEARCH` 超过一条语句的规模 → 作废（挡整段重写）
4. **数量校验**：块数 > 3 → 超出的丢弃（或整轮判失败，实施时定死一种）
5. **重叠校验**：多个块的原文位置不得重叠
6. **应用**：按原文位置**从后往前**替换（避免前一块破坏后一块的定位）
7. 全部应用完 → `isRenderableProgram()`，不通过则本轮全部丢弃、带失败原因重试（§1.1）

**SEARCH 匹配本身就是防幻觉闸门**（v2 的 `from` 字段已删）：模型可以猜错位置——
复述的原文对不上就找不到、不唯一就作废——但**不能凭空编造原文来改**。
找不到就不改，最多是"没修好"，不会"改坏"。

## 8 · 成本

| | ③ 整段 | v4 REPLACE 意图 |
|---|---|---|
| 组件库 prefill | 53KB | ≈24KB |
| 程序输入 | 全量 | 全量（不变） |
| **输出** | 全量重写 | **几个 SEARCH/REPLACE 块** |

（REPLACE 块要输出 SEARCH + REPLACE 两份文本，改大块时输出量接近语句本身的 2 倍，
但相对整段重写仍然省——SEARCH 圈住的只是出错的那一小段。）

省的是**输出**。输出 token 通常比输入更贵也更慢（decode 逐 token 串行，prefill 可并行），
所以省在刀刃上，但别指望数量级差距。

小程序上收益有限——固定组件库开销本来就占大头（见 `036` §6.5）。
**真正的收益在体感**：换成自己的模型后能开流式，用户不必干等。
（③ 已停用，表中该列仅作成本对照。）

## 9 · 风险与未决

- **`REPLACE` 的表达力与安全是反比（v4 下无解，只能压）**：删掉 ARG 后，§3.4 的
  语义漂移风险（改运算符、简化参数、删减内容）全部由 REPLACE 承接，压住它全靠
  §5.1 那五条外挂约束——尤其"唯一出现"和"长度上限"两条，**是唯一防线，不能省**。
- **模型幻觉**：靠 SEARCH 唯一性校验挡住（§7 第 2 步）。
- **重试循环的成本上限**：重试不是免费的。上限（§1.1）+ 失败反馈是硬约束；
  连续多轮意图全作废说明错误超出模型能力，应放弃降级而不是继续烧钱。
- **循环依赖检查**：`OpenUiAutofixService` 在 domain 层，注入 `LlmCompletionPort`（domain 接口）
  方向正确；但要确认 `LlmModelCatalog` 的构造不反过来依赖 openui 包。
- **未决**：单条修复最多允许几条意图；意图执行部分成功时是否采用（目前设计是采用，靠验收兜底）。

## 10 · 持久化与重放

### 10.1 动机

修复结果目前只存在前端内存里：`OpenUiMarkdown.tsx` 的 `repairedCache`（模块级 Map，最近 50 条）。
页面刷新、切会话、换设备 → 缓存清空 → 重新判定 → **再打一次修复**（按次计费）；
等待期间没有历史帧，显示“正在准备界面”，不直接展开原文（v5）。

把编辑意图存进 DB 后，前端重放即可复现修复结果，不必再调模型。

### 10.2 存意图 vs 存修复后的整段

| | 存意图 | 存修复后的整段 |
|---|---|---|
| 体积 | 几行 | 整段程序 |
| 可审计 | 能看出改了什么 | 只能看到结果 |
| 原文变了 | `SEARCH` 对不上 → 自动作废 | 无从发现，直接覆盖原文 |
| 模型不确定性 | 无（重放是纯函数） | 下次修复可能给不同结果，前后不一致 |

**存意图**。而且它天然带 `SEARCH` 校验，原文一旦变动会自动失效，不会脏覆盖。

### 10.3 key 的设计：用 `programHash` 而不是只靠 requestId

用户提的是按 `requestId` 拉取。但意图的 `SEARCH` 是**针对特定原文**的，
所以真正该做主键/校验的是**原文本身**：

```text
session_id + message_id + program_hash   （program_hash = 原文规范化后的哈希）
```

- 重放时先算当前原文 hash，与存储值不符 → 原文已变，意图作废
- `requestId` 只能定位"哪次请求"，定位不了"这段程序"，且一次请求可能对应多次修复
- 项目里 `messageId` 已存在（`ui/src/types/message.ts`），可直接用

### 10.4 表（手工迁移，项目无 Flyway/Liquibase）

`db/migrations/YYYYMMDD_openui_repair_intent.sql`：

```text
ai_agent_openui_repair_intent
  id, session_id, message_id, program_hash, intent_index,
  search_text, replace_text,
  model, created_at
  INDEX(session_id, message_id, program_hash)
```

（v4 只剩 REPLACE 块，原 op / statement_id / path 字段删除；`search_text` /
`replace_text` 对应块的 SEARCH / REPLACE 内容。）

`intent_index` **必填**：多个块之间有顺序依赖（后面的 `SEARCH` 可能落在前面替换
结果上），重放必须按存储顺序应用。

**重放拉取的是该 key 下全部块**（按 `intent_index` 升序），一次修复可能含多个
REPLACE 块，全部拉回后在前端按序一次性重放——不是只拉一条。

### 10.5 三条约束

1. **只存通过验收的意图** —— 应用后 `isRenderableProgram` 通过的才落库，失败的连同修复一起丢弃。
2. **重放必须幂等** —— 原文 + 意图 → 结果确定（纯函数），所以重放 N 次结果一致。
3. **必须保留原文 + 留回退出口** —— 见 §10.6。

### 10.6 风险：错误的修复会被永久固化

这是持久化带来的新风险。一旦某个"改错了但通过了语法验收"的意图落库，
用户以后每次刷新都重放这个错误版本，**而且没有途径回退**（除非清 DB）。

必须配套：
- 原始 DSL 一并保留（本来就在消息体里）
- UI 上给"查看原始内容 / 忽略本次修复"的出口
- 落库时记 `model` 与 `created_at`，便于事后按模型批次清理

### 10.7 JSON 还是行式（取决于模型强度）

用户提的是 JSON。之前反对 JSON 的理由是 DSL 里全是双引号（`$op == "÷"`），转义容易翻车；
多行语句还要 `\n` 转义，风险更高。

这个理由的强度取决于模型：强模型（主 agent 模型目录里通常是这类）JSON 输出相当可靠，
弱模型则明显更容易出错。**建议行式/块式，但如果实测模型 JSON 稳定，JSON 也可以**——
这条要拿真实数据决定，不先验。

## 11 · 实施步骤

> 2026-10-18 已全部落地。落点：前端 `openUiValidation.diagnoseProgram()` +
> `lib/openui/repairIntent.applyIntents()` + `services/openUiRepair`（intent 请求 /
> 落库 / 重放 / SHA-256 hash）+ `OpenUiMarkdown` 四层编排；后端 `OpenUiIntentParser` /
> `OpenUiRepairIntent` / `OpenUiDiagnosis` / `OpenUiIntentFixResult` +
> `OpenUiAutofixService.fixWithIntent`（`intent-enabled` 默认关，dev 已开）+
> `OpenUiRepairController`（POST /repair mode=intent、POST·GET /repair/intents）+
> `IOpenuiRepairIntentRepository` / `OpenuiRepairIntentRepository` /
> `IOpenuiRepairIntentDao` + mapper XML + `db/migrations/20261018_openui_repair_intent.sql`。
> 消息身份沿用 ChatItem.requestId（无独立 messageId）。已知失败模式：edit tool 头号失败是
> "search block not found"（模型复述原文有出入），对不上就作废、进重试循环（§1.1）。

1. `openUiValidation.ts` 加 `diagnoseProgram()`，`isRenderableProgram` 改为复用它 —— 单测
2. `applyIntents()` + REPLACE 五条约束（唯一性/长度/数量/重叠/从后往前）+ 验收 —— 单测
   （含跨多行 SEARCH、SEARCH 不唯一、SEARCH 对不上、块重叠、REPLACE 为空的删除块）
3. `OpenUiIntentParser` 解析 REPLACE 块 —— 单测（含模型输出废话、块结构残缺、
   多余标记行）
4. `OpenUiAutofixService` 加 `mode` 分派 + 配置开关（默认关）
5. 意图落库 + `programHash` 校验 + 重放接口（按 `sessionId/messageId/programHash` 拉）
   —— 需要手工执行 `db/migrations/*.sql`，项目无 Flyway
6. 端到端手验：真实坏程序走一遍 ② 成功、② 失败触发重试、重试耗尽仍保留最后一帧；
   刷新页面验证重放复现修复（含多条意图的按序重放）

---

## 附：本次实测记录

用 `ui/src/generated/openui/spec.json` + `createParser` 离线跑的结论见 §3.2 与 §3.4。
排查手法（可复用）：在 `ui/` 下临时写 `.test.ts`，`parser.parse(program)` 后打
`meta.{incomplete, errors, unresolved, orphaned}` + `root`，比在前端盲猜快得多。

**已验证（历史，ARG 已废弃仍留作记录）**：`spec.schema.$defs[Component].properties`
的键顺序 === 位置参数顺序。`Text` 实测为
`text, size, color, weight, italic, lineThrough, tabularNums, maxLines`，
与 `prompt-resident.txt:43` 一致。若未来恢复参数级意图，`path`（如 `/size`）可直接
映射到参数索引。
