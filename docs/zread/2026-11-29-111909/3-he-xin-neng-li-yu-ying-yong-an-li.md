---
title: 核心能力与应用案例
type: how-to
status: archived
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
scope: zread-import
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---
你当前在 [核心能力与应用案例](./3-he-xin-neng-li-yu-ying-yong-an-li.md)。本页只回答两个入门问题：**Cute 能做什么**，以及这些能力在真实任务中如何组合成报告、图表、画布与文件产物；环境启动和部署请转到后续页面。仓库首页把项目定位为面向全网研究与复杂数据分析的智能体，并把核心能力概括为全域采集、私有文档证据链、长期记忆和分析交付。Sources: [README.md](README.md), [README.md](README.md), [README.md](README.md)

## 心智模型：从问题到可复查产物

阅读下图前，先认识五个概念：**Observe** 是采集材料，**Evidence** 是保留来源和引用，**Analyze** 是形成判断，**Compose** 是生成交付物，**Remember** 是把偏好、事实和流程沉淀下来。初学阶段不必关心每个类在哪里，只要理解 Cute 不是“搜一次就结束”，而是把一次任务组织成可继续、可复查的闭环。Sources: [README.md](README.md)

```mermaid
flowchart LR
    Q["用户问题"] --> O["Observe<br/>网页/社区/私有文档/数据库"]
    O --> E["Evidence<br/>来源、去重、引用"]
    E --> A["Analyze<br/>RAG / NL2SQL / 代码执行"]
    A --> C["Compose<br/>GenUI / PDF / DOCX / PPTX / HTML"]
    C --> R["Remember<br/>偏好 / 事实 / Skill"]
    R --> O
    K["Tool / Skill / MCP"] -.按需调用.-> A
    H["多 Agent / Human-in-the-loop"] -.过程控制.-> A
```

这张图描述的是**能力闭环**，不是部署拓扑：工具与技能按需加入，多 Agent 与人机协作在需要时介入；最终产物不仅要“好看”，还要求来源和执行记录能跟着产物保留下来。Sources: [README.md](README.md), [README.md](README.md)

落到仓库中，你可以把能力分成三层来看：Java 域模块承载运行时、工具、记忆与执行账本，Python 工具服务承载搜索、RAG、问数、文档生成和代码执行，React 前端承载流式工作台、产物预览和 GenUI 渲染。`runtime/skills` 则保存可复用的程序性流程。Sources: [README.md](README.md), [README.md](README.md)

```text
Cute-agent/
├─ Cute-agent-domain/         Java Agent 运行时、工具、记忆、账本
├─ cute-tool/                 Python 工具服务
│  ├─ tool/deepsearch.py       深度检索
│  ├─ tool/mrag/               多模态知识库检索
│  ├─ tool/nl2sql.py           自然语言转 SQL
│  ├─ tool/code_interpreter*   代码执行与分析
│  └─ docgen/                  PDF / DOCX / HTML / Markdown / PPTX 渲染
├─ ui/                        React 工作台、HITL 卡片、文件预览、GenUI
└─ runtime/skills/            可复用 Skill 手册
```

这个结构不需要现在逐项深入，但它解释了为什么后面的案例会同时提到“工具”“产物”和“记忆”：它们分别来自不同层，却服务于同一次任务。Sources: [cute-tool/cute_tool/api/tool.py](cute-tool/cute_tool/api/tool.py), [ui/src/components/openui/OpenUiRender.tsx](ui/src/components/openui/OpenUiRender.tsx), [Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/DefaultSkillLoader.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/DefaultSkillLoader.java)

## 核心能力总览

对初学者而言，可以先按“我要解决什么问题”来记能力，而不是按模块包名来记。下表把核心能力压缩成问题、结果和代码锚点三列，后续页面再展开实现细节。Sources: [README.md](README.md)

| 核心能力 | 它解决什么问题 | 典型结果 | 可核对的代码入口 |
| :--- | :--- | :--- | :--- |
| 全域研究 | 突破单一搜索引擎或单一平台的边界 | 跨平台报告、热点时间线、竞品观察 | `cute_tool/tool/deepsearch.py` 描述章节拆解、并发检索与合并终稿 |
| 私域 RAG | 让 PDF、Word、PPT、图片、网页进入同一证据链 | 带引用的知识库问答 | `tool/mrag/query/query_processor.py` 负责查询理解、改写与工具选择 |
| NL2SQL / Table RAG | 用自然语言问业务数据库 | SQL、结果预览、图表 | `nl2sql.py` 描述 query 改写、列过滤、推理与 SQL 生成 |
| 数据分析 | 清洗、统计、计算和可视化 | 分析过程、图表、报告文件 | `DataAnalysisTool` 通过远程分析服务边接收事件边汇报 |
| 文档交付 | 把结论变成可分享文件 | PDF、DOCX、HTML、Markdown、PPTX | 文档渲染器注册表登记多种格式 |
| GenUI / OpenUI | 把结论变成可交互界面 | 图表、表单、卡片、3D 场景 | React 端 `OpenUiRender` 渲染 openui-lang 程序 |
| 长期记忆 | 跨会话保留偏好、事实和流程 | 下一次任务不必从头开始 | `LtmManager` 编排记忆 Provider 与生命周期钩子 |
| 工具与 Skill | 按需发现和加载能力，而非一次性塞满上下文 | ToolSearch、Skill 手册、MCP 工具 | `DeferredToolCatalog` 统一本地与 MCP 延迟工具目录 |
| 协作与控制 | 拆分任务、后台运行、必要时请用户确认 | 子 Agent、计划审批、追问恢复 | `BackgroundSubAgentExecutor` 与 `PlanApprovalYieldService` |

Sources: [README.md](README.md), [cute-tool/cute_tool/tool/deepsearch.py](cute-tool/cute_tool/tool/deepsearch.py), [cute-tool/cute_tool/tool/nl2sql.py](cute-tool/cute_tool/tool/nl2sql.py), [cute-tool/cute_tool/docgen/renderers/registry.py](cute-tool/cute_tool/docgen/renderers/registry.py), [Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/DataAnalysisTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/DataAnalysisTool.java), [Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmManager.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/ltm/LtmManager.java), [Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/deferred/DeferredToolCatalog.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/deferred/DeferredToolCatalog.java)

如果你只想在界面和日志里建立“工具名直觉”，可以先看下面这张速查表。它不是完整 API 文档，而是把 Python 工具服务暴露的端点与入门能力对应起来。Sources: [cute-tool/cute_tool/api/tool.py](cute-tool/cute_tool/api/tool.py)

| 你看到的能力 | 常见工具或端点名 | 输入大致是什么 | 输出大致是什么 |
| :--- | :--- | :--- | :--- |
| 深度检索 | `deepsearch` | 研究问题 | 分章报告与来源 |
| 网页抓取 | `web_fetch` | URL | 正文与摘要材料 |
| 私域知识库 | `mragQuery` | 问题、知识库上下文 | 检索证据与回答 |
| 问数 | `table_rag`、`nl2sql` | 自然语言问题、表结构上下文 | SQL、结果、图表数据 |
| 代码分析 | `code_interpreter`、`auto_analysis` | 任务、文件、分析要求 | 代码、执行结果、报告文件 |
| 文档生成 | `document_generate`、`slides_generate` | Markdown、结构化 blocks、格式 | PDF / DOCX / HTML / PPTX 等文件 |
| 文档读取 | `pdf_reader`、`word_reader`、`image_ocr` | 私有文件 | 可进入证据链的文本或图片理解结果 |

Sources: [cute-tool/cute_tool/api/tool.py](cute-tool/cute_tool/api/tool.py), [Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/docgen/DocumentGenerateTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/docgen/DocumentGenerateTool.java)

## 一次复杂任务如何把能力串起来

下面的流程图表示“典型任务路径”，不是固定模板。阅读时把它理解为：有的任务只需要 Observe 与 Compose，有的任务会进入分析、人工确认或后台协作；能力是否出现，取决于任务本身。Sources: [README.md](README.md)

```mermaid
flowchart TD
    S1["1. 明确目标"] --> S2["2. Observe<br/>deepsearch / mragQuery / table_rag"]
    S2 --> S3["3. Evidence<br/>来源、去重、交叉核验"]
    S3 --> S4{"4. 是否需要人工确认?"}
    S4 -- "计划审批 / 用户追问" --> H["等待 approve / reject / 回答"]
    H --> S5
    S4 -- "继续执行" --> S5["5. Analyze<br/>data_analysis / code_interpreter / nl2sql"]
    S5 --> S6["6. Compose<br/>document_generate / slides_generate / GenUI"]
    S6 --> S7["7. Remember<br/>长期记忆 / Skill 沉淀"]
    S7 --> S8["8. 交付<br/>报告 / 画布 / 图表 / 文件"]
    S2 -. "复杂任务可拆分" .-> SA["同步或后台子 Agent"]
    SA -. "结果汇总" .-> S3
```

这里最值得初学者记住的是：**多 Agent 与 Human-in-the-loop 是过程控制能力**，不是另一个“搜索工具”。后台子 Agent 使用虚拟线程提交与结算，并受树深度和并发配额约束；计划审批会把运行置为等待输入，提交后再通知前端恢复。Sources: [Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java), [Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/planmode/PlanApprovalYieldService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/planmode/PlanApprovalYieldService.java), [README.md](README.md)

## 应用案例：全网研究

全网研究类案例的共同点是：先把分散在社区、视频平台、新闻源和社交平台的信息汇总，再做交叉核实、事实分档和报告交付。它们适合用来理解 Observe 与 Evidence，因为难点不是“找到一条信息”，而是把多源信息放进同一条可追溯证据链。Sources: [README.md](README.md), [README.md](README.md)

| 案例 | 用户目标 | 能力组合 | 仓库中的描述 |
| :--- | :--- | :--- | :--- |
| 社媒内容调研 | 拆解账号、分析爆款、复盘数据 | 平台采集 + 报告交付 | 账号拆解、爆款内容分析、数据复盘和评论区观察 |
| 热点舆论事件分析 | 还原事实与情绪 | 多信源交叉核实 + 时间线 + 事实分档 | 推特、YouTube、Reddit、BiliBili、小红书、微博等多方信源 |
| 竞品研究 | 做功能拆解与口碑比较 | 公域检索 + 多维对比 | 功能拆解、用户口碑采集和多维度竞品对比 |
| 自媒体平台内容聚合 | 规划出行路线、识别踩坑点 | 多平台攻略聚合 + HTML 产物 | 收集多个平台旅游攻略，整理路线和踩坑点 |

Sources: [README.md](README.md)

仓库中的截图可以作为“结果长什么样”的直观样例：社媒研究偏策略报告，舆情分析偏时间线与事实分档，旅游规划偏地图式 HTML 产物。Sources: [README.md](README.md), [README.md](README.md), [README.md](README.md)

![小红书自媒体策略研究报告预览](assets/readme/小红书调研.png)

![火海中的49秒舆情分析报告预览](assets/readme/火海49秒.png)

![厦门旅游规划预览](assets/readme/旅游规划.png)

Sources: [README.md](README.md)

## 应用案例：数据分析

数据分析类案例展示了 Cute 从“取数”到“解释”再到“交付”的链条：结构化数据可以经 Text2SQL 获取，复杂分析交给代码执行与分析 Agent，结果再通过图表、画布或报告文件交付。Sources: [README.md](README.md), [Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/DataAnalysisTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/DataAnalysisTool.java)

| 案例 | 用户目标 | 能力组合 | 仓库中的描述 |
| :--- | :--- | :--- | :--- |
| 结构化数据分析 | 从模型调用日志中取数并分析 | Text2SQL + CodeAct 数据分析 + Canvas | 智能取数、分析 Agent、画布展示 |
| 量化实证研究 | 观察长期趋势与区域差异 | 数据获取、清洗、统计检验、可视化 | 全球糖尿病患病率变化趋势 |
| 投研分析 | 做金融情报调研 | 财报解读 + 行业格局 + 多源综合 | 特斯拉投研报告 |
| 量化回测 | 验证策略与风险指标 | 建模、回测、参数敏感性、风险计算 | 双均线择时策略回测 |

Sources: [README.md](README.md)

这些案例的输出不只包含文字结论，还包含图表和文件。对初学者来说，可以据此判断：当问题里有“趋势”“对比”“回测”“统计检验”等词时，重点关注的不是普通搜索，而是 NL2SQL、代码执行和文档交付的组合。Sources: [README.md](README.md), [cute-tool/cute_tool/tool/nl2sql.py](cute-tool/cute_tool/tool/nl2sql.py)

![大模型调用数据分析图](assets/readme/大模型调用数据分析图.png)

![全球糖尿病患病率变化趋势图](assets/readme/全球糖尿病患病率的变化趋势.png)

![双均线择时策略回测预览](assets/readme/双均线择时策略的回测.png)

Sources: [README.md](README.md)

## 应用案例：设计、交互与过程控制

这类案例更适合理解“产物形态”和“控制方式”。GenUI 把结果变成交互界面，Human-in-the-loop 让计划审批和提问成为可恢复节点，DeepSearch、Agentic RAG 与 Text2SQL 则展示了同类问题在不同数据源上的表达方式。Sources: [README.md](README.md), [README.md](README.md)

| 展示项 | 你看到什么 | 背后的核心能力 |
| :--- | :--- | :--- |
| 设计与创意 | 艺术生成效果 | 图像生成与创意产物 |
| GenUI 交互式界面 | 可视化勾股定理、交互示例、画布 | 受控 UI 程序与 React 组件渲染 |
| Human In The Loop | 计划审批、向用户提问 | 等待审批、追问、恢复运行 |
| 深度研究 / Agentic RAG | 研究过程与知识库问答 | 分章检索、证据与私域知识 |
| Text2SQL 智能问数 | 饼图、折线图等查询可视化 | 自然语言问数与图表呈现 |

Sources: [README.md](README.md)

GenUI 和文档生成解决的是“最后一公里”：前者让用户可以点击、选择和探索，后者让结果可以转发、归档和复用。代码上，React 端负责渲染交互程序，Python 文档渲染器注册表负责把结构化内容映射为 PDF、DOCX、HTML、Markdown 或 PPTX。Sources: [ui/src/components/openui/OpenUiRender.tsx](ui/src/components/openui/OpenUiRender.tsx), [cute-tool/cute_tool/docgen/renderers/registry.py](cute-tool/cute_tool/docgen/renderers/registry.py)

![GenUI 画布](assets/readme/GenUi.png)

![Human in the Loop 计划审批](assets/readme/human_in_the_loop.png)

![Text2SQL 饼图](assets/readme/TextToSql饼图.png)

Sources: [README.md](README.md)

## 下一步：从哪里继续读

如果你刚开始接触仓库，建议沿着“先跑起来，再按案例追能力”的路径阅读；不要把本页当成部署手册，也不要先跳进源码细节。下面的链接按当前文档目录给出，方便在形成整体印象后继续深入。Sources: [README.md](README.md), [README.md](README.md)

| 你的下一步目标 | 推荐页面 |
| :--- | :--- |
| 回到项目整体定位 | [概览](./1-gai-lan.md) |
| 准备本地运行 | [快速开始](./2-kuai-su-kai-shi.md)、[本地开发环境一键启动](./4-ben-di-kai-fa-huan-jing-jian-qi-dong.md)、[Docker Compose 容器化部署](./5-docker-compose-rong-qi-hua-bu-shu.md) |
| 理解服务拆分 | [异构多服务架构总览](./6-yi-gou-duo-fu-wu-jia-gou-zong-lan.md) |
| 理解 Agent 如何执行工具 | [ReAct 循环与工具执行管线](./10-react-xun-huan-yu-gong-ju-zhi-xing-guan-xian.md)、[工具发现与 MCP 集成](./16-gong-ju-fa-xian-yu-mcp-ji-cheng.md) |
| 深入某个核心能力 | [DeepSearch 深度检索](./20-deepsearch-shen-du-jian-suo.md)、[多模态 RAG 与知识库](./21-duo-mo-tai-rag-yu-zhi-shi-ku.md)、[NL2SQL 与 Table RAG](./22-nl2sql-yu-table-rag.md)、[代码沙箱与 E2B 集成](./23-dai-ma-sha-xiang-yu-e2b-ji-cheng.md) |
| 深入交付和控制 | [文档生成与产物交付](./24-wen-dang-sheng-cheng-yu-chan-wu-jiao-fu.md)、[GenUI 画布与 3D 展示](./26-genui-hua-bu-yu-3d-zhan-shi.md)、[Human-in-the-loop 人机协作](./15-human-in-the-loop-ren-ji-xie-zuo.md) |
| 深入记忆与协作 | [长期记忆体系](./13-chang-qi-ji-yi-ti-xi.md)、[Skill Runtime 与程序性记忆](./17-skill-runtime-yu-cheng-xu-xing-ji-yi.md)、[多智能体协作与后台任务](./14-duo-zhi-neng-ti-xie-zuo-yu-hou-tai-ren-wu.md) |

第一次实践时，最好从仓库已有的一个案例类型出发：先判断它属于“全网研究”“数据分析”还是“设计交互”，再观察它调用了哪些能力、产出了哪些文件、哪些过程可以被复查。这样比从模块名开始阅读更容易建立稳定的心智模型。Sources: [README.md](README.md), [README.md](README.md)