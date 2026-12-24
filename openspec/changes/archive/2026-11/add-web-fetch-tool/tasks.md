## 1. Reactor-tool web_fetch endpoint

- [x] 1.1 为 `reactor-tool` 增加 `trafilatura` 依赖和 `WebFetchRequest` 协议模型
- [x] 1.2 实现 `WebFetcher`，完成 HTML 下载、`trafilatura` 提取和 `BeautifulSoup` fallback
- [x] 1.3 在 `reactor-tool` 中新增 `/v1/tool/web_fetch` 路由并返回统一的 `code/data/fileInfo/requestId` 结构
- [x] 1.4 确保每次成功抓取都把完整解析正文保存为工作区文件产物并返回 `fileInfo`
- [x] 1.5 为 Python 端补充 `test_web_fetcher` 与 `test_web_fetch_api` 回归测试

## 2. Java web_fetch tool integration

- [x] 2.1 在 Java runtime 中新增 `WebFetchTool`，实现参数解析、远端请求、结果解析和摘要 observation 生成
- [x] 2.2 在 `WebFetchTool` 中把返回的 `fileInfo` 注册到现有 artifact 链路，确保后续可落入 `ai_agent_artifact`
- [x] 2.3 在 `AgentToolCollectionFactory` 中注册 `web_fetch`，并补充 `ReactorConfig` 所需配置项
- [x] 2.4 为 `WebFetchTool` 新增端到端测试，验证远端调用、文件注册和 observation 行为
- [x] 2.5 更新 `AgentToolCollectionFactoryTest`，验证默认工具集合包含 `web_fetch`

## 3. Regression and documentation

- [x] 3.1 验证 `deep_search` 未被本次变更修改，保持独立执行和落盘行为
- [x] 3.2 运行 Python 与 Java 的目标测试集，确认 `web_fetch` 闭环通过
- [x] 3.3 更新 `reactor-tool/README.md`，说明 `web_fetch` 的单 URL 抓取和强制文件产物行为
