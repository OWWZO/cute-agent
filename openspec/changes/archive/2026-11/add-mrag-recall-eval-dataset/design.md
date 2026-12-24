## Context

当前 MRAG 主链路在 `reactor-tool` 内部完成两类工作：一类是文档处理与入库，把解析后的文本、图片、页面写入 Qdrant；另一类是查询时的多路检索，包括文本 dense、BM25 sparse、文本到图片、文本到页面、多轮子问题扩展与文本 rerank。现有 `/mragQuery` API 最终只返回 SSE 文本 chunk，不会暴露任何内部证据 id 或中间召回结果，因此不能直接用于评测 evidence recall。

同时，当前运行时 payload 中的 `file_sorted`、`image_id`、`page_id` 由入库过程动态生成，其中图片和页面路径又依赖 `os.listdir()` 结果，天然不适合直接作为长期稳定的人工标注主键。评测设计必须在不破坏现有回答链路的前提下，补一层内部 trace 与稳定键映射。

## Goals / Non-Goals

**Goals:**
- 为 MRAG 提供一个面向证据召回的最小评测闭环，覆盖 manifest 导出、query/qrel 数据集、内部 trace 采集、recall 报表输出。
- 让评测直接复用真实 `AgenticRAG` 检索流程，而不是复制一套平行逻辑。
- 将人工标注依赖的 gold key 抽象为稳定 `canonical_key`，降低知识库重建后评测集整体失效的概率。
- 锁定首期报表 schema，至少输出 `round1_raw`、`all_rounds_raw`、`merged_text`、`merged_image`、`merged_page`、`merged_all`、`rerank_text` 七个阶段在 `top1/top3/top5/top10` 下的 recall 结果。
- 保证评测能力只扩展 retrieval-backed 路径，不改变现有直答 fast path 和 SSE 对外契约。

**Non-Goals:**
- 本期不构建标注平台、前端可视化报表或线上定时评测任务。
- 本期不修改 MRAG 线上 API 的返回格式，不对 `/mragQuery` 暴露内部证据结构。
- 本期不覆盖最终回答质量、答案忠实度或生成式指标，只聚焦 evidence recall。

## Decisions

### 1. 评测 runner 直接调用内部 `AgenticRAG`，不走 `/mragQuery`

选择在 `AgenticRAG` 中新增 `collect_retrieval_trace()`，让 `run()` 复用这条内部 trace，再继续走原有回答逻辑。

这样做的原因：
- `/mragQuery` 只输出 SSE chunk，丢失 raw payload 和阶段边界，无法算 recall。
- 直接在 agent 内复用检索链路，可以保证评测命中与真实线上检索行为一致。
- 可以在不改变对外接口的情况下增加评测能力。

备选方案：
- 在 `/mragQuery` 中增加 debug 返回结构。放弃原因：会污染线上接口契约，并引入额外安全与兼容风险。
- 单独重写一套 eval 检索流程。放弃原因：容易与真实链路漂移，后续维护成本高。

### 2. Gold evidence 使用 `canonical_key`，运行时保留 `runtime_key`

评测集中同时保存稳定 `canonical_key` 和当前快照下的 `runtime_key`。人工标注和 qrels 只绑定 `canonical_key`，运行时 trace 同时携带两者。

这样做的原因：
- `file_sorted/image_id/page_id` 依赖入库顺序，不能作为长期稳定主键。
- 文本块、图片、页面都能从 payload 派生出更稳定的归一化键，例如 `filename + normalized text` 或 `filename + basename(page_path/image_path)`。
- 调试时仍然可以通过 `runtime_key` 快速回到当前集合中的具体 point。

备选方案：
- 直接用 Qdrant point id。放弃原因：point id 每次 upsert 生成，完全不稳定。
- 强行修改现有入库主键生成策略。放弃原因：会扩大变更范围，影响现有检索与清理逻辑。

### 3. 首期评测对象只锁定主证据类型与固定报表 schema

首期 manifest、qrels 和 recall 报表只把 `text`、`image`、`page` 当作主证据类型，并固定 JSON 报表 schema。

这样做的原因：
- 首期要先把“导出 -> 标注 -> 跑分 -> 对比阶段指标”这个最小闭环做稳，避免因为证据类型继续细分而放大标注和报表复杂度。
- 报表字段一旦不固定，后续很难横向比较两次实验，也容易让 `tasks.md` 和实现各自理解不同。
- 统一 `stage × topk` 结构后，CLI 输出、pytest 断言和 README 示例都可以共用一套稳定格式。

固定报表结构：
- `metrics.round1_raw`
- `metrics.all_rounds_raw`
- `metrics.merged_text`
- `metrics.merged_image`
- `metrics.merged_page`
- `metrics.merged_all`
- `metrics.rerank_text`

每个 stage 下固定输出：
- `top1`
- `top3`
- `top5`
- `top10`
- `matched_queries`
- `evaluated_queries`

### 4. `run()` 复用 trace，但只限 retrieval-backed 路径

`collect_retrieval_trace()` 只覆盖真正进入检索编排的路径；`simple_query_check` 和 `simple_image_query_check` 直答分支保持原有短路行为，不为了评测强行进入 trace。

这样做的原因：
- 当前 `run()` 在进入多轮检索前已有两条 fast path，分别用于无需检索的纯文本直答和带图片的直接多模态问答。
- 如果把 trace 采集前移到 fast path 之前，最容易引入“本来不检索的问题也开始检索”的行为回归。
- 评测 runner 本身只关注 retrieval-required query，没有必要改变非检索请求的执行成本与输出结构。

回归验证至少覆盖：
- 纯文本直答请求仍然不进入 retrieval trace。
- 带图片的 simple image query 仍然直接走现有 VLM 路径。
- retrieval-backed query 的 SSE 输出与新增 trace 采集共享同一批 merge/rerank 决策。

### 5. 首期 CLI 只提供 `export-manifest` 和 `recall`

CLI 保持最小化：
- `export-manifest`：导出当前知识库快照的可标注清单。
- `recall`：读取 `queries/qrels`，执行评测并输出 JSON 报表。

这样做的原因：
- 这两个命令已经足够支撑“导出 -> 人工标注 -> 跑分”的闭环。
- 避免一开始引入复杂的交互式标注工具。

备选方案：
- 一次性加入 `bootstrap-qrels`、`inspect-trace`、`html-report` 等命令。放弃原因：超出首期目标，容易把最小闭环做散。

## Risks / Trade-offs

- `[内部 trace 采集会让 AgenticRAG 逻辑变复杂]` → 通过新增 `collect_retrieval_trace()` 复用既有控制流，避免在 `run()` 中散落大量评测分支。
- `[fast path 回归风险]` → 需要把无检索直答、图片直答、retrieval-backed 三条路径分开做回归，不能只测主链路 happy path。
- `[manifest 导出依赖 Qdrant scroll]` → 需要在文本/图片/页面 store 上补统一 `scroll_payloads()` 封装，并通过测试锁定输出结构。
- `[报表 schema 漂移]` → 需要把 stage 名称、top-k 集合和 JSON 字段写死在 spec、runner 和 README 中，避免后续实验结果不可比。
- `[人工标注成本较高]` → 首期只提供样例数据和 README，推荐从 20-30 条高质量 query 开始，先跑通流程再扩量。

## Migration Plan

1. 在 `reactor-tool/reactor_tool/tool/mrag/` 下新增 `eval/` 子包与测试。
2. 重构 `AgenticRAG`，新增内部 trace 采集并保持 `run()` 对外行为不变。
3. 为 Qdrant store 补 manifest 导出所需的 scroll helper。
4. 提供 sample 数据和 README，验证 CLI 能在本地跑出 recall 报表。
5. 如果评测逻辑出现问题，可直接移除 `eval/` 子包并回退 `aigent.py` 的 trace 封装，不影响现有 API 契约。

## Open Questions

- 知识库快照版本号最终是放在 dataset 文件内手工维护，还是从 manifest 导出时自动生成。
