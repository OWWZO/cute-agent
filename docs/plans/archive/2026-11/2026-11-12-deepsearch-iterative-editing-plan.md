# DeepSearch 有界迭代研究与结构化编辑开发计划

> 2026-12-22 王确认免验收，直接归档。

> 状态：第一批实现完成，新流程默认关闭，真实 Exa/模型 smoke 已通过  
> 日期：2026-11-12  
> 最后更新：2026-11-13  
> 范围：`cute-tool` 的 DeepSearch 主流程；Java/UI 只做必要的兼容适配  
> 目标：把当前的“章节化一次性研究”改造成“有明确停止条件的 Review → Search → Edit”循环

## 实施进度

- 已完成：状态模型、SourceLedger、确定性编辑执行器、Reviewer/Editor 协议、主循环接入、环境开关和回归测试。
- 当前开关：`DEEPSEARCH_ITERATIVE_EDITOR=0` 保持旧路径；开启后每章最多两轮 Review/Search/Edit。
- 已通过：DeepSearch 定向回归与新增测试共 `50` 项。
- 说明：`tests/` 全量运行仍会遇到既有环境/编码相关用例失败，首个为 `test_code_interpreter_runtime_guard.py` 的中文相对路径用例；本次未修改该路径。
- 已完成单条真实 Exa/模型端到端 smoke：使用 `cute-tool/.env` 的 Exa 配置、本地 Magpie `group/deepseek`、单章、最多 2 轮；报告已落盘并检查。
- smoke 结果：`search` 事件 3 次、最终完整 `chapter_summary` 事件 2 次、最终 `report` 1 次；Editor 首次 `old_text` 不匹配后基于同一版本重试成功；第二轮因无新来源按 `NO_NEW_EVIDENCE` 停止；最终 `summary_version=1`、3 个来源、2 个 used、0 个 dropped，未生成“信息缺口”标题。
- smoke 报告：`cute-tool/.smoke/exa-e2e-report-2.md`，9704 字符、23 个标题、44 个链接。
- 待执行：Java/UI 侧打开新开关后的端到端验证。

## 0. 先确定口径

本计划默认：

- 第一版只做**每章内部**的有界循环，不做整份报告的全局循环；
- 初始章节总结 `S0` 不计入迭代次数；
- `S0` 之后最多执行 **2 轮** `Review → Search → Edit`；
- 所以每章正常情况下最多生成 3 个版本：`S0 / S1 / S2`；
- 第 2 轮结束后无论 Reviewer 是否仍认为有缺口，都强制结束；
- 强制结束后使用最新成功应用的 `S2` 定稿；
- 未解决 gaps 只保留在内部状态和日志中，**不生成最终“信息缺口”小节**；正文里模型自然写出的限定语不主动剥离。

已确认的产品决策：

- Reviewer 和 Editor 共用同一个底层模型，但使用不同 system prompt 和 JSON schema；
- 每次迭代只做 `Reviewer → Search → Editor → 确定性校验`，编辑后不额外调用审核模型；
- 第一版 Reviewer 只支持 `search` action，不支持任意 URL 打开或浏览器动作；
- 第一版就记录简单 SourceLedger，包括 source ID、URL/content hash 去重、used/dropped；
- 第一版状态只放 Python `ResearchState` 和结构化日志，不改 Java 数据库/回放结构；
- SSE 继续复用现有 `chapter_summary` / `report`，不新增 `messageType`。
- Reviewer 和 Editor 各自维护稳定前缀；不要求两者前缀相同。
- `S0` 第一版继续使用现有 `docs_to_html()`；只有 Review/Search/Edit 轮次使用结构化 evidence context。
- Editor 的 `source_ids` 为可选字段，只用于 SourceLedger 统计，不做引用编号统一。
- Editor 失败基于同一 `base_version` 重试一次，复用相同稳定前缀和完整输入，只额外附加失败原因；不重新搜索。
- Editor 返回空 `ops` 视为合法的“本轮无编辑”，不重试。
- Reviewer JSON 解析失败只做本地一次 `json_repair` + schema 校验，不重新请求 Reviewer；失败即停止本章迭代。
- `DEEPSEARCH_ITERATIVE_EDITOR` 第一版默认关闭，完成 smoke 和灰度后再决定是否默认开启。
- 第一版不扩展 Java observation / ledger / 前端类型，轮次、来源统计和 stop reason 只写 Python state 与结构化日志。
- Editor 重试仍失败时停止本章迭代，记录 `stop_reason=EDIT_FAILED`，使用最新成功版本定稿。
- Editor 返回空 `ops` 时停止本章迭代，记录 `stop_reason=EDIT_NOOP`。
- Editor 引用未知 `source_ids` 时整批拒绝，允许同一 `base_version` 重试一次；仍失败则停止本章。
- `must_preserve` 只作为 prompt 提示，不做代码级事实拦截。
- Reviewer 返回 `sufficient=false` 但 `actions=[]` 时停止，记录 `stop_reason=NO_ACTION`。
- 多个搜索 action 部分失败时使用成功结果继续；全部失败或全部重复来源时停止，记录 `stop_reason=NO_NEW_EVIDENCE`。

当前口径已经固定为“初始总结不算迭代，之后最多优化 2 轮”；实现时不要再引入“总共 2 个版本”的第二种解释。

## 1. 当前实现基线

### 1.1 当前主流程

当前 `cute-tool` 的 DeepSearch 是：

```text
用户 query
  -> LLM 拆章节和搜索词
  -> 各章节并发
       每章搜索一次
       -> 抓正文、按内容去重
       -> 拼成 docs_to_html
       -> LLM 写一次章节总结
       -> 可选：一次轻量反思，最多补搜一次
       -> 可选：LLM 整章重写一次
  -> 按章节顺序直接拼接 Markdown
  -> SSE 返回
```

关键代码位置：

- 章节拆解：`cute-tool/cute_tool/tool/deepsearch.py:120`、`cute-tool/cute_tool/tool/search_component/query_process.py:24`
- 章节并发：`cute-tool/cute_tool/tool/deepsearch.py:352`
- 搜索和去重：`cute-tool/cute_tool/tool/deepsearch.py:442`、`cute-tool/cute_tool/tool/search_component/search_engine.py:529`
- 章节总结：`cute-tool/cute_tool/tool/deepsearch.py:455`、`cute-tool/cute_tool/tool/search_component/chapter.py:54`
- 可选反思：`cute-tool/cute_tool/tool/deepsearch.py:482`
- 可选反思后的整章重写：`cute-tool/cute_tool/tool/search_component/chapter.py:111`
- 最终确定性拼接：`cute-tool/cute_tool/tool/search_component/chapter.py:151`

### 1.2 当前限制

1. `max_loop` 不生效：`cute-tool/cute_tool/tool/deepsearch.py:114` 直接丢弃该参数。
2. 轻量反思默认关闭：`cute-tool/cute_tool/tool/deepsearch.py:116` 读取 `DEEPSEARCH_LIGHT_REFLECTION`，默认值是 `0`。
3. 反思输出只有 `is_answer / rewrite_query / reason`，没有 `gaps`、`sufficient`、`actions` 等完整结构。
4. 反思后的总结是整章重吐，不是结构化编辑。
5. `ChapterState` 只有 `queries / docs / summary` 等字段，见 `cute-tool/cute_tool/tool/deepsearch.py:40`，没有来源账本、缺口状态和版本号。
6. 最终报告不调用 LLM，`chapter_merge_prompt`、`answer_prompt`、`doc_critic_template` 当前没有进入主流程。
7. `docs_to_html()` 是为了给章节总结模型提供资料包，不是最终报告 HTML；当前实现直接拼接正文，缺少结构化来源记录。

### 1.3 本次改造不做什么

- 不引入无限自主 Agent 循环。
- 不改 Java 侧报告上传和最终 Markdown 文件产物的基本语义。
- 不在第一版加入浏览器点击、登录态网页操作或任意 URL 读取。
- 不在第一版做跨章节的全局重写；先做每章内部的有界迭代。
- 不把 HTML 强行替换成另一种“万能格式”；内部研究上下文使用结构化证据包，最终报告继续输出 Markdown。
- 不删除现有 `docs_to_html()` 路径，直到新路径通过回归测试并完成灰度。

## 2. 目标流程

```text
每章初始化：
  搜索初始 query
  -> LLM 生成 S0
  -> 建立 ResearchState

for round in 1..MAX_RESEARCH_ROUNDS:
  Reviewer 读取：
    原始章节任务
    + 当前总结 S(n-1)
    + 未解决 gaps
    + 当前来源索引
    + 已搜索 query
    + 最近一次编辑差异

  Reviewer 输出：
    {
      sufficient,
      gaps,
      actions,
      reason
    }

  如果 sufficient，或没有有效 action，或本轮没有新证据：
    停止

  执行 actions 中的搜索或抓取
  -> 更新 SourceLedger
  -> 将本轮新网页整理成紧凑的 EvidenceContext

  Editor 读取：
    当前总结
    + Reviewer 的 gaps
    + 本轮新证据
    + 当前来源索引

  Editor 只输出 Edit JSON：
    {
      base_version,
      ops: [
        {old_text, new_text, reason, source_ids}
      ]
    }

  Python 执行器：
    校验版本
    -> 校验 old_text 唯一匹配
    -> 校验 source_ids
    -> 在副本上批量应用
    -> 全部成功后替换 summary
    -> 生成 S(n)

达到最大轮数或触发停止条件：
  强制定稿
  -> 保留未解决 gaps
  -> 输出章节 Markdown
```

关键原则：

- Reviewer 只负责“判断 + 规划”，不写正文。
- Editor 只负责“修改意图”，不重新生成整篇。
- 搜索、版本校验、编辑应用、来源状态更新全部由确定性 Python 代码完成。
- 每轮都要有停止条件，不能靠模型自然决定停止。

## 3. 数据模型

### 3.1 ResearchState

在现有 `ChapterState` 上增加研究循环状态。建议把新字段集中在一个值对象中，避免继续膨胀 `ChapterState`。

```python
@dataclass
class ResearchState:
    summary: str
    summary_version: int = 0
    iteration: int = 0
    gaps: list[ResearchGap] = field(default_factory=list)
    searched_queries: list[str] = field(default_factory=list)
    source_ids: list[str] = field(default_factory=list)
    used_source_ids: list[str] = field(default_factory=list)
    dropped_source_ids: list[str] = field(default_factory=list)
    previous_edit_summary: str = ""
    stop_reason: str = ""
```

第一版不强制引入复杂 block ID。正文继续保存为 Markdown 字符串，但必须有：

- `summary_version`：每次成功应用 Edit 后递增；
- `iteration`：当前已经完成的 Review 轮数；
- `gaps`：Reviewer 输出的未解决缺口；
- `searched_queries`：用于下一轮去重；
- `source_ids`：本轮/历史可用来源；
- `used_source_ids` / `dropped_source_ids`：记录来源使用情况。

### 3.2 ResearchGap

```python
@dataclass
class ResearchGap:
    gap_id: str
    description: str
    priority: Literal["high", "normal"]
    status: Literal["open", "resolved", "unresolved"] = "open"
```

限制：

- `high` 缺口未解决时，Reviewer 不能返回 `sufficient=true`；
- 达到最大轮数后仍未解决的缺口只保留在内部 state/log，不写入最终用户可见正文，也不生成“信息缺口”小节。

### 3.3 SourceRecord / SourceLedger

每个搜索结果生成稳定来源 ID，例如 `R1-S3`：

```python
@dataclass
class SourceRecord:
    source_id: str
    round: int
    url: str
    title: str
    query: str
    content_hash: str
    fetched: bool
    used: bool = False
    cited: bool = False
    dropped_reason: str = ""
```

来源状态至少经过：

```text
discovered -> fetched -> used / dropped -> cited
```

要求：

- 同一 URL 或同一正文 hash 不重复加入；
- Reviewer 可以看到来源索引，但不需要看到所有全文；
- Editor 可以填写 `source_ids`，但不强制；无 `source_ids` 的编辑同样允许；
- 成功应用 Edit 后，只把显式填写且合法的 `source_ids` 标记为 `used`；
- 本轮结束后，其余来源标记为 `dropped`，原因记录为 `NOT_REFERENCED_BY_EDIT`；
- 不做语义反推，不声称系统知道模型“实际参考”了哪句话；
- 最终报告可以统计 `used` / `dropped`，而不是假装所有搜索到的 URL 都被使用。

### 3.4 Reviewer 输出

新增 `ResearchReviewResult`：

```json
{
  "base_version": 2,
  "sufficient": false,
  "gaps": [
    {
      "gap_id": "G1",
      "description": "还没有官方董事会投票结果",
      "priority": "high"
    }
  ],
  "actions": [
    {
      "type": "search",
      "tool": "web_search",
      "query": "NVIDIA board official statement vote result",
      "reason": "补齐官方声明和投票时间线",
      "gap_ids": ["G1"]
    }
  ],
  "reason": "现有材料主要是媒体转述"
}
```

约束：

- `sufficient=true` 时必须没有 `priority=high` 的开放缺口；
- `actions` 必须来自白名单；
- 第一版只支持 `type=search`，其他类型拒绝；
- `query` 不能与本轮或历史 query 重复；
- `actions` 每次最多接受配置上限，默认最多 3 个；
- `base_version` 必须等于当前 `summary_version`。

### 3.5 Editor 输出

Editor 不输出全文，只输出编辑操作。按当前讨论，第一版采用 `old_text / new_text`，不把 block ID 作为硬依赖。

```json
{
  "base_version": 2,
  "ops": [
    {
      "old_text": "董事会正在讨论是否罢免黄仁勋。",
      "new_text": "董事会已确认将召开会议，但尚未公布最终投票结果。",
      "reason": "用官方声明替换媒体推测",
      "source_ids": ["R1-S2", "R2-S1"]
    },
    {
      "old_text": "这段未证实的说法。",
      "new_text": "",
      "reason": "删除已被官方声明否定的内容",
      "source_ids": ["R2-S1"]
    },
    {
      "old_text": "公司尚未发布正式公告。",
      "new_text": "公司尚未发布正式公告。\n\n根据官方声明，董事会将在近期召开会议。",
      "reason": "在已有锚点后新增时间线",
      "source_ids": ["R2-S1"]
    }
  ]
}
```

编辑语义：

- 修改：`old_text` -> `new_text`；
- 删除：`new_text=""`，不要用空格；
- 新增：`old_text` 取唯一锚点，`new_text` 包含“锚点 + 新增内容”；
- `ops` 可以有多个，一次修改多处；
- 多个 ops 全部基于同一个 `base_version` 原始快照匹配，范围不能重叠；
- `old_text` 必须在 `base_version` 对应的文档中精确且唯一匹配；
- 默认不允许一次操作匹配多处；
- 同一批次中不允许目标范围重叠；
- 先在副本上执行全部操作，全部成功后再替换原文档；
- 任何一条失败则整批回滚，记录失败原因，并让 Editor 基于同一版本重试一次；
- 重试仍失败则停止本章迭代，记录 `stop_reason=EDIT_FAILED`，使用最新成功版本定稿。
- Editor 引用未知 `source_ids` 时整批拒绝，允许同一 `base_version` 重试一次；仍失败则停止本章。
- Editor 返回空 `ops` 时停止本章，记录 `stop_reason=EDIT_NOOP`。

`source_ids` 是第一版的可选字段，不是 Editor 的硬约束：

- 模型想编辑但没有 `source_ids`，代码允许编辑；
- 代码不因为缺少来源 ID 拒绝编辑；
- 不强制新增或保留 `[[编号]]` 引用；
- prompt 可以建议保留已有引用，但执行器只做字符串替换，不改模型输出文本。
- `must_preserve` 只作为 prompt 提示，不做代码级事实拦截。

### 3.6 为什么不强依赖 block ID

`old_text / new_text` 更接近用户已经熟悉的 Edit 工具：

- 不需要先设计完整文档 IR；
- 可以直接复用现有 Markdown 总结；
- 第一版实现量更小；
- 可以立即支持 add / replace / delete。

代价是字符串必须足够唯一。为了控制风险，第一版必须：

- 保留版本号；
- 精确匹配；
- 不唯一时直接失败；
- 不允许 `old_text` 为空；
- 编辑失败不能污染当前总结。

如果后续发现字符串编辑在长文中经常冲突，再升级为 block ID；不在第一版提前引入。

## 4. LLM 角色与上下文

### 4.1 Reviewer

建议新增模块：

```text
cute-tool/cute_tool/tool/search_component/reviewer.py
```

职责：

- 判断当前总结是否足够；
- 找出具体缺口；
- 生成下一轮搜索动作；
- 不输出正文；
- 不直接修改总结。

输入必须是结构化状态，不要直接把一大段 HTML 塞进去：

```json
{
  "chapter_title": "...",
  "chapter_task": "...",
  "current_summary": "...",
  "summary_version": 2,
  "open_gaps": [],
  "searched_queries": [],
  "source_index": [],
  "previous_edit_summary": "..."
}
```

### 4.2 Editor

建议新增模块：

```text
cute-tool/cute_tool/tool/search_component/editor.py
```

职责：

- 根据 Reviewer 的 gaps 和本轮新证据，输出编辑操作；
- 只输出 JSON；
- 不重新输出完整章节；
- 不直接写文件；
- 不决定是否继续循环。

输入：

```json
{
  "chapter_title": "...",
  "chapter_task": "...",
  "base_version": 2,
  "current_summary": "...",
  "gaps": [],
  "new_evidence": [],
  "source_index": []
}
```

### 4.3 是否必须使用两个模型

不是。Reviewer 和 Editor 可以共用当前 `DEEPSEARCH_*` 配置下的同一个底层模型，但必须使用：

- 不同的 system prompt；
- 不同的 JSON schema；
- 不同的职责说明；
- 相同的确定性温度和尽量稳定的前缀。

### 4.4 上下文前缀与缓存

为了尽可能命中 provider 的 prefix cache，每条消息固定按以下顺序组装：

```text
[稳定前缀]
1. 角色说明
2. 研究规则
3. JSON schema / 工具白名单
4. 原始章节任务
5. 输出格式约束

[动态尾部]
6. 当前总结
7. 未解决 gaps
8. 来源索引
9. 新证据
10. 本轮轮次和上轮编辑摘要
```

要求：

- 不要把时间戳、随机 ID、本轮 iteration 放在前缀最前面；
- 来源、query、gap 使用稳定排序；
- 同一角色的 system prompt 不随轮次变化；
- Reviewer 和 Editor 各自固定自己的前缀，不要求两者前缀完全相同；
- 每轮只传递当前总结和新增证据，不重复灌入所有历史全文；
- 修改前的完整报告不进入下一轮 Reviewer 上下文，只保留在版本存储中；
- 可以在 prompt 尾部额外提示很短的 `must_preserve` 和 `previous_edit_summary`；它们只作为建议，不做代码级事实拦截。

Editor 重试也遵循同一前缀策略：复用第一次 Editor 调用的完整稳定前缀和输入，只在动态尾部追加 `previous_edit_failure`，说明具体失败操作；不重新搜索，不改变 `base_version`。

## 5. 搜索与证据上下文

### 5.1 复用现有搜索

第一版继续复用：

- `cute-tool/cute_tool/tool/deepsearch.py:544` 的多 query 并行搜索；
- `cute-tool/cute_tool/tool/search_component/search_engine.py:529` 的 `MixSearch`；
- 现有正文抓取和去重逻辑；
- 现有 `SEARCH_COUNT`、`SEARCH_THREAD_NUM` 并发配置。

### 5.2 第一版：S0 暂保留 HTML，迭代轮次使用结构化上下文

第一版不重写初稿生成：

- `S0` 继续使用现有 `docs_to_html()` 和 `chapter_summary_prompt`；
- `S1 / S2` 的 Reviewer 和 Editor 使用新的结构化 evidence context；
- 等新流程稳定后，再评估是否把 `S0` 也迁移到结构化格式。

迭代轮次内部使用：

```json
{
  "source_id": "R2-S1",
  "url": "https://...",
  "title": "...",
  "query": "...",
  "content": "截断后的正文",
  "content_hash": "...",
  "published_at": null
}
```

正文可以用稳定的分隔符或 Markdown 包装，但必须：

- 保留来源 ID；
- 保留 URL；
- 对外层内容做明确边界；
- 不让网页正文直接破坏包装结构。

现有的 `docs_to_html()` 保留给 `S0` 和旧路径；`S1 / S2` 使用新的 evidence context builder。

### 5.3 来源选择和丢弃

每轮搜索完成后：

1. 为每个新结果分配 `source_id`；
2. 规范化 URL 后按 URL / 内容 hash 去重；
3. 写入 `SourceLedger`；
4. 只把本轮新来源提供给 Editor；
5. Editor 显式填写 `source_ids` 时，对应来源才标记为使用；未填写不阻断编辑；
6. 本轮结束时未被使用的来源标记为 `dropped`；
7. 不能让所有历史来源无限累计到一个 prompt。

## 6. 主要代码改动

### 6.1 `cute-tool/cute_tool/tool/deepsearch.py`

- 扩展 `ChapterState` 或新增 `ResearchState`；
- 在 `_research_one_chapter()` 中加入最多 2 轮循环；
- 保留当前 `summarize_chapter_stream()` 作为 `S0` 生成器；
- 每轮结束后调用 Reviewer；
- 需要继续时搜索、构建本轮 evidence context、调用 Editor；
- 达到停止条件后记录 `stop_reason`；
- 最终仍然构造 `summary` 给现有 `merge_chapters()`；
- 不修改最终 `merge_chapters()` 的 Markdown 输出语义。
- 每成功生成一个版本 `S0 / S1 / S2` 都推一次完整 `chapter_summary` 事件。

新流程开启时必须完全绕过旧的 `DEEPSEARCH_LIGHT_REFLECTION` 一次补搜路径；旧路径只在特性开关关闭时保留，避免重复搜索和重复总结。

### 6.2 `cute-tool/cute_tool/tool/search_component/reviewer.py`（新增）

- 定义 `ReviewResult` Pydantic 模型；
- 定义 gap / action 结构；
- 构造稳定前缀 prompt；
- 调用 `ask_llm()`；
- 解析 JSON，只允许本地一次 `json_repair`，不重新请求 Reviewer；
- 对 action 做白名单、query 去重和数量限制；
- 解析失败返回 `ReviewParseError`，主流程记录 `stop_reason=REVIEW_PARSE_FAILED` 并停止本章迭代。
- `sufficient=false` 但 `actions=[]` 时停止本章，记录 `stop_reason=NO_ACTION`。

### 6.3 `cute-tool/cute_tool/tool/search_component/editor.py`（新增）

- 定义 `EditPlan` / `EditOp` Pydantic 模型；
- 构造 Editor prompt；
- 只接受 `old_text / new_text / reason / source_ids`；
- 调用 `ask_llm()`；
- 解析 JSON，允许一次 `json_repair`；
- 校验 `base_version`；
- 调用确定性编辑器应用操作；
- 首次应用失败时，基于同一 `base_version` 复用相同前缀和输入重试一次 Editor 调用，只追加失败原因；
- 返回空 `ops` 视为合法结果，但停止本章循环，记录 `stop_reason=EDIT_NOOP`；
- 未知 `source_ids` 整批拒绝并触发一次重试；重试仍失败则停止；
- 重试仍失败时停止本章，不污染 summary。

### 6.4 `cute-tool/cute_tool/tool/search_component/summary_edit.py`（新增）

纯确定性模块，不调用 LLM：

```python
def apply_edit_plan(
    summary: str,
    base_version: int,
    current_version: int,
    ops: list[EditOp],
    source_ledger: SourceLedger,
) -> str:
    ...
```

要求：

- 检查版本；
- 检查 `old_text` 非空；
- 检查 `old_text` 恰好出现一次；
- 检查 source ID 存在；
- 检查 ops 范围不重叠；
- 在副本上顺序应用；
- 成功后再替换；
- 返回新 summary 和新版本号。

### 6.5 `cute-tool/cute_tool/tool/search_component/chapter.py`

- 保留 `summarize_chapter_stream()`；
- 保留当前 `docs_to_html()` 作为旧路径；
- 新增 `build_evidence_context()` 或放在独立模块；
- 保留 `merge_chapters()` 不动；
- 不改变最终 Markdown 标题层级。

### 6.6 `cute-tool/cute_tool/prompt/deepsearch.yaml`

新增：

```yaml
research_review_prompt: |
  ...

summary_edit_prompt: |
  ...
```

旧 prompt 暂时保留：

- `chapter_structure_prompt`
- `chapter_summary_prompt`
- `chapter_reflection_summary_prompt`

新流程启用时不再调用 `chapter_reflection_summary_prompt`；旧流程继续兼容。

### 6.7 Java / UI

第一版不要求新增 SSE `messageType`：

- 搜索仍发送 `search`；
- 每轮编辑完成后的 `chapterSummary` 仍通过 `chapter_summary` 发送；
- 最终报告仍通过 `report` 发送。

第一版明确**不新增** Java observation 字段，也不改 ledger / replay / 前端类型：

- `researchRound`、`usedSources`、`droppedSources`、`stopReason` 只写 Python state 和结构化日志；
- 不把轮次信息加入 `DeepSearchStructuredResultBuilder` 的 observation；
- 后续确认这些信息值得展示后，再单独做 Java/UI 兼容改造。

## 7. 配置与开关

建议新增内部配置：

```text
DEEPSEARCH_ITERATIVE_EDITOR=0
DEEPSEARCH_MAX_RESEARCH_ROUNDS=2
DEEPSEARCH_MAX_ACTIONS_PER_ROUND=3
```

第一版建议：

- `DEEPSEARCH_ITERATIVE_EDITOR=0` 为默认，保持现有行为；
- 打开后使用新循环；
- 完成单条真实搜索 smoke 再灰度开启，不随第一版代码合入立即默认开启；
- 无论环境变量如何设置，代码层最大只允许 2 轮；
- 不把 `max_loop` 作为新流程的唯一控制入口，直到 Java 侧明确传入并完成协议测试。

必须记录当前配置到日志：

```text
request_id, chapter_id, round, max_rounds, actions_count,
queries, fetched_sources, used_sources, dropped_sources,
summary_version, stop_reason
```

## 8. 分阶段实施

### 阶段 0：基线和保护测试

目标：先固定当前行为，避免改造时把旧流程改坏。

任务：

- 跑现有 DeepSearch 单元测试；
- 记录当前 `max_loop` 无效、反思默认关闭、最终拼接不调用 LLM 的行为；
- 为旧路径补一个“特性开关关闭时行为不变”的集成测试。

验证：

```powershell
cd "D:\Java Code\ai-agent\Cute-agent\cute-tool"
.\.venv\Scripts\python.exe -m pytest -q -p no:cacheprovider `
  tests/test_deepsearch_query_process.py `
  tests/test_deepsearch_engine_selection.py `
  tests/test_deepsearch_llm_config.py `
  tests/test_deepsearch_refusal.py
```

### 阶段 1：数据模型和确定性编辑器

任务：

- 新增 `ResearchState / ResearchGap / SourceRecord / SourceLedger`；
- 新增 `EditOp / EditPlan`；
- 实现 `apply_edit_plan()`；
- 先不接 LLM，只测字符串编辑、版本、唯一匹配和原子回滚。

完成标准：

- 多 op 批量编辑成功；
- 删除用空字符串；
- 新增用锚点 + 新文本；
- 不存在的 `old_text`、重复匹配、版本过期、未知 source ID 都不会修改原文；
- 单元测试覆盖全部失败路径。

### 阶段 2：Reviewer

任务：

- 新增 `research_review_prompt`；
- 新增 Reviewer Pydantic schema；
- 接入 `ask_llm()` 和一次 JSON repair；
- 加入 action 白名单、query 去重和数量限制；
- 每轮最多接受 3 个 action，每个 action 只包含一个 query；
- 把 high priority gap 未解决时的 `sufficient=true` 修正为不停止。

完成标准：

- `sufficient=true` 时不产生搜索动作；
- 有 gap 时输出至少一个 search action；
- 重复 query 不再执行；
- 非法 JSON / 非法 action 不会进入搜索。

### 阶段 3：搜索与 SourceLedger

任务：

- 复用现有搜索；
- 为每个新结果分配来源 ID；
- 规范化 URL 后按 URL / content hash 去重；
- 本轮没有任何新的唯一来源时立即停止，不再调用 Editor；
- 记录 discovered / fetched / used / dropped；
- 只把本轮新增来源交给 Editor。

完成标准：

- 同一 URL 不会重复进入上下文；
- 未使用的来源能在日志和 state 中看到；
- 已达到最大轮数时仍能给出最终来源统计。

### 阶段 4：Editor 与主循环

任务：

- 新增 `summary_edit_prompt`；
- 新增 Editor 调用；
- 在 `_research_one_chapter()` 中接入：

```text
S0
-> Reviewer
-> Search
-> Editor
-> apply_edit_plan
-> S1
-> Reviewer
-> Search
-> Editor
-> apply_edit_plan
-> 强制结束
```

- 增加停止条件；
- 记录 `stop_reason`；
- Reviewer 不感知当前是否为最后一轮，以保持稳定上下文前缀；
- 达到最大轮数、Reviewer 解析失败、Reviewer 无 action、没有新证据都是 Python 侧停止条件；
- 搜索 action 部分失败时，只要本轮仍有至少一个新唯一来源就继续；全部失败或全部去重后没有新来源才停止；
- 达到最大轮数时使用最新成功应用的版本定稿；
- 保持 `merge_chapters()` 不变。

完成标准：

- 最多执行 2 轮 Review；
- 第 2 轮结束必定进入定稿；
- 强制结束后不生成“信息缺口”小节；
- 如果第一轮已足够，不执行第二轮；
- 如果无新证据，不继续；
- Editor 不输出全文，只输出 ops；
- 首次失败编辑不会修改上一版总结，并基于同一 `base_version` 重试一次 Editor；
- 重试复用原稳定前缀和输入，只追加 `previous_edit_failure`，不重新搜索；
- Editor 返回空 ops 时停止本章，记录 `EDIT_NOOP`；
- Editor 重试仍失败时停止本章，记录 `EDIT_FAILED`；
- Reviewer `sufficient=false` 且 actions 为空时停止，记录 `NO_ACTION`；
- 最终章节仍能被现有 `merge_chapters()` 合并。

### 阶段 5：兼容与可观测性

任务：

- 通过 `DEEPSEARCH_ITERATIVE_EDITOR` 开关切换新旧路径；
- 输出每轮研究日志；
- 第一版不增加新的 SSE 元数据或 Java observation 字段；
- 保持现有 `chapter_summary` / `report` 协议不变；
- 验证 SSE 顺序仍然可消费。

完成标准：

- 关闭开关时现有测试全部通过；
- 打开开关时现有 Java/UI 至少能正常显示最终章节；
- 不因为中间 Review/Edit 事件破坏前端状态机。

### 阶段 6：真实搜索 smoke

使用真实 Exa 和真实模型前，先使用 stub：

- fake Reviewer 返回“需要补搜”；
- fake search 返回确定文档；
- fake Editor 返回多个编辑操作；
- 断言最终 summary 和 final report 正确。

真实 smoke 只做一条查询，检查：

- 网络抓取正常；
- 2 轮内结束；
- 日志能关联 request/chapter/round；
- 最终产物存在且可打开；
- 没有把历史全部网页重新灌入。

## 9. 测试清单

### 9.1 Reviewer

- 返回合法 JSON；
- 返回带 Markdown 代码围栏的 JSON；
- 返回缺少字段的 JSON；
- 返回非法 action type；
- query 与历史重复；
- `sufficient=true` 但仍有 high priority gap；
- JSON 修复失败时只本地处理，不重新请求 Reviewer；
- `sufficient=false` 但 actions 为空时停止并记录 `NO_ACTION`；
- 达到最大轮数。

### 9.2 Editor

- 单 replace；
- 多 op 同时 replace；
- delete 使用空字符串；
- insert 使用唯一锚点；
- old_text 找不到；
- old_text 出现多次；
- base_version 过期；
- source_ids 不存在；
- ops 冲突或重叠；
- 批量执行中途失败后原 summary 完全不变，并触发一次 Editor 重试；
- 重试复用相同 `base_version`、前缀和输入，只追加失败原因；
- 空 `ops` 停止并记录 `EDIT_NOOP`；
- 未知 source ID 触发重试，重试仍失败时停止并记录 `EDIT_FAILED`；
- 重试仍失败时停止本章且不污染 summary；
- 没有 source_ids 的编辑也允许成功。

### 9.3 主循环

- 第一轮 sufficient=true 立即停止；
- 第一轮不够、第二轮 sufficient=true；
- 两轮都不够，强制结束并使用最新成功版本，不输出信息缺口小节；
- 搜索无结果，停止并保留 gap；
- 搜索结果全部被 URL/content hash 去重，停止；
- 新结果全是重复来源，停止；
- 多个搜索 action 中部分失败、至少一个有新来源时继续；
- 多个搜索 action 全部失败时停止并记录 `NO_NEW_EVIDENCE`；
- `DEEPSEARCH_ITERATIVE_EDITOR=0` 时完全走旧行为；
- `DEEPSEARCH_ITERATIVE_EDITOR=1` 时最多 2 轮；
- 最终 report 不为空；
- `must_preserve` 只作为提示词提示，不做代码级事实拦截。

### 9.4 回归

至少运行：

```powershell
cd "D:\Java Code\ai-agent\Cute-agent\cute-tool"
.\.venv\Scripts\python.exe -m pytest -q -p no:cacheprovider `
  tests/test_deepsearch_query_process.py `
  tests/test_deepsearch_engine_selection.py `
  tests/test_deepsearch_llm_config.py `
  tests/test_deepsearch_refusal.py `
  tests/test_deepsearch_iterative_flow.py `
  tests/test_summary_editor.py `
  tests/test_research_reviewer.py
```

如果新增 Java/UI 字段，再补：

```powershell
mvn test -pl Cute-agent-domain -am -DskipTests=false
mvn test -pl Cute-agent-app -am -DskipTests=false
```

## 10. 验收标准

满足以下条件才算完成：

1. 新流程每章最多执行 2 轮 `Review → Search → Edit`，第 2 轮后强制结束。
2. 初始总结 `S0` 不计入迭代次数；总 summary 版本最多 3 个。
3. Reviewer 输出结构化 gaps 和 actions，不再只输出一个 `rewrite_query`。
4. Editor 只输出编辑 ops，不输出完整章节。
5. 编辑支持一次批量修改多处，删除使用空字符串，新增使用锚点。
6. Edit 有 `base_version`、唯一匹配和原子回滚保护。
7. 搜索来源有稳定 ID、URL/content hash 去重和 used/dropped 记录；`source_ids` 可选。
8. 下一轮 Reviewer 只看当前总结、gaps、来源索引、已搜 query 和新证据，不重复灌入整篇旧报告。
9. 上下文前缀顺序稳定，动态内容放尾部，便于 prefix cache。
10. 特性开关关闭时现有 DeepSearch 行为保持不变。
11. 最终报告仍是可用的 Markdown；未解决 gaps 只留在内部状态和日志，不生成用户可见的“信息缺口”小节。
12. 关键测试通过，且没有新增无限循环、重复搜索或无上限上下文累积。
13. Editor 首次失败后基于同一 `base_version` 重试一次；重试仍失败不会污染 summary。
14. Reviewer JSON 修复失败不会重新请求 Reviewer。
15. 第一版不新增 Java observation / ledger / 前端字段。
16. Editor 重试仍失败停止并记录 `EDIT_FAILED`；空 ops 停止并记录 `EDIT_NOOP`。
17. Reviewer 无 action 停止并记录 `NO_ACTION`；多个 action 部分失败时保留成功结果，全部失败或全部去重后停止。

## 11. 风险与处理

| 风险 | 处理 |
|---|---|
| `old_text` 在长文中不唯一 | 唯一匹配校验；失败则拒绝，不模糊替换 |
| 模型输出多个冲突编辑 | 版本校验、范围不重叠、整批回滚 |
| 删除重要事实 | `must_preserve` 只作为 prompt 提示；保留 diff 日志，不做代码级事实拦截 |
| Reviewer 一直说不够 | 最大 2 轮、无新证据停止、强制定稿 |
| 上下文继续膨胀 | 每轮只传新增证据；旧全文只留版本存储；限制 source 数 |
| 前缀缓存不命中 | 固定 system/task/schema 顺序；动态状态放尾部 |
| HTML 内容破坏包装 | 新路径使用结构化 evidence context；保留来源边界 |
| 影响旧流程 | 新流程用独立开关；旧测试必须全绿 |
| Java/UI 不兼容 | 第一版只复用现有 `chapter_summary/report`；新增字段必须可选 |
| 真实搜索不稳定 | fake search 单元测试 + 单条真实 smoke；超时和空结果必须有终态 |

## 12. 建议的最终目录结构

```text
cute-tool/cute_tool/
  model/
    research.py                  # ResearchState / Gap / SourceRecord / ReviewResult
  tool/
    deepsearch.py                # 主流程接入有界循环
    search_component/
      reviewer.py                # Reviewer
      editor.py                  # Editor
      summary_edit.py            # old_text/new_text 执行器
      source_ledger.py           # 来源账本
      chapter.py                 # 保留初稿和最终拼接
  prompt/
    deepsearch.yaml              # 新增 review/edit prompts
```

## 13. 实施顺序建议

1. 数据模型和确定性编辑器。
2. Reviewer + JSON schema。
3. SourceLedger 和 evidence context。
4. Editor + 主循环。
5. 特性开关、日志和 SSE 兼容。
6. 自动测试。
7. 单条真实搜索 smoke。
8. 灰度打开，再决定是否默认开启。

## 14. 已锁定口径

本文固定为“初始总结不算迭代，之后最多优化 2 轮”。实现时不要引入“总共 2 个版本”的第二种解释。
