# 架构降熵 P1 进度

> 背景与路线图见《Cute架构降熵分析总报告-2026-12-24》（P1 删除批与迁移收敛等）。
> 执行分支 `OWWZO/arch-entropy-p1`（worktree `arch-entropy-p1`，基线 master `285130a51`，P0 已合并）。
> 各批次独立提交、**未 push、未合并 master**；提交号以 `git log` 为准。

## 批次A：specs 与 openspec 两套都入库一起用

王已拍板两套都留。本批把此前只存在本机、被 `.gitignore` 排除的
`specs/` 与 `openspec/` 从主仓库只读复制入库，并写清分工。

### 入库内容

- `specs/`：236 文件（.md 229、.json 5、.yaml 2，约 2.2MB），
  spec-kit 编号功能规格（001–033，含 `specs/README.md` 索引）。
- `openspec/`：180 文件（.md 145、.yaml 35，约 0.64MB），
  其中 `changes/` 179 文件、`config.yaml` 1 文件；
  `openspec/specs/` 当前为空目录，Git 不跟踪空目录，归档填充后自然入库。
- `.gitignore`：移除 `/specs/`、`/openspec/` 两行忽略，
  并更新其上方注释说明已入库；其余本地 Agent 资产忽略不变。
- `specs/README.md`：更新「默认不纳入 Git」旧口径为 2026-12-24 P1 起纳入 Git，
  并指向 CLAUDE.md 分工说明；编号规则与目录索引不变。

### 入库前扫描（全量，只看形态/键名、不输出真值）

- 密钥形态：`sk-` 前缀、GitHub/AWS/Slack token、私钥头、Bearer 长串、JWT、
  `api key/token/secret/password` 赋值、URL 内嵌凭据、长高熵随机串，
  均无真值命中。命中逐个判定均为误报：
  - `specs/021-.../contracts/ipage-bsk-client.md:216` `secret:` 赋值为
    `process.env.*` 环境变量引用，非真值；
  - `specs/027-.../contracts/binding-api-contract.md:112` `secret =` 为解密函数调用，非赋值真值；
  - `specs/010-.../quickstart.md` 三处 `apiKey/password` 为 `${...}` 环境变量占位；
  - `specs/027-.../contracts/qqbot-transport-contract.md:35` token 值为带尖括号的占位符；
  - `specs/031-.../contracts/admin-config-api.md:16` apiKey 值为 redacted 占位符。
- 大文件：无 >1MB 文件，最大为 `specs/033-aihot-java-port/tasks.md` 约 72KB。
- 构建产物/二进制：无二进制扩展名、无 NUL 字节；仅
  `specs/024-hermes-full-compact/tasks.md` 为混合编码文本（非纯 UTF-8），
  按历史原文原样入库，不转码。
- 本地绝对路径：`specs/` 内 8 个文件共 19 行含本机绝对路径
  （历史规格记录的分支/目录位置），无凭据信息，按历史原文保留；
  `openspec/` 无此类命中。
- 邮箱/公网 IP 上下文：无命中。
- 不入库清单：无。两目录全部文件均入库（空目录 `openspec/specs/` 除外，见上）。

### /ui/docs/ 核查结论：保持忽略

主仓库 `ui/docs/` 共 117 文件约 21MB，仅两个子目录：
`design-proposals/`（73 文件，含 `.playwright-cli/` 产物）与
`superpowers/`（44 文件，动画/演示 deck 资产）。
构成以 .png 42、.yml 41、.html 15、.log 5、.woff2 3、.mp4 2 为主，
.md 仅 5 个且均为原型/品牌规格说明；含 >1MB 文件 3 个（png 1、mp4 2）。
判定为本地原型与媒体资产目录，非应入库文档，
`/ui/docs/` 忽略保持不变，未复制、未入库。
若日后其中某份设计文档需沉淀，应单独挑出审查后移入 `docs/` 入库。

### 两套分工（写在何处）

根目录 `CLAUDE.md` 的 `## Specs and Plans` 一节顺原有条目新增小节
「specs/ 与 openspec/ 分工」：`specs/` 为 spec-kit 编号功能规格
（历史与新功能规格、已落地契约真相源），`openspec/` 为变更提案流程
（`changes/` 提案 → 归档沉淀规格）；判据一句话：独立功能需编号规格全套
走 `specs/`，已有能力的增量变更先走 `openspec/changes/`。

### 验证

- `git check-ignore` 对 `specs/`、`openspec/` 下样本文件均返回未忽略（退出码 1）；
  `/ui/docs/` 样本仍被忽略。
- 入库文件数与主仓库一致：specs 236、openspec 180（不入库清单为空）。
- 提交后 `git status` 干净。

## 批次B：vitest 存量红清零

P0 摸底口径为 2361 用例 2 failed；本批在基线 `4128d779b` 实跑全量
（`pnpm install --frozen-lockfile` 后 `pnpm test`，ui/.env 从主仓库
只读复制、gitignored 未入库）为：Test Files 3 failed / 311 passed（314），
Tests 2 failed / 2364 passed（2366），另有 1 个 suite 整体加载失败
（其 4 条用例未计入总数）。逐个处置如下，无 skip、无删/放宽断言。

### 1. `scripts/check-ui-debt.test.mjs` suite 加载失败（真 bug，修被测代码）

- 现象：`SyntaxError: Invalid or unexpected token`，4 条计数口径用例
  一条都没跑。`node --check` 两文件均通过。
- 根因：被测模块 `scripts/check-ui-debt.mjs` 首行是
  `#!/usr/bin/env node`，vitest transform 不剥 shebang，import 即语法错。
- 处置：删 shebang 并在文件头注明勿加回。依据：该脚本全部调用恒为
  `node scripts/check-ui-debt.mjs`（package.json 的 check:tokens /
  check:debt，仓内无直接执行引用），shebang 本就用不上。
  同目录 audit-css-cascade / check-design-tokens 仍有 shebang，
  但无测试 import 它们，本批不动；日后给它们加 import 型测试须同样去 shebang。

### 2. `ToolCatalog.test.tsx`「opens a tool detail from a list card」（测试过期，修测试）

- 现象：`TypeError: Cannot read properties of null (reading 'useState')`，
  栈在 `usePrefersReducedMotion` ← `ToolCatalogList`。
- 根因：该用例直调 `ToolCatalogList({...})` 取元素树找卡片 onClick，
  不经 React 渲染器；组件后来（359876495「reduced 非响应式读取换 hook」
  等动效批）顶层加了 `usePrefersReducedMotion` 与 `useListItemMotion`
  两个 hook，直调时 dispatcher 为 null。组件现行契约无误，是测试写法过期。
- 处置：测试文件 mock 叶子 hook `@/hooks/usePrefersReducedMotion`
  为纯函数返回 false（与 node 环境无 matchMedia 时真实返回值一致；
  `useListItemMotion` 内部也只调它）。原断言（卡片存在、点击回调
  收到该工具）一字未改。

### 3. `src/main.test.ts`「挂载应用到 #root」（环境/时序 flaky，修测试隔离）

- 现象：全量并行跑超时 5000ms（5013ms），单跑约 1115ms 通过。
- 根因：用例只 mock 了 App 与 react-dom/client，`import('./main')`
  仍静态拉入口全部副作用依赖：lib/motion（→ motion/react）、
  lib/theme、disableDevtools 及 6 个样式表（经 Tailwind 插件 transform，
  是耗时大头）。并行负载下 import 超过默认超时，与挂载逻辑无关。
- 处置：mock 上述副作用依赖与样式表为空模块，并新增断言
  `initTheme` / `installPageVisibilityGate` 各被调用 1 次
  （入口契约只增不减）；createRoot/render 原断言不变。
  单跑耗时 1115ms → 30ms，不再对并行负载敏感，未改超时值。

### 验证（本批改动后实跑）

- 全量 vitest：Test Files 314 passed（314）；
  Tests 2370 passed / 0 failed / 0 skipped（2370，
  含恢复计入的 check-ui-debt 4 条）。批次E 可将 CI vitest 转阻塞。
- `pnpm lint`：0 errors / 125 warnings（存量 warning，
  改动三文件无新增）。
- `npx tsc -b`：退出码 0。
- `pnpm check:tokens`：通过，计数与基线持平
  （design tokens 0 violations；ui debt 七项均等于基线），
  未抬任何基线。
- lockfile 未变动（frozen-lockfile 安装）。

## 批次C：Java 存量红清零

判定标准以「CI 干净环境能跑」为准：CI 无 `application-dev.yml`、
无本地 MySQL，依赖本地配置/服务的测试不靠复制配置跑绿，
要么夹具化、要么显式隔离登记。

### 初始清单（2026-12-24 实跑，干净环境）

全量 `mvn test -Dskip.tests=false -DskipTests=false`：
Tests run 3946，Failures 18，Errors 43，Skipped 2，红类 21 个
（domain 1819/1F、case 382/5F+1E、trigger 188 绿、
infrastructure 219/1E、app 1338/12F+41E）。

### 真 bug（修 prod，4 处）

1. hotspot 资源 JSON 被 `.gitignore` 的 resources 通配误杀未入库，
   `HotspotIndustryPackLoader` 构造即抛错，连带全部
   `@SpringBootTest` 上下文加载失败。主仓库 master 已有同修
   `22e9bb87d`，cherry-pick 为 `b7507933a`（43 文件入库 +
   gitignore 白名单），与 master 内容一致、后续合并无冲突。
2. `ConversationRowMapper` 产物行收口两处：显式
   `fileListOnly=false` 的产物行被工具卡收口误丢；
   legacy 文件事件带 toolCallId 被放行渲染，与回放口径不一致。
3. `McpRegistry.toClassicResult` 对 modern 结果可空的
   `isError` 直接透传，classic builder 要求非空而抛错，
   改 `Boolean.TRUE.equals(...)`。
4. `ToolSchemaNormalizer` 把 oneOf/anyOf/allOf 组合 schema
   （task_stop 二选一）误报为不完整 object schema：
   组合分支里只有 required 的节点不再补 type/properties，
   顶层组合 schema 缺 required 补空数组但不告警。

### 测试过期（修测试，依据现行契约）

- `ToolContractCoverageTest` 基线整份重生成：workspace 四工具
  schema 自基线提交后已演进、task_stop 随规范化口径变化，
  5 条 hash 更新、其余 28 条不变。
- `ConversationRowMapperTest`：agent_list 现有专属 list 卡，
  displayKind 期望 text→list。
- `ConversationTurnReplayApplicationServiceTest` fixture 同步
  现行读取路径（queryRunsByTurnId 定向读、queryRunSummary
  按 requestId 反查轮次、queryRecentSessionRuns 兜底）。
- `EventIngestApplicationServiceTest`：幂等键已带 commandId
  防多条 completion 互吞，夹具与断言同步。
- `SendMessageResumeTest`：断言文案对齐现行 send_message。
- `AgentToolCollectionFactoryTest`：旧 PascalCase 工具名全量
  canonical 化（agent/task_stop/agent_list/send_message 等）；
  读 dev yml 校验白名单的方法在配置缺失时跳过该 profile
  （本地存在仍校验）。
- `WorkspaceFileAccessToolTest`：symlink 拒绝错误码已细化为
  `*_symlink_refused`，断言同步。
- `ReplayProjectorBeanTopologyTest`：补 controller 新增依赖的
  mock bean。
- `WorkspaceReadImageLimitTest`：GIF 夹具改手工 1x1 GIF89a
  字节，避开 jai-imageio GIF writer 对 1x1 ARGB 的 NPE
  （是否命中取决于 SPI 注册顺序，flaky 根因）。
- `ChannelBindingQrServiceTest` 竞态 flaky：服务先落
  COMPLETED 再起连接激活，等待条件补齐激活回调/error/
  重试次数，记录器改线程安全集合；断言未改。

### 环境依赖夹具化（不隔离、真跑）

- `ApiTest`：纯打印实验不用任何 Bean，去掉 @SpringBootTest。
- `ConfigProfileLoadingTest`：改自带夹具配置链
  （test resources 下 config-profile-probe，假数据源属性
  只验装配不连库）。
- `DataSourceConfigProfileTest`：配置位置改 optional，
  无 mysql 属性时本就不建数据源 bean。
- `WorkspacePathsTest`：改临时目录搭 monorepo 布局，
  不再依赖真实 checkout 目录结构。

### 环境隔离登记表（统一口径：类级 @Ignore）

全仓测试为 JUnit4，隔离用类级 `@Ignore("原因+恢复条件")`
（surefire 计 skipped），不用 surefire exclude 藏测试。
以下 13 类均为 `@SpringBootTest`，CI 干净环境无 dev 配置与
依赖服务、上下文无法加载。恢复条件统一为：备齐本地 dev 配置
与依赖服务后移除 @Ignore 单独运行，或改造成自带 fixture 的
集成测试。

| 测试类 | 环境依赖 |
|---|---|
| dao/AiClientApiDaoTest | 真实 MySQL ai_client_api 表增删改查 |
| dao/AiClientModelDaoTest | 真实 MySQL ai_client_model 表 |
| dao/AiClientToolMcpConfigDaoTest | 真实 MySQL ai_client_tool_mcp 表 |
| domain/HistoricalRunRepairTest | 一次性存量修复，需真实账本库 + 显式 -Drepair.runIds |
| PrometheusMetricsGeneratorTest | 手工指标生成脚本，写 /tmp 文件循环 sleep，非断言型 |
| ElkBlacklistDataTest | ELK/外部数据 |
| prompt/DynamicAutoAgentTest | 真实 LLM/MCP 跑完整 Agent |
| prompt/TraePromptTest | 真实 LLM/MCP 跑完整 Agent |
| spring/ai/AiAgentMCPESTest | LLM/MCP/ES |
| spring/ai/AiAgentStepTest | 真实 LLM |
| spring/ai/AiSearchMCPTest | 搜索 MCP |
| spring/ai/DynamicRateLimitQueryTest | MySQL/限流数据 |
| spring/ai/OpenAiTest | OpenAI/向量服务 |

另登记两组既有门控（本批未改机制）：

- hotspot 22 个 MySQL testcontainers 类
  （`org.wwz.ai.hotspot.*Test`，经 HotspotMySqlTestSupport
  以 Assume 门控 Docker 可用性）：本地无 Docker 时
  Tests run 0；CI ubuntu 有 Docker 会真跑，**本地未验证**，
  结果以 CI 首跑为准。
- `BskServeSessionTest` 既有 Assume 跳过 2 条，保持不动。

surefire exclude 处置：`Cute-agent-app/pom.xml` 原 15 条
exclude 全部删除——8 条存活类转上表 @Ignore 登记；
7 条指向已删除类的僵尸条目直接删（domain/AgentTest、
domain/AutoAgentTest、domain/FlowAgentExecuteTest、
spring/ai/AiAgentTest、spring/ai/AutoAgentTest、
spring/ai/FlowAgentMCPTest、spring/ai/FlowAgentTest）；
pom 内留注释说明隔离口径与本登记表位置。不再有无说明 exclude。

### 验证（本批改动后实跑，2026-12-24）

- 全量 `mvn -B -ntp clean test -Dskip.tests=false
  -DskipTests=false`：BUILD SUCCESS。
  Tests run 3923，Failures 0，Errors 0，Skipped 15
  （13 个 @Ignore 类各计 1 + BskServeSessionTest 2）。
  分模块：domain 1819、case 382、trigger 188、
  infrastructure 219（S2）、app 1315（S13），均 0F/0E。
- 守卫（CI 同口径 `-Dtest=*BoundaryTest,DddArchitectureGuardTest`）：
  BUILD SUCCESS，0F/0E。本批未触碰守卫白名单相关代码，
  白名单无增减。
- 提交：`b7507933a`（hotspot 资源 cherry-pick）、
  `f290ad5eb`（真 bug 批）、`740604aa3`（过期测试对齐）、
  `9e5c17524`（schema 误报与 flaky 收尾）、
  `476bf8457`（环境隔离登记）。未 push、未合并 master。

### CI 转阻塞剩余条件

Java 存量红已清零（登记隔离除外），达到转阻塞的代码条件。
剩余：push 后 CI 连续一周全绿再删 ci.yml 的
`continue-on-error`（批次E）。注意 CI 上 hotspot 22 类
MySQL testcontainers 会真跑、本地未验证，首跑若红需单独处置；
AgentToolCollectionFactoryTest 的 dev 白名单校验在 CI
无 dev yml 时跳过该 profile，属预期行为。

## 批次D：cute-tool pytest 存量红清零

判定标准以「CI 干净环境能跑」为准：ubuntu、无 `.env`、无本地
服务。本地验证同口径：worktree 内 `uv sync --frozen --group dev`
独立 `.venv`，不复制主仓库 `.env`，进程环境密钥类变量清掉后跑。

### 初始清单（2026-12-24 实跑）

CI 旧口径（带 4 条 deselect + `--continue-on-collection-errors`）：
840 passed / 7 failed / 2 collection errors / 3 skipped /
17 deselected。被 deselect 的两文件（test_mrag_image_retriever、
test_mrag_eval_trace，共 15 条）单独跑为 9 failed / 6 passed；
grok 两条 live 在无 key 时自跳过、本地有 `.env` 时真调外部模型。

### 真 bug（修 prod）

- MRAG embedding 类型无缺省：`MRAG_IMAGE_INDEX_MODE` 默认
  multimodal，但 `IMAGE_EMBEDDING_TYPE`/`TEXT_EMBEDDING_TYPE`
  未配置时构造 ImageRetriever/TextRetriever/AgenticRAG 直接抛
  ValueError。与 `.env_template` 对齐默认 dashscope/openai
  （显式填错仍报错）。`VectorStoreConfig` 文本维度缺失改走
  `_read_int_env` 给明确 ValueError，不再 `int(None)` TypeError。

### 测试过期（修测试，依据现行契约）

- `test_service_common_seam`：`docread/_service_common` 已随文档
  工具退役删除（838568e44），改指向 `docread/service.py` 等价
  私有函数，断言不变。
- `test_recovery_encoding`：`recover_doc_tool_args` 同批退役且无
  等价物，删除过期测试文件（2 个 collection error 清零）。
- `test_service_role_routing`：bash 单发端点已由 shell session
  路由取代，断言改 `/v1/shell` 反代与 sandbox shell 路由；
  sandbox_routes/sandbox_proxy 过期 docstring 同步修正。
- `test_file_util_upload`：上传成功后新增读回校验（614bfbc28），
  假会话补 GET 并断言 download/preview 各读回一次。
- `test_file_manage_api`：legacy 回退补 mock 后缀精确/唯一匹配
  两步，前三步全缺失只让 legacy 命中。
- `test_grok_channel`：钉死 `LLM_MAX_RETRIES=1`，重试次数不随
  `.env` 漂移（默认 2 即总尝试 3 次）。
- `test_code_interpreter_runtime_guard`：相对写落工作区根是现行
  契约（executor cwd、产物 workspace 快照采集同口径，output/
  靠 build_output_path 显式构造），断言改工作区根并校验内容；
  中文文件名与 ASCII 同口径，旧 BASELINE 归因不成立。
- `test_mrag_eval_trace` 两条简单问题用例：断言对齐
  `AgenticRAG.run()` 现行 stage 事件契约（task/route/answer/
  final + 答案 chunk 透传）。

### 环境依赖夹具化（不隔离、真跑）

- `test_mrag_image_retriever` / `test_mrag_eval_trace`：此前整
  文件 deselect。改为 `setUpModule` 注入 `.env_template` 口径
  向量维度/召回阈值夹具真跑（向量库与模型在用例内已 Mock，
  不连 Qdrant/外部模型），15 条全绿。
- `test_python_sandbox_executor`：Windows 临时目录清理偶发
  WinError 32 flaky，`ignore_cleanup_errors=True` 只容错清理。

### 环境隔离登记表（统一口径：测试内显式 skip + opt-in 门控）

不用 CI deselect 藏测试。恢复条件均为显式设 opt-in 变量并备好
对应外部服务/凭据后单独运行。

| 用例 | 环境依赖 | 恢复条件 |
|---|---|---|
| test_grok_channel GrokLiveProbeTest / GrokAskLlmLiveTest | 真调 grok 兼容接口 | `RUN_LIVE_GROK_TEST=1` + OPENAI_API_KEY/BASE_URL（本批由「有 key 即跑」改显式 opt-in） |
| test_mrag_vlm VLMEnvSmokeTest | 真实 VLM 联调 | `RUN_MRAG_VLM_SMOKE_TEST=1`（既有门控） |
| test_e2b_desktop_startup_diagnostics | 真实 E2B 桌面沙箱 | `RUN_E2B_DESKTOP_DIAGNOSTIC=1` + E2B_API_KEY（既有门控） |
| test_e2b_session_sync_security POSIX 权限位 | POSIX 文件权限 | CI ubuntu 真跑，Windows 跳过（既有 skipIf） |

ci.yml cute-tool job 已删除 4 条 deselect 与
`--continue-on-collection-errors`；`continue-on-error` 保留，
CI 连续一周全绿后批次E 转阻塞。`tests/BASELINE.md` 已按新
口径重写。

### 验证（本批改动后实跑，2026-12-24）

全量 `python -m pytest -q -p no:cacheprovider -rs tests/`
（干净环境口径）：**868 passed / 5 skipped / 0 failed /
0 errors**，68 subtests passed。5 skipped 与上表一致；
P0 鉴权 `test_cute_tool_auth.py` 12 条在全量内绿。
提交：`ab84ff33a`（MRAG 缺省与夹具化）、`1de05cf1e`
（过期测试对齐）、`696536260`（live opt-in + CI 去 deselect）。
未 push、未合并 master。

### CI 转阻塞剩余条件

cute-tool 存量红已清零（登记隔离除外），达到转阻塞的代码条件。
剩余：push 后 CI 连续一周全绿再删 ci.yml 的
`continue-on-error`（批次E）。注意本地验证为 Windows，
CI ubuntu 上 POSIX 权限位用例会真跑、Windows 文件锁 flaky
不适用，首跑结果以 CI 为准。
## 批次E：CI 三路全量测试转阻塞

三路存量红已在批次B/C/D 清零并本地实跑全绿，本批删掉
`.github/workflows/ci.yml` 中 vitest、Java 全量、pytest 三个
step 的 `continue-on-error`（及 step 名里的 report-only），
任一路红即拦合并。原定「CI 连续一周全绿再转」的一周观察期
不再等待：目标是先达到可转阻塞状态，首跑若红是预期报警、
单独处置，不退回报告模式。

保留不变的收集全量结果机制：vitest/Java 两步的
`if: ${{ !cancelled() }}`（前置门禁红仍跑完）、Java 全量的
`-Dmaven.test.failure.ignore=true` + 末尾 surefire 汇总脚本
（有 failure/error 本步变红）、surefire 报告 artifact 上传。

命令与本地验证口径核对（本批逐条核）：

- Java：Boundary 与全量两步均带双参数
  `-Dskip.tests=false -DskipTests=false`，与批次C 本地全量
  口径一致；仓库无 mvnw，CI 用 ubuntu runner 自带 mvn +
  setup-java 的 maven 缓存（P0 既有设计）。
- vitest：`pnpm test`（= `vitest run` 全量），与批次B 口径一致。
- pytest：`uv run --no-sync python -m pytest -q
  -p no:cacheprovider tests/`，无 deselect、无
  `--continue-on-collection-errors`（批次D 已删，本批复查确认），
  与批次D 本地口径一致（本地多带 `-rs` 只影响 skip 原因展示）。
- 版本对齐：Java 21 = 根 pom `java.version`/
  `maven.compiler.release` 21；Node 24 与 ui `@types/node ^24`
  对齐（package.json 无 engines/packageManager 声明）；
  pnpm 10 读 lockfileVersion 9.0 的 `ui/pnpm-lock.yaml`，
  `--frozen-lockfile` 安装；Python 由 cute-tool
  `.python-version` 钉 3.11，满足 pyproject
  `requires-python >=3.11,<4.0`，uv 缓存键为 `cute-tool/uv.lock`。
- YAML 语法：PyYAML 解析通过，三 job 结构完整、无残留
  `continue-on-error`。

### 首跑已知风险（本地 Windows 验证覆盖不到）

- hotspot 22 个 MySQL testcontainers 类：本地无 Docker 未真跑
  （Assume 门控，Tests run 0），CI ubuntu 有 Docker 会真跑，
  是 Java 路首跑最大的未知数，红了单独处置。
- pytest POSIX 权限位用例
  （`test_e2b_session_sync_security`）：Windows 跳过、
  ubuntu 真跑。
- Windows/Ubuntu 路径分隔符与文件锁语义差异：本地文件锁类
  flaky（如批次D 的 WinError 32）在 ubuntu 不适用，
  反之 ubuntu 专属的路径/权限问题本地也测不到。

## P1 汇总（批次A–E）

基线 master `285130a51`，分支 `OWWZO/arch-entropy-p1`，
各批独立提交、未 push、未合并 master。

| 批次 | 内容 | 提交 |
|---|---|---|
| A | specs（236 文件）与 openspec（180 文件）两套入库 + 分工说明 | `653b78f18`、`4128d779b` |
| B | vitest 存量红清零（shebang 真 bug、ToolCatalog/main.test 过期与 flaky） | `407db2294` |
| C | Java 存量红清零（4 处真 bug、过期测试对齐、夹具化、13 类 @Ignore 隔离登记、删 15 条 surefire exclude） | `b7507933a`、`f290ad5eb`、`740604aa3`、`9e5c17524`、`476bf8457`、`6d385cc07` |
| D | cute-tool pytest 存量红清零（MRAG 缺省真 bug、过期测试对齐、MRAG 夹具化、live opt-in 隔离、CI 去 deselect） | `ab84ff33a`、`1de05cf1e`、`696536260`、`f02daef15` |
| E | CI 三路全量测试转阻塞 + 本汇总 | 本批提交 |

三路最终数字（本地实跑，2026-12-24）：

- vitest：2370 passed / 0 failed / 0 skipped。
- Java 全量：3923 run / 0 failures / 0 errors / 15 skipped。
- cute-tool pytest：868 passed / 5 skipped / 0 failed。

隔离登记总数：Java 13 类类级 `@Ignore`（surefire 计 13
skipped，另 `BskServeSessionTest` 既有 Assume 跳过 2 条，
合计 15）；pytest 5 skipped（grok live 2、MRAG VLM smoke 1、
E2B 桌面诊断 1、POSIX 权限位 1，均为显式 opt-in/平台门控）；
vitest 0 skip。三路均无 CI deselect/exclude 藏测试。

未验证项：

- CI 首跑结果（本分支未 push，workflow 尚未在 GitHub 上跑过）。
- hotspot 22 个 MySQL testcontainers 类在有 Docker 环境的
  真跑结果（本地无 Docker，见批次C 登记）。
- pytest POSIX 权限位用例在 ubuntu 的真跑结果。

合并后待王定：

- push 时机（push master 或开 PR 即激活转阻塞后的 CI，
  首跑红按上面风险清单单独处置）。
- worktree `arch-entropy-p1` 与分支 `OWWZO/arch-entropy-p1`
  合并后的去留。
