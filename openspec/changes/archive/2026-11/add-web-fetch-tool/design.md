## Context

当前仓库已经有一套稳定的远端工具调用链：

- Python `reactor-tool` 负责承接 `/v1/tool/*` 请求。
- Java Agent 运行时通过 `BaseTool` 暴露本地工具协议。
- `BaseTool` 在执行期间可以通过 `AgentContext.registerGeneratedArtifact(...)` 把返回文件登记到 artifact registry，并由后续 ledger 录入 `ai_agent_artifact`。

现有 `deep_search` 已经覆盖“搜索 + 分阶段流式返回 + 最终结果落文件”的场景，但它不是“读取指定网页”的合适抽象。本次要新增的 `web_fetch` 需要满足几个明确约束：

1. 工具意图是“抓取一个指定 URL”，而不是“围绕一个 query 搜索”。
2. `deep_search` 现有逻辑、SSE 协议和工作区落盘完全不能动。
3. 每次成功抓取都要像 `deep_search` 一样把完整正文沉淀为工作区文件产物。
4. Java 端实现应保持轻量，只负责发请求、收结果、存 artifact、回 observation。

## Goals / Non-Goals

**Goals:**

- 为 `reactor-tool` 增加单 URL 网页抓取 endpoint。
- 使用 `trafilatura` 提取正文，必要时回退到 `BeautifulSoup` 文本提取。
- 成功抓取后强制生成正文文件产物，并返回 `fileInfo`。
- 为 Java Agent 运行时增加独立 `web_fetch` 工具，并接入现有 artifact 登记链路。
- 保证主智能体收到的是简洁 observation，而不是整篇网页正文。
- 保证 `deep_search` 保持原状，不被复用或重写。

**Non-Goals:**

- 不实现批量 URL 抓取。
- 不实现浏览器渲染型抓取。
- 不支持 PDF、图片、Office 等非 HTML 页面解析。
- 不为 `web_fetch` 增加独立的 tool-output 表、projector 或 replay 专用卡片。
- 不把 `deep_search` 切换为复用 `web_fetch`。

## Decisions

### Decision 1: Python 端负责全部网页解析逻辑，Java 端只做薄工具适配

采用方案：

- `reactor-tool` 实现 `/v1/tool/web_fetch`。
- Java `WebFetchTool` 直接通过 `RemoteHttpPort` 调这个 endpoint。

原因：

- 网页抓取和 HTML 清洗更适合放在 Python 工具服务侧。
- Java 端只保留最小适配职责，符合当前 runtime tool 模式。
- 可以复用现有 `reactor-tool` 文件上传/落盘能力，不在 Java 重复实现。

备选方案：

- 方案 A：Java 侧自己实现 HTTP 下载和正文提取。问题是重复栈能力、编码和解析细节重叠。
- 方案 B：引入 `IWebFetchExecutionKernel`。问题是对这个简单工具来说抽象过重，不符合本次“像 deep_search 一样直接请求”的要求。

### Decision 2: 成功抓取必须强制生成文件产物，不提供关闭开关

采用方案：

- Python 端每次成功抓取后都保存完整解析正文。
- Java 端不向 Python 传 `saveFile` 之类可关闭参数，只消费返回的 `fileInfo`。

原因：

- 用户要求和 `deep_search` 对齐，正文必须沉淀到工作区。
- 主智能体 observation 不能包含整篇正文，文件产物是完整结果的唯一稳定载体。
- 后续历史、排查、报告复用都会依赖这个文件。

备选方案：

- 方案 A：默认不落文件，只在长内容时落盘。问题是不符合本次明确要求，也会让使用语义不稳定。

### Decision 3: 使用 `trafilatura` 为主、`BeautifulSoup` 文本提取为兜底

采用方案：

- 先下载 HTML。
- 用 `trafilatura` 提取正文和 metadata。
- 如果提取为空，再回退到 `BeautifulSoup.get_text()`。

原因：

- `trafilatura` 对新闻、博客、文档类页面正文抽取质量更高。
- `BeautifulSoup` 文本提取虽然粗糙，但能作为稳定兜底，避免工具完全失败。

备选方案：

- 方案 A：只用 `trafilatura`。问题是对边缘页面失败率更高。
- 方案 B：只用 `BeautifulSoup`。问题是会丢失结构和正文质量。

### Decision 4: Java `WebFetchTool` 只返回摘要 observation，不透传完整正文

采用方案：

- `ToolResultPayload` 只包含标题、最终 URL、元信息和截断摘要。
- 明确提示“完整内容已保存为文件产物”。

原因：

- 主智能体上下文必须受控，不能把整篇网页正文塞回 observation。
- 工具的完整结果已经通过 artifact 文件沉淀，无需在 observation 中重复。

备选方案：

- 方案 A：直接把 Python 返回的 `content` 全量透传给主智能体。问题是很快打爆上下文窗口。

### Decision 5: `deep_search` 保持独立，不在本期接入 `web_fetch`

采用方案：

- 本次只新增 `web_fetch`。
- `deep_search` 不改 endpoint、不改调用逻辑、不改文件落盘。

原因：

- 用户已经明确要求本期不要碰 `deep_search`。
- 将 `deep_search` 重构到新抓取器会扩大变更面，也会增加回归风险。

## Risks / Trade-offs

- [某些页面 `trafilatura` 提取为空] → 保留 `BeautifulSoup` fallback，并在结果里明确正文来自兜底提取。
- [生成的正文文件过大] → observation 严格截断，完整内容只走 artifact 文件。
- [网页标题为空导致文件名不可读] → 回退到 URL slug 生成文件名。
- [Java 端只做薄适配导致响应解析依赖 JSON 结构稳定] → 锁定 Python 返回协议，并用端到端测试覆盖。
- [工具新增后被误当成 `deep_search` 替代] → 在工具描述、spec 和文档中明确 `web_fetch` 仅用于单 URL 抓取。

## Migration Plan

1. 在 `reactor-tool` 增加 `trafilatura` 依赖和 `web_fetch` 协议模型。
2. 实现 `WebFetcher` 与 `/v1/tool/web_fetch` 路由，确保每次成功都返回 `fileInfo`。
3. 为 Python 端补单元测试和路由测试。
4. 在 Java 运行时新增 `WebFetchTool`，并把它装配进默认工具集合。
5. 在 `WebFetchTool` 中消费 `fileInfo` 并调用 `registerGeneratedArtifact(...)`，让后续 ledger 落入 `ai_agent_artifact`。
6. 运行 Python/Java 回归测试并更新文档。

回滚策略：

- 若 Python `web_fetch` 不稳定，可直接移除 Java `web_fetch` 工具注册并回滚 `reactor-tool` endpoint。
- 因为本次不修改 `deep_search`，回滚不涉及现有搜索主链路。

## Open Questions

- 是否需要在 observation 中标识“正文来自 trafilatura 还是 fallback”；本次默认不显式暴露，仅作为实现细节。
- 是否需要为 `web_fetch` 增加前端专用展示卡片；本次默认不做，仍走通用文件产物与 observation 展示。
