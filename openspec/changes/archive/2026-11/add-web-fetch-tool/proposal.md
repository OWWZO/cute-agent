## Why

当前主智能体缺少一个独立的单页网页抓取工具。遇到“读取某个网页正文并继续推理”的场景时，只能复用 `deep_search` 或依赖外部能力，这会把“搜索”和“读取指定页面”两种不同意图混在一起，也让长网页正文难以稳定沉淀为工作区文件产物。

这个变更现在需要单独收口，因为仓库已经具备 `reactor-tool` 远端工具服务、Java 运行时工具适配器、以及 `ai_agent_artifact` 产物账本链路。新增一个独立的 `web_fetch`，可以在不改 `deep_search` 的前提下补齐“抓取单页、提取正文、强制落文件、回主智能体摘要”的能力闭环。

## What Changes

- 在 `reactor-tool` 新增 `/v1/tool/web_fetch`，接收单个 URL，请求返回提取后的正文、最小 metadata 和文件产物信息。
- `reactor-tool` 使用 `trafilatura` 提取网页正文，并在提取失败时回退到 `BeautifulSoup.get_text()`，保证单页抓取具备稳定兜底能力。
- `reactor-tool` 每次成功抓取后都强制把完整解析内容保存为工作区文件产物，返回 `fileInfo`，行为对齐 `deep_search` 最终结果文件。
- Java 主链路新增本地 `web_fetch` 工具，直接调用 `reactor-tool /v1/tool/web_fetch`，注册返回文件产物，并向主智能体返回简洁 observation。
- 保持 `deep_search` 的执行逻辑、SSE 协议、工作区落盘和主智能体调用链完全不变；`web_fetch` 是独立新增能力。

## Capabilities

### New Capabilities
- `web-fetch-tool`: 规范单个网页抓取、正文提取、强制文件产物落盘、Java 工具接入以及对主智能体的摘要返回。

### Modified Capabilities

## Impact

- Python 工具服务：`reactor-tool` 的依赖、协议模型、网页抓取实现、FastAPI 路由与文档。
- Java Agent 运行时：`BaseTool` 实现、工具装配、Reactor 配置项和工具测试。
- Artifact 持久化链路：`web_fetch` 返回的 `fileInfo` 将通过既有 `registerGeneratedArtifact -> execution ledger -> ai_agent_artifact` 路径入账。
- 依赖新增：Python 侧增加 `trafilatura`。
