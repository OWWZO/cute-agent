---
title: LLM 502 重试与工具告警根因修复计划
type: plan
status: done
owner: wwz
created: 2026-12-10
last_reviewed: 2026-12-10
scope: infrastructure + domain + case + cute-tool + docs
supersedes:
superseded_by:
---

# LLM 502 重试与工具告警根因修复计划

> 2026-12-22 计划审计确认已完成，归档。

> 目标：把 2026-12-10 晚间会话中集中出现的四类问题按“真 bug / 能力边界 / 观测告警”分层处理，
> 先修会导致后台任务落库失败的真实代码缺陷，再补工具名自纠正和日志降噪；
> 对 `group/hy` 连续 502、`web_fetch` 不支持 XML/图片、Prompt 缓存收益下降不假装修成“零告警”。

## 1. 结论与优先级

| 编号 | 现象 | 定性 | 优先级 | 本计划处理 |
|---|---|---|---|---|
| A | `group/hy` 连续 502，重试到 `attempt 9/11` | 上游模型/网关故障，项目重试策略放大等待 | P1 | 不改默认重试；补运维建议，另立“重试耗尽前切备用模型”专题 |
| B | `Column 'closing_turn_count' cannot be null` | 真实代码 bug | P0 | 立即修：Java 侧统一兜底 0，并补回归测试 |
| C | `Unknown tool Bash` / `Unknown tool SkillView` | 模型使用了未注册工具名；当前报错正确但自纠正弱 | P2 | 加“最相近已注册工具名”提示；不做泛化大小写/驼峰映射 |
| D | `PROMPT-CACHE-MISS?` / `PROMPT-CACHE-RISK` | 观测告警，不是任务失败 | P3 | 只做降噪和分类，不改变缓存语义 |
| E | `ToolSchemaNormalizer` 补齐 MCP schema | 兼容兜底有效，外部工具定义不规范 | P3 | 本地保留 normalize；日志按工具指纹聚合降噪；外部定义另提 |
| F | `CONTENT_TYPE_UNSUPPORTED` | `web_fetch` 能力边界：XML/图片不属于网页正文 | P2 | 明确路由建议；可选支持 Atom/RSS/XML 文本提取，不把图片塞进 web_fetch |

执行顺序：`B -> C -> F -> D/E`。每个阶段独立测试、独立回滚，不混在一次大重构里。

## 2. 证据基线

- 日志证据：
  - `data/log/log_info.log:31694`：请求 `1796914193746-3016` 进入，模型 `group/hy`。
  - `data/log/log_error.log:12642` 起：`llm-askTool:group/hy` 连续 502 重试。
  - `data/log/log_info.log:5530`：后台任务落库失败，根因 `Column 'closing_turn_count' cannot be null`。
  - `data/log/log_info.log:11581`：`Error: Unknown tool Bash`。
  - `data/log/log_info.log:19134`：`Error: Unknown tool SkillView`。
  - `data/log/log_info.log:1337`：`ToolSchemaNormalizer` 补齐 `mcp___mcp__getChineseCalendar`。
  - `data/log/log_info.log:1358`：`PROMPT-CACHE-MISS? cachedPrompt=0 promptTokens=17601`。
  - `cute-tool/logs/server.log:589569`、`589353`：两条 `CONTENT_TYPE_UNSUPPORTED`。
- 代码证据：
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/tasklist/MyBatisTasklistPersistence.java:241`
  - `Cute-agent-app/src/main/resources/mybatis/mapper/background_task_mapper.xml:92`
  - `Cute-agent-app/src/main/resources/db/schema.sql:900`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolCollection.java:259`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/util/ToolSchemaNormalizer.java:43`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmPromptObservability.java:96`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmPromptObservability.java:210`
  - `cute-tool/cute_tool/tool/web_fetcher.py:957`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/WebFetchTool.java:348`
- 外部实测证据：
  - `https://export.arxiv.org/api/query?id_list=2611.34776` 返回 `application/atom+xml`。
  - `https://news.crunchbase.com/ai/` 重定向到 `image/png`。

## 3. 目标与非目标

### 3.1 目标

- 修复后台任务 PO 可空字段写入非空数据库列的问题。
- 让模型拼错工具名时收到可执行的最相近候选，而不是只收到“请从 schema 里选”。
- 让 `web_fetch` 对 XML/图片的边界更明确，避免 Agent 反复抓同一地址。
- 降低 Prompt 缓存告警和 MCP schema 告警的重复刷屏，但保留真实诊断能力。
- 每一批都能用现有测试体系验证，必要时新增最小回归测试。

### 3.2 非目标

- 本计划不修复 `127.0.0.1:3425` 背后的模型服务；这是网关/上游运维问题。
- 本计划不改 LLM 默认重试次数、退避曲线和总超时。
- 本计划不做“大小写/驼峰模糊执行工具”，避免误调用陌生工具。
- 本计划不把图片抓取、PDF 阅读、OCR 合并进 `web_fetch`。
- 本计划不改 Prompt 缓存生成规则，不为了消 warning 强行伪装缓存命中。

## 4. Phase 0：基线与护栏

### 4.1 改动范围

只补测试或记录基线，不改生产行为。

### 4.2 验证目标

- 对 `closing_turn_count` 建立可复现测试：构造 `RuntimeBackgroundTask.closingTurnCount == null`，确认当前转换会写入 null。
- 对 `Unknown tool` 建立工具名候选测试基线：确认 `Bash`、`SkillView` 当前没有候选提示。
- 对 `web_fetch` 记录两个 URL 的 content-type 作为能力边界证据。

### 4.3 验收

- 新增测试在修复前失败或至少明确暴露旧行为。
- 不修改生产代码。

## 5. Phase 1：修复 `closing_turn_count` 空值写入（P0）

### 5.1 根因

数据库列 `ai_agent_background_task.closing_turn_count` 是 `NOT NULL DEFAULT 0`。
但 `background_task_mapper.xml` 的 INSERT 列显式包含 `#{closingTurnCount}`，Java 侧
`toBackgroundPo()` 又把 `task.getClosingTurnCount()` 原样写入 PO。显式 `NULL` 会让数据库默认值失效，
因此插入失败；失败发生在后台任务注册路径，会直接导致后台任务落库失败。

### 5.2 修复方案

在 `MyBatisTasklistPersistence.toBackgroundPo()` 里对 `closingTurnCount` 做单一兜底：

```java
po.setClosingTurnCount(task.getClosingTurnCount() == null ? 0 : task.getClosingTurnCount());
```

### 5.3 为什么不只改 Mapper

- 只改 INSERT 的 `IFNULL` 会漏掉 `ON DUPLICATE KEY UPDATE` 分支，可能把已有值覆盖成 null。
- Java 侧是所有 upsert 的单一转换点，改这里能同时覆盖 insert 和 update。
- 不改数据库 schema：现列已有 `DEFAULT 0`，缺的是写入侧兜底。

### 5.4 测试

- 在 `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/tasklist/MyBatisTasklistPersistenceBackgroundTaskTest.java`
  或同目录新增最小测试：
  - `closingTurnCount == null` 时，传给 DAO 的 PO 中 `closingTurnCount == 0`。
  - `closingTurnCount == 3` 时保持 3。
- 若现有测试不暴露 DAO 入参，允许把 `toBackgroundPo` 改为包可见静态方法供测试直接调用；不引入新的抽象层。

### 5.5 验收命令

```powershell
mvn -pl Cute-agent-infrastructure -am test -Dtest=MyBatisTasklistPersistenceBackgroundTaskTest -DskipTests=false
```

### 5.6 验收信号

- 日志中不再出现 `Column 'closing_turn_count' cannot be null`。
- 后台任务仍能正常注册、更新和通知，子 Agent 树不因落库失败丢状态。

## 6. Phase 2：`Unknown tool` 增加最相近候选提示（P2）

### 6.1 根因

模型偶尔输出 `Bash`、`SkillView`，但注册名分别是 `bash`、`skill_view`。
`ToolCollection.executeResolved()` 找不到工具时已返回结构化失败，这个行为是正确的；
问题只是失败提示对模型自纠正帮助不足。

### 6.2 修复方案

在 `ToolCollection.executeResolved()` 的 unknown 分支：

- 保留现有 `UNKNOWN_TOOL` 错误码和失败结构，不改成成功。
- 在 `detail` 中新增 `candidates`：从当前有效工具集合里找最相近的少量候选。
- 在 `message` 中追加一句：`Did you mean: <candidate>?`，候选为空则不追加。
- 匹配规则限定为保守规则：
  - 小写后完全相等；
  - 去除 `_`、`-`、空格后相等；
  - `Bash -> bash`、`SkillView -> skill_view` 由第二条自然命中。
- 不做编辑距离泛匹配，避免把 `search` 猜成 `session_search` 之类语义不同的工具。

### 6.3 测试

- 在 `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/tool/ToolCollectionWhitelistTest.java`
  或新增 `ToolCollectionUnknownToolHintTest`：
  - 输入 `Bash`，注册工具含 `bash`，返回 detail 包含 `candidates=["bash"]`。
  - 输入 `SkillView`，注册工具含 `skill_view`，返回 detail 包含 `candidates=["skill_view"]`。
  - 输入完全无关名称，不返回候选。
  - 未知工具仍然是失败结果，`errorCode=UNKNOWN_TOOL`。

### 6.4 验收命令

```powershell
mvn -pl Cute-agent-domain -am test -Dtest=ToolCollectionWhitelistTest,ToolCollectionUnknownToolHintTest -DskipTests=false
```

### 6.5 验收信号

- 真实日志若再出现 `Unknown tool Bash`，工具结果中带 `did you mean bash`。
- 不会误执行任何没有显式注册的工具。

## 7. Phase 3：`web_fetch` 内容类型边界与路由提示（P2）

### 7.1 根因

`web_fetch` 只允许 HTML、Markdown、纯文本、JSON 和 `+json`，见
`cute-tool/cute_tool/tool/web_fetcher.py:933`。当天两类不支持内容：

- arXiv API：`application/atom+xml`，是 XML 订阅流。
- Crunchbase 页面：重定向到 `image/png`，是图片。

这不是下载失败，也不是模型调用失败，而是工具能力边界。

### 7.2 修复方案

分两步，按收益和风险执行：

1. 必做：完善错误详情和 Agent 提示。
   - Python 的 `details` 已带 `contentType / detectedType / finalUrl`，但日志文本只说“仅支持 HTML、Markdown 或纯文本内容”。
   - 把提示文案改为“仅支持 HTML、Markdown、纯文本或 JSON；XML/RSS 请用脚本解析，图片/PDF/Office 请用专门工具或先下载到 workspace”。
   - Java `WebFetchTool.contentTypeUnsupported()` 已按 `detectedType` 给出 Bash 下载/阅读建议；保留该方向，并确保 `application/atom+xml` 映射到 `xml_rss` 提示，而不是笼统 `unknown`。
2. 可选：新增受控 XML 文本提取。
   - 只支持 `application/atom+xml`、`application/rss+xml`、`text/xml`、`application/xml`。
   - 提取标题、链接、摘要、更新时间等文本字段，输出为纯文本。
   - 默认关闭或用环境变量控制，避免改变现有 `web_fetch` 语义。
   - 不处理图片、PDF、Office 二进制。

### 7.3 测试

- Python：
  - 扩展 `cute-tool/tests/test_web_fetcher.py` 的 unsupported content-type 用例，验证 XML/图片返回明确 `detectedType`。
  - 如启用 XML 提取，新增 Atom/RSS fixture，验证输出为稳定文本。
- Java：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/WebFetchStructuredResultTest.java`
    增加 `xml_rss` 失败类提示断言。

### 7.4 验收命令

```powershell
& 'D:\Java Code\ai-agent\Cute-agent\cute-tool\.venv\Scripts\python.exe' -m pytest 'D:\Java Code\ai-agent\Cute-agent\cute-tool\tests\test_web_fetcher.py' -q
mvn -pl Cute-agent-domain -am test -Dtest=WebFetchStructuredResultTest -DskipTests=false
```

### 7.5 验收信号

- 同一地址再次被 Agent 抓取失败时，错误提示明确告诉它“这是 XML/图片，不要重复 WebFetch”。
- 不会把 `image/png` 当成网页正文返回。

## 8. Phase 4：观测日志降噪（P3）

### 8.1 Prompt 缓存告警

当前语义：

- `PROMPT-CACHE-RISK`：同一 session 前后两次请求比较，system/tool/message 形状变化。
- `PROMPT-CACHE-MISS?`：供应商返回 `cachedPromptTokens=0` 且 promptTokens > 500。

修复方向：

- 不改判定逻辑，避免掩盖真实缓存失效。
- 对同一 `sessionId + riskFlags + toolSchemaFingerprint` 做时间窗聚合，例如 10 分钟只完整打印一次，后续打印计数。
- 对 `PROMPT-CACHE-MISS?` 同样按 `requestId` 所在的 session 聚合；窗口内首次输出完整 WARN，后续只输出 DEBUG 计数。
- 保留 `ObservationBundle.cacheStatus/cacheRiskFlags`，账本和 ContextRing 不受日志降噪影响。

### 8.2 MCP schema 告警

当前 `ToolSchemaNormalizer` 自动补齐是正确兜底，不能删除。
但要避免每个请求刷同一条 warning。

修复方向：

- 在 `ToolSchemaNormalizer` 内按 `toolName + normalizedSchemaFingerprint` 做时间窗去重日志。
- 仍每次都执行 normalize，保证请求行为不变。
- 日志保留首次完整样本和后续计数。

### 8.3 测试

- `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/ToolSchemaNormalizerTest.java`：
  - 验证重复 normalize 同一 schema 只产生一次 warning。
  - 验证不同 schema 仍会记录。
- `LlmPromptObservability` 如有现成测试则扩展；没有就新增最小日志 aggregation 测试，不引入日志采集框架。

### 8.4 验收命令

```powershell
mvn -pl Cute-agent-app -am test -Dtest=ToolSchemaNormalizerTest -DskipTests=false
mvn -pl Cute-agent-domain -am test -Dtest=*LlmPromptObservability* -DskipTests=false
```

### 8.5 验收信号

- 同一 MCP 工具 schema 不再每次请求都刷完整 warning。
- 账本中的 `cache_status/cache_risk_flags` 仍准确，前端上下文环仍按真实 token 更新。

## 9. 暂不纳入本计划：LLM 502 的重试策略调整

`group/hy` 连续 502 的直接原因是 `127.0.0.1:3425` 后面的模型/网关不可用。
项目当前默认 10 次额外重试、2 秒起步、最高 60 秒退避，单次业务超时 1200 秒。
这套策略对偶发 5xx 合理，但对“模型已经持续不可用”会放大用户等待。

更合理的长期方案是：

- 连续 N 次同一模型 5xx 后提前进入备用模型，不等主模型 11 次耗尽；
- 或按 provider 维度做短熔断，熔断期间直接切备用模型；
- 或让前台请求在等待超过用户可感知阈值后返回明确“模型暂时不可用”，后台不再无意义重试。

这属于独立的 LLM 韧性专题，涉及 `LlmRequestRetry`、`LlmModelFallback`、`LlmModelCatalog`
和超时/预算策略，不建议和本计划的 P0/P2 修复混在一起。

## 10. 文档影响面

- 本计划新增后，需要同步：
  - `docs/README.md` 的“计划”索引。
- 实际实施后同步：
  - `docs/reference/tools-and-subagents.md`（未知工具候选语义）
  - `docs/architecture/run-registry-and-background-task-lifecycle-contract.md`（`closing_turn_count` 不变量）
  - `docs/architecture/llm-usage-and-stream-tool-identity.md`（告警降噪策略）
  - `docs/reference/webfetch-error-taxonomy.md`、`docs/reference/cute-tool-runtime-contracts.md`、`cute-tool/README.md`（`image/xml_rss` 边界）
  - `docs/reference/test-suite-map.md`（新增测试保护关系）
- 原判断：Phase 1 是纯内部 bugfix、Phase 2 只加错误详情、Phase 4 只做日志降噪，可以不动文档。
- 实际：三处都新增了对外可见的契约细节，已补 `tools-and-subagents.md`、`run-registry-and-background-task-lifecycle-contract.md` 和 `llm-usage-and-stream-tool-identity.md`。
- Phase 3 未启用可选的 XML 文本提取，因此未改 `docs/reference/tool-catalog.md` 与 `docs/reference/webfetch-cache-and-circuit-breaker.md`。

## 11. 完成定义

本计划完成需同时满足：

1. `closing_turn_count` 为 null 的后台任务能正常 upsert，日志不再出现非空列错误。
2. `Unknown tool Bash/SkillView` 的错误结果带候选提示，且不误执行工具。
3. `web_fetch` 对 XML/图片给出明确路由提示；若启用 XML 提取，有 fixture 测试覆盖。
4. MCP schema 告警和 Prompt 缓存告警在同一模式重复出现时按时间窗聚合，不再刷屏。
5. 相关 Java/Python 定向测试通过。
6. `scripts/check-docs.ps1` 通过：`failures: 0`、`broken links: 0`、`broken code anchors: 0`。
7. 由修改代码的 Agent 自查当前 diff，确认“没有新的高价值代码簇需要沉淀”。

## 12. 回滚策略

- Phase 1：回滚 Java 侧 0 兜底即可，不改数据库。
- Phase 2：回滚 unknown 分支提示，保留原 `UNKNOWN_TOOL` 结构。
- Phase 3：先回滚文案；XML 提取作为开关能力，关闭即可回到旧路径。
- Phase 4：恢复原 warn 日志；聚合只影响日志，不影响业务状态。

## 13. 实施记录（2026-12-10）

- Phase 1：`MyBatisTasklistPersistence.toBackgroundPo()` 对 `closingTurnCount` 兜底 0；新增 `nullClosingTurnCountDefaultsToZero` 回归测试。
- Phase 2：`ToolCollection` 未知工具失败结果新增保守候选（忽略大小写/下划线/连字符/空格），保留 `UNKNOWN_TOOL`；新增 `ToolCollectionUnknownToolHintTest`。
- Phase 3：`web_fetch` 错误文案补充 JSON/XML/图片路由；`detectedType` 新增 `image`、`xml_rss`；Java hint 增加 `xml_rss/image` 分支；Python 与 Java 测试已补。受控 XML 文本提取按“可选”项暂不启用。
- Phase 4：新增 `DiagnosticLogWindow`，Prompt 缓存告警与 MCP schema 告警按 10 分钟窗口只完整输出一次，后续计数走 debug；业务状态与账本字段不变。
- 验证：`MyBatisTasklistPersistenceBackgroundTaskTest`、`ToolCollectionWhitelistTest`、`ToolCollectionUnknownToolHintTest`、`WebFetchStructuredResultTest`、`ToolSchemaNormalizerTest`、`LlmPromptObservabilityWarningDedupTest` 通过；`cute-tool/tests/test_web_fetcher.py` 31 passed。
