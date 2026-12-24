## ADDED Requirements

### Requirement: Reactor tool service SHALL fetch a single HTML page and extract readable content
系统必须提供一个单 URL 的 `web_fetch` 能力，用于抓取指定网页并返回适合主智能体继续推理的正文内容，而不是要求调用方复用 `deep_search` 流程。

#### Scenario: Successful HTML page fetch returns extracted content
- **WHEN** 调用方以 `http://` 或 `https://` URL 请求 `web_fetch`
- **THEN** 系统必须下载该网页并返回提取后的正文内容
- **THEN** 返回结果必须包含 `title`、`finalUrl`、`content`、`contentFormat`、`wordCount`
- **THEN** 默认输出格式必须为 `markdown`

#### Scenario: Extraction falls back when primary parser returns empty content
- **WHEN** 网页下载成功但 `trafilatura` 未能提取出正文
- **THEN** 系统必须回退到 HTML 文本兜底提取
- **THEN** 只要网页可读，系统不得因为主提取器失败而直接返回空成功结果

### Requirement: Successful web fetch SHALL always persist the parsed content as a file artifact
系统在每次成功抓取网页后，必须把完整解析正文保存为工作区文件产物，并在返回结果中提供该文件信息。

#### Scenario: Success response always includes file info
- **WHEN** `web_fetch` 成功返回正文内容
- **THEN** 响应中必须包含至少一个 `fileInfo` 项
- **THEN** 文件内容必须是完整解析正文，而不是仅包含截断摘要
- **THEN** 文件名必须优先使用网页标题生成，标题为空时回退到 URL slug

#### Scenario: Inline content may be truncated without affecting the saved file
- **WHEN** 提取后的正文超过内联返回阈值
- **THEN** 响应中的 `content` 可以被截断
- **THEN** 保存到工作区文件中的正文必须保持完整
- **THEN** 响应必须显式标记正文已被截断

### Requirement: Java agent runtime SHALL expose a standalone web_fetch tool
Java 主智能体运行时必须提供一个独立的 `web_fetch` 工具，通过现有远端工具链路调用 `reactor-tool /v1/tool/web_fetch`，并把返回文件登记到 artifact 链路中。

#### Scenario: WebFetchTool invokes reactor-tool and registers the returned file
- **WHEN** 主智能体调用 `web_fetch` 并收到成功响应
- **THEN** Java 运行时必须把返回的 `fileInfo` 转换为产物文件对象
- **THEN** Java 运行时必须调用现有 artifact 登记链路注册该文件
- **THEN** 该文件必须可被后续 execution ledger 持久化为输出 artifact

#### Scenario: WebFetchTool returns concise observation to the main agent
- **WHEN** Java `WebFetchTool` 处理成功响应
- **THEN** 返回给主智能体的 observation 必须包含标题、最终 URL 和正文摘要
- **THEN** observation 不得内联整篇网页正文
- **THEN** observation 必须明确提示完整内容已保存为文件产物

### Requirement: Introducing web_fetch SHALL NOT alter existing deep_search behavior
系统新增 `web_fetch` 后，现有 `deep_search` 的执行逻辑、流式协议和结果落盘行为必须保持不变。

#### Scenario: Existing deep_search flow remains unchanged
- **WHEN** 系统新增并启用 `web_fetch`
- **THEN** `deep_search` 的请求入口、SSE 阶段语义和最终结果文件行为必须保持原有逻辑
- **THEN** `deep_search` 不得被重定向到 `web_fetch`
- **THEN** 主智能体原有调用 `deep_search` 的路径不得因为本变更产生行为回归
