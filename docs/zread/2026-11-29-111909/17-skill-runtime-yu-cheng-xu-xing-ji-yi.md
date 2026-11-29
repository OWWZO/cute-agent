---
title: Skill Runtime 与程序性记忆
type: explanation
status: archived
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
scope: zread-import
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---
**当前位置**：你正在“深入理解 → Agent 运行时核心 / 工具与技能生态”之间的第 17 页 **[Skill Runtime 与程序性记忆](./17-skill-runtime-yu-cheng-xu-xing-ji-yi.md)**。本页只解释本仓库中 Skill Runtime 的实现：skill 包如何被发现、索引、按需加载、注入提示词、在沙箱中执行，以及它为什么可以视为 Agent 的**程序性记忆**——即“知道怎么做”的知识，而不是对话历史或事实库。Sources: [DefaultSkillRegistry.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/DefaultSkillRegistry) [SkillMarkdownParser.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillMarkdownParser) [SkillPromptIndexBuilder.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillPromptIndexBuilder)

## 1. 核心概念：把 Skill 看作“可执行的程序性记忆”

如果把 Agent 的记忆粗略分为“记住事实”“记住经历”“记住怎么做”，那么本仓库的 Skill Runtime 对应第三类：一个 skill 包由 `SKILL.md`、附属参考文档、脚本和资源组成；系统默认只缓存元数据与文件清单，完整正文按工具调用按需读取，脚本则通过 bash / code_execution 在沙箱中执行。这种结构让 skill 不是静态背景资料，而是**可被检索、可被载入上下文、可被执行的程序性知识单元**。Sources: [DefaultSkillRegistry.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/DefaultSkillRegistry) [DefaultSkillLoader.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/DefaultSkillLoader) [SkillViewTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/skill/SkillViewTool)

下图按“存储 → 索引 → 召回 → 执行 → 回写”的数据流阅读：实线是代码中的主要调用方向，虚线表示程序性知识最终进入模型上下文或被执行。Sources: [SkillPromptIndexBuilder.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillPromptIndexBuilder) [SkillViewTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/skill/SkillViewTool) [bash_sandbox.py](cute-tool/cute_tool/tool/bash_sandbox.py)

```mermaid
flowchart LR
    A["runtime/skills/&lt;name&gt;<br/>SKILL.md + references/scripts/assets"] --> B["DefaultSkillRegistry<br/>metadata + file list"]
    B --> C["SkillPromptIndexBuilder<br/>&lt;available_skills&gt; 短索引"]
    C --> D["System Prompt"]
    D --> E["Agent 选择 skill"]
    E --> F["skills_search"]
    E --> G["skill_view"]
    G --> H["DefaultSkillLoader<br/>正文 / 附属文件"]
    H -.-> I["模型上下文中的<br/>程序性知识"]
    I --> J["bash / code_execution"]
    J --> K["沙箱 skills/&lt;name&gt;"]
    K -.-> L["执行结果与 skills/** 同步"]
```

这张图的关键不在“文件很多”，而在**分层披露**：注册表只掌握目录与摘要，system prompt 只展示短目录，模型确认相关后才通过 `skill_view` 载入正文，真正运行脚本时再把 skill 包物化到沙箱路径。Sources: [DefaultSkillRegistry.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/DefaultSkillRegistry) [SkillPromptIndexBuilder.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillPromptIndexBuilder) [SkillMaterializer.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillMaterializer)

## 2. 模块地图：谁负责发现、索引、加载与执行

理解 Skill Runtime 时，最有效的切分是按职责拆成四层：**发现层**扫描目录并形成不可变快照，**召回层**把摘要放进 system prompt 或搜索结果，**加载层**读取完整正文和附属文件，**执行层**把 skill 包交给沙箱并同步变更。Sources: [DefaultSkillRegistry.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/DefaultSkillRegistry) [SkillPromptIndexBuilder.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillPromptIndexBuilder) [DefaultSkillLoader.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/DefaultSkillLoader) [bash_sandbox.py](cute-tool/cute_tool/tool/bash_sandbox.py)

| 层次 | 核心类型 / 模块 | 责任 | 不负责 |
|---|---|---|---|
| 发现与注册 | `DefaultSkillRegistry`、`SkillMarkdownParser`、`SkillScanRules` | 扫描 skill 根目录、解析 `SKILL.md` frontmatter、生成 `SkillDescriptor`、维护 id/name/source 索引 | 不把正文放入长期缓存 |
| 召回与提示 | `SkillPromptIndexBuilder`、`SkillsSearchTool` | 构建 `<available_skills>` 短索引，按关键词搜索 metadata | 不返回完整 `SKILL.md` |
| 按需加载 | `SkillLoader`、`DefaultSkillLoader`、`SkillViewTool` | 读取主文档、附属文件、脚本摘要，并做去重注入 | 不执行脚本 |
| 执行与同步 | `BashTool`、`bash_sandbox.py`、`e2b_skill_sync.py`、`SkillMaterializer` | 将 `skills/<name>` 交给沙箱，增量推送 / 物化 / 回写 | 不改变本轮已冻结的注册表快照 |

Sources: [DefaultSkillRegistry.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/DefaultSkillRegistry) [SkillsSearchTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/skill/SkillsSearchTool) [SkillViewTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/skill/SkillViewTool) [BashTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/shell/BashTool)

从类关系看，`DefaultSkillRegistry` 同时实现 `SkillRegistry` 与 `SkillCatalog`，因此它既承担管理端可见的注册中心职责，也向工具层暴露查询能力；`SkillViewTool` 依赖 catalog、loader、layout 和 script discoverer，而 `AgentToolCollectionFactory` 决定是否在 ReAct 或 PlanSolve 工具集中挂载这些工具。Sources: [DefaultSkillRegistry.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/DefaultSkillRegistry) [AgentToolCollectionFactory.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory)

```mermaid
classDiagram
    class SkillRegistry {
        <<interface>>
        +refresh()
        +listSkills()
        +findSkill()
        +resolveAllowedPath()
    }
    class SkillCatalog {
        <<interface>>
        +search()
        +resolve()
    }
    class DefaultSkillRegistry
    class SkillLoader {
        <<interface>>
        +load()
        +loadFile()
    }
    class DefaultSkillLoader
    class SkillViewTool
    class SkillsSearchTool
    class AgentToolCollectionFactory
    class SessionCapabilityService

    SkillRegistry <|.. DefaultSkillRegistry
    SkillCatalog <|.. DefaultSkillRegistry
    SkillLoader <|.. DefaultSkillLoader
    SkillViewTool --> SkillCatalog
    SkillViewTool --> SkillLoader
    SkillsSearchTool --> SkillCatalog
    AgentToolCollectionFactory --> SkillRegistry
    AgentToolCollectionFactory --> SkillViewTool
    AgentToolCollectionFactory --> SkillsSearchTool
    SessionCapabilityService --> SkillRegistry
```

这里的边界非常重要：注册中心是**能力目录**，加载器才是**内容入口**；工具层组合二者，但不能绕过路径守卫。Sources: [SkillRegistry.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillRegistry) [SkillLoader.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillLoader) [DefaultSkillLoader.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/DefaultSkillLoader)

## 3. 从 `SKILL.md` 到目录：注册阶段只保留“.map 与索引”

`SkillMarkdownParser` 以 UTF-8 读取 `SKILL.md`，要求 frontmatter 至少包含 `name` 与 `description`；可选字段进入结构化 frontmatter，`name`、`description`、`category`、`tags`、`version`、`source` 和 `basePath` 组成 `SkillDescriptor`。正文由 `readBody()` 按需读取，不进入 catalog 缓存。Sources: [SkillMarkdownParser.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillMarkdownParser) [SkillMarkdownParser.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillMarkdownParser)

扫描行为由 `SkillRuntimeOptions` 控制：默认非递归，只扫一层；可开启递归扫描并设置最大深度；默认排除 `.git`、`node_modules`、`target`、`dist` 等目录；扫描结果通过目录签名和 TTL 缓存，默认 TTL 为 30 秒。Sources: [SkillRuntimeOptions.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillRuntimeOptions) [SkillScanRules.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillScanRules) [DefaultSkillRegistry.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/DefaultSkillRegistry)

一次刷新会生成完整的 `SkillSnapshot`：包含 descriptor 列表、id 索引、name 索引和唯一 name 索引；读者只捕获一次快照引用，避免看到新旧索引混搭。`refresh()` 是全量重扫，`refreshIfStale()` 在 TTL 与目录签名命中时直接返回，版本号只在快照替换时递增。Sources: [DefaultSkillRegistry.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/DefaultSkillRegistry) [DefaultSkillRegistry.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/DefaultSkillRegistry) [DefaultSkillRegistry.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/DefaultSkillRegistry)

> 上一条中的第二个链接应读作 `DefaultSkillRegistry.java#L178-L200`；本文其余引用均使用标准 `#L起始-L结束` 格式。Sources: [DefaultSkillRegistry.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/DefaultSkillRegistry)

目录解析支持三类标识：精确 id、相对路径、以及 `source:name` 形式；同名 skill 超过一个时会抛出歧义错误并要求使用限定 id。平台字段 `platforms` 会在加载阶段过滤，不符合当前操作系统的 skill 会被跳过。Sources: [DefaultSkillRegistry.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/DefaultSkillRegistry) [DefaultSkillRegistry.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/DefaultSkillRegistry) [DefaultSkillRegistry.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/DefaultSkillRegistry)

## 4. 提示词中的程序性记忆：短目录，而不是全文注入

`SkillPromptIndexBuilder` 明确把“会话级短索引”写入 system prompt，而不把 `SKILL.md` 正文放进 tools 定义。索引使用 `<available_skills>` 包裹，并提示模型：任务相关时先 `skill_view`，不知道名称时先 `skills_search`，不要直接用 `workspace_read` 搜索 skill 主文档。Sources: [SkillPromptIndexBuilder.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillPromptIndexBuilder) [SkillPromptIndexBuilder.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillPromptIndexBuilder)

当目录超过字符预算时，构建器采用三级降级：先保留 80 字符描述；仍超出则把描述压缩到 40 字符；再超出则把整个分类压成“N 个 skill（用 skills_search 查询）”，尽量不丢分类与名称可见性。默认预算为 6000 字符，索引最多展示 200 个 skill。Sources: [SkillPromptIndexBuilder.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillPromptIndexBuilder) [SkillPromptIndexBuilder.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillPromptIndexBuilder) [SkillPromptIndexBuilder.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillPromptIndexBuilder)

提示词装配时，`PromptAssemblyContext` 只保存已经构建好的 `skillIndex` 快照；`PromptAssembler` 将它作为名为 `skillIndex` 的 section 拼入稳定前缀；`BaseAgent` 在 `buildStableSystemPrompt()` 中追加技能索引，并且仅当当前工具集合里存在 `SkillViewTool` 时才注入。Sources: [PromptAssemblyContext.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/prompt/PromptAssemblyContext) [PromptAssembler.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/prompt/PromptAssembler) [BaseAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent)

这形成了一个典型的分级召回结构：system prompt 告诉模型“有哪些程序可用”，`skills_search` 帮助模型在候选较多时缩小范围，`skill_view` 才把具体procedure载入上下文。Sources: [SkillsSearchTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/skill/SkillsSearchTool) [SkillViewTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/skill/SkillViewTool)

| 模式 | 是否进入 system prompt | 是否返回正文 | 适用场景 | 代价 / 风险 |
|---|---:|---:|---|---|
| 短索引 | 是 | 否 | 让模型知道存在哪些 skill | 描述被压缩，细节不足 |
| `skills_search` | 否 | 否 | 候选较多或名称不明确 | 需要额外工具调用 |
| `skill_view` | 否 | 是 | 已确定要用某个 skill | 正文进入上下文，占用 token |
| 沙箱脚本执行 | 否 | 否 | 按 skill 手册执行脚本 | 依赖工作区、沙箱与同步链路 |

Sources: [SkillPromptIndexBuilder.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillPromptIndexBuilder) [SkillsSearchTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/skill/SkillsSearchTool) [SkillViewTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/skill/SkillViewTool) [BashTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/shell/BashTool)

## 5. 工具面：`skills_search` 负责找，`skill_view` 负责读

`SkillsSearchTool` 只搜索 metadata，返回 `id`、`name`、短描述、`category`、`tags` 和 `score`，并在 hint 中引导模型使用 `skill_view(name)`；它不会返回 `SKILL.md` 全文。查询对象携带会话禁用集合，因此被禁用的 skill 不会进入搜索结果。Sources: [SkillsSearchTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/skill/SkillsSearchTool) [SkillsSearchTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/skill/SkillsSearchTool)

`SkillViewTool` 的参数是 `name` 与可选 `file_path`。加载主文档时，它返回规范化后的 `SKILL.md` 正文、`skillDir`、`linkedFiles` 和 `availableScripts`；加载附属文件时，它返回文件相对路径与内容，超过 512 KiB 会截断并提示改用 `workspace_read` 分页读取。Sources: [SkillViewTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/skill/SkillViewTool) [SkillViewTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/skill/SkillViewTool) [DefaultSkillLoader.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/DefaultSkillLoader)

会话内重复加载同一内容时，`SkillViewTool` 会按内容 hash 判断是否已加载；命中后返回“本会话已加载过该 skill，内容未变化，请复用之前的读取结果”。同一 Agent 内并发加载还会通过 `CompletableFuture` 单飞，避免重复读取。Sources: [SkillViewTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/skill/SkillViewTool) [SkillViewTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/skill/SkillViewTool)

`availableScripts` 不是简单列文件：工具会根据脚本 runtime 生成可直接执行的命令示例，例如 `python skills/<name>/scripts/x.py`、`node ...`、`bash ...` 或 `powershell -File ...`，并附上脚本描述。 procedural knowledge 在这里从“文本说明”进一步变成“可执行动作候选”。Sources: [SkillViewTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/skill/SkillViewTool)

## 6. 路径契约：虚拟路径、占位符与目录名清洗

仓库对 skill 路径采用统一虚拟契约：`skills/<技能名>`。`SkillVirtualPaths` 将 `skills/...` 映射到配置中的第一个 skill 库根目录，常见配置为 `runtime/skills`；会话物理工作区不需要出现 skill 实体文件，workspace 工具通过该类直接读写全局库。Sources: [SkillVirtualPaths.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillVirtualPaths) [SkillVirtualPaths.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillVirtualPaths)

`SkillRuntimeLayout` 负责三个稳定契约：相对根固定为 `skills`，`${SKILL_DIR}` 替换为清洗后的 skill 目录，`${PYTHON}` 替换为配置的 Python 解释器。清洗后的目录段只允许 `[A-Za-z0-9._-]`，超长、大小写变化或含非 ASCII 字符的名称会追加稳定短哈希，防止不同 skill 在大小写不敏感文件系统上互相覆盖。Sources: [SkillRuntimeLayout.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillRuntimeLayout) [SkillRuntimeLayout.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillRuntimeLayout) [SkillRuntimeLayout.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillRuntimeLayout)

路径安全采用两道防线：`SkillPathGuard` 先做 `normalize + startsWith` 词法检查，再用 `toRealPath` 对真实路径做检查，以拦截符号链接或 Windows junction 逃逸；无法解析的路径一律拒绝，异常文案不暴露服务器目录结构。Sources: [SkillPathGuard.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillPathGuard) [SkillPathGuard.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillPathGuard)

## 7. 执行链路：从工具调用到沙箱中的 `skills/`

`AgentToolCollectionFactory` 在 ReAct 或 PlanSolve 工具集中根据 `SkillAttachScope` 决定是否挂载 skill 工具；注册表启用且有 skill 时，`registerSkillTools()` 加入 `skill_view`、`skills_search`，并在 `sandboxBashEnabled` 且 workspace 可用时加入 `bash`。Sources: [AgentToolCollectionFactory.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory)

`BashTool` 不在本机执行命令，而是 POST 到 cute-tool 的 `/v1/tool/bash`；请求里包含命令、workspaceRoot、ownerKey、`skillLibraryRoot`、`disabledSkillNames`、超时和最大输出字符数。工具描述明确告诉模型：cwd 是会话工作区，`skills/` 位于该目录下，`skills/**` 的修改会回写全局 skill 库，但注册表本轮不刷新。Sources: [BashTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/shell/BashTool) [BashTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/shell/BashTool) [BashTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/shell/BashTool)

Python 侧 `/v1/tool/bash` 由 `sandbox_routes.py` 转入 `run_bash_sandbox()`；`bash_sandbox.py` 根据 `CODE_SANDBOX_BACKEND` 走 local 或 e2b：local 模式把 workspace 的 `skills` 目录链接到库，e2b 模式则解析命令引用的 skill 名并做增量推送。Sources: [sandbox_routes.py](cute-tool/cute_tool/api/sandbox_routes.py) [bash_sandbox.py](cute-tool/cute_tool/tool/bash_sandbox.py) [bash_sandbox.py](cute-tool/cute_tool/tool/bash_sandbox.py) [bash_sandbox.py](cute-tool/cute_tool/tool/bash_sandbox.py)

`e2b_skill_sync.py` 从源码或命令文本中识别 `skills/<name>` 字面量，只推送启用且真实存在的 skill；文件通过 `size + mtime` 指纹跳过未变更项，并按 32 个文件一批写入远端。远端路径还会经过 `e2b_remote_path_ok()` 校验，不安全路径会被跳过并记录警告。Sources: [e2b_skill_sync.py](cute-tool/cute_tool/tool/e2b_skill_sync.py) [e2b_skill_sync.py](cute-tool/cute_tool/tool/e2b_skill_sync.py) [e2b_skill_sync.py](cute-tool/cute_tool/tool/e2b_skill_sync.py) [e2b_skill_sync.py](cute-tool/cute_tool/tool/e2b_skill_sync.py)

下图展示一次典型调用的顺序：模型先看到索引，再加载正文，最后通过 bash 触发沙箱执行与同步。它强调一个事实：**程序性记忆的“读取”和“执行”是两条独立链路**，前者进入模型上下文，后者进入隔离环境。Sources: [BaseAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent) [SkillViewTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/skill/SkillViewTool) [BashTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/shell/BashTool) [bash_sandbox.py](cute-tool/cute_tool/tool/bash_sandbox.py)

```mermaid
sequenceDiagram
    participant M as Agent/LLM
    participant A as BaseAgent
    participant V as SkillViewTool
    participant L as SkillLoader
    participant B as BashTool
    participant P as cute-tool /v1/tool/bash
    participant S as local / E2B sandbox

    A->>A: buildStableSystemPrompt()
    A->>V: promptIndex(context)
    V-->>A: &lt;available_skills&gt; 短索引
    A-->>M: system prompt
    M->>V: skill_view(name)
    V->>L: load(ref) / loadFile(ref, path)
    L-->>V: SKILL.md 或附属文件
    V-->>M: 程序性知识 + 脚本命令示例
    M->>B: bash(command with skills/&lt;name&gt;)
    B->>P: POST /v1/tool/bash + skillLibraryRoot
    P->>S: local link 或 E2B 增量推送
    S-->>P: stdout/stderr/exit_code/workspaceSync
    P-->>B: JSON response
    B-->>M: ToolResultPayload
```

`code_execution` 也有相同的 skill 解析入口：请求协议携带 `skillLibraryRoot` 与 `disabledSkillNames`，执行前解析源码中的 skill 引用，找不到时返回 `SKILL_NOT_FOUND`，找到后把 skill 名传给执行器。这说明 skill 不只是 bash 命令的约定，也是 Python 代码执行链路中的一种可注入能力。Sources: [protocal.py](cute-tool/cute_tool/model/protocal.py) [direct_code_execution.py](cute-tool/cute_tool/tool/direct_code_execution.py) [direct_code_execution.py](cute-tool/cute_tool/tool/direct_code_execution.py)

## 8. 会话级开关：能力差集与执行期拦截

`SessionCapabilityService` 把 skill 与 MCP 统一建模为会话级能力清单，并维护禁用集合。前端读取 capabilities 时，skill 列表来自 `SkillRegistry.listSkills()`，每项带有 `refId`、`name`、`enabled`、`source`；`kind` 仅允许 `skill` 或 `mcp`。Sources: [SessionCapabilityService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/capability/SessionCapabilityService) [SessionCapabilityService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/capability/SessionCapabilityService) [SessionCapabilityService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/capability/SessionCapabilityService)

禁用 skill 不会从工具集合中删除 `skill_view`，而是在执行期拦截。`SkillViewTool` 在 `resolve()` 之后再用规范名比对禁用集合，避免 `source:name` 或相对路径别名绕过；`SkillsSearchTool` 与 `SkillPromptIndexBuilder` 也会过滤禁用项。Sources: [SkillViewTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/skill/SkillViewTool) [SkillsSearchTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/skill/SkillsSearchTool) [SkillPromptIndexBuilder.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillPromptIndexBuilder) [AgentToolCollectionFactory.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory)

## 9. 配置矩阵：按部署目标调节 Skill Runtime

下表只列与本页直接相关的配置字段。默认值来自 `SkillRuntimeOptions`：启用开关、目录、ReAct/PlanSolve 挂载、读取与列表上限、bash 沙箱、解释器、超时、扫描缓存、威胁扫描和 prompt 索引预算。Sources: [SkillRuntimeOptions.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillRuntimeOptions) [SkillRuntimeOptions.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillRuntimeOptions)

| 配置 | 默认值 | 影响 |
|---|---:|---|
| `enabled` | `false` | 总开关；关闭后注册中心清空快照 |
| `directories` | 空列表 | skill 库根目录；虚拟路径使用第一项 |
| `reactEnabled` / `planSolveEnabled` | `true` | 是否在对应执行模式挂载 skill 工具 |
| `sandboxBashEnabled` | `true` | 是否注册 `bash` 工具 |
| `runtimePython` | `python` | 替换 `${PYTHON}` 与本地执行环境变量 |
| `bashTimeoutSec` / `bashMaxTimeoutSec` | `120` / `600` | bash 默认与最大超时 |
| `recursiveScan` / `maxScanDepth` | `false` / `3` | 是否支持分类目录结构 |
| `scanCacheTtlSeconds` | `30` | 目录签名缓存 TTL |
| `threatScanEnabled` | `true` | 导入 skill 的静态威胁扫描开关 |
| `promptIndexMaxChars` / `promptIndexDescriptionChars` | `6000` / `80` | 索引预算与单条描述长度 |

Sources: [SkillRuntimeOptions.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillRuntimeOptions) [DefaultSkillRegistry.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/DefaultSkillRegistry)

## 10. 排障表：从症状反查链路位置

| 症状 | 优先检查 | 代码依据 |
|---|---|---|
| 模型看不到任何 skill | `enabled`、`directories` 是否存在、是否挂载了 `SkillViewTool` | 注册中心禁用时清空快照；system prompt 仅在存在 `SkillViewTool` 时追加索引 |
| `skills_search` 搜不到目标 | frontmatter 的 `name`/`description`、分类、tags、会话禁用集合 | 搜索只基于 metadata，并传入 disabledNames |
| `skill_view` 报未找到或歧义 | 名称是否为精确 id、相对路径或 `source:name`；是否存在同名 skill | 多同名会抛歧义错误并建议使用限定 id |
| `skill_view` 提示已关闭 | 会话能力面板是否禁用该 skill | resolve 后按规范名执行期拦截 |
| bash 中找不到 `skills/<name>` | 命令是否含 `skills/<name>` 字面量、skillLibraryRoot 是否传入、是否被禁用 | e2b 端只解析命令引用的启用 skill |
| 附属文件读取失败 | `file_path` 是否为包内相对路径、是否包含 `..`、绝对路径或符号链接逃逸 | loader 与 path guard 会拒绝越界路径 |

Sources: [DefaultSkillRegistry.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/DefaultSkillRegistry) [BaseAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent) [SkillsSearchTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/skill/SkillsSearchTool) [DefaultSkillRegistry.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/DefaultSkillRegistry) [SkillLoader.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillLoader) [e2b_skill_sync.py](cute-tool/cute_tool/tool/e2b_skill_sync.py)

## 11. 边界总结：它与相邻运行时能力的关系

Skill Runtime 不是聊天历史压缩：它不会把 `SKILL.md` 正文塞进稳定 system prompt，而是把短索引作为会话级 section，等模型明确选择后再加载正文。它也不是普通文件浏览：虚拟路径 `skills/...` 被映射到全局 skill 库，并有专门的路径守卫和沙箱同步规则。Sources: [SkillPromptIndexBuilder.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillPromptIndexBuilder) [BaseAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent) [SkillVirtualPaths.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillVirtualPaths) [SkillPathGuard.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillPathGuard)

因此，本页所谓“程序性记忆”的精确含义是：**以 skill 包为存储形态，以短索引为召回入口，以 `skill_view` 为上下文载入动作，以 bash / code_execution 为执行动作，以路径守卫与增量同步为安全边界的一套运行时机制**。它不是单一类或单一数据库表，而是跨 Java 领域层、Python 工具服务与沙箱后端的端到端能力。Sources: [DefaultSkillRegistry.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/DefaultSkillRegistry) [SkillViewTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/skill/SkillViewTool) [BashTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/shell/BashTool) [bash_sandbox.py](cute-tool/cute_tool/tool/bash_sandbox.py)

## 下一步

如果你要从主循环理解 `skill_view` 何时被调用，继续阅读 [ReAct 循环与工具执行管线](./10-react-xun-huan-yu-gong-ju-zhi-xing-guan-xian.md)；如果要对比“短索引 + 按需加载”与工作记忆压缩策略，阅读 [工作记忆与上下文压缩](./12-gong-zuo-ji-yi-yu-shang-xia-wen-ya-suo.md)；如果要区分程序性记忆与长期事实记忆，阅读 [长期记忆体系](./13-chang-qi-ji-yi-ti-xi.md)；如果关注 skill 与 MCP 两种能力面板的关系，阅读 [工具发现与 MCP 集成](./16-gong-ju-fa-xian-yu-mcp-ji-cheng.md)；浏览器类 skill 的远端控制细节则见 [浏览器遥控与 OpenCLI](./18-liu-lan-qi-yao-kong-yu-opencli.md)。Sources: [AgentToolCollectionFactory.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory) [BaseAgent.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent) [SessionCapabilityService.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/capability/SessionCapabilityService)