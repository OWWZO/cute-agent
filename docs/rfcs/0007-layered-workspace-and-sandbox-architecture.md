---
title: Cute-agent 分层工作区、算力池与版本化执行架构
type: decision
status: proposed
owner: wwz
created: 2026-12-23
last_reviewed: 2026-12-23
verified_commit: b8c1cc1cd
scope: Agent Runtime、Python Workspace Service、沙箱调度、本地与共享存储、任务执行模式
supersedes:
superseded_by:
---

# Cute-agent 分层工作区、算力池与版本化执行架构

- ADR 编号：`0007`
- 决策状态：`proposed`。本文记录 2026-12-23 进一步讨论的分层方案，不改变当前 Java 工具、Python 文件服务、E2B 配置或生产部署。
- 关联计划为 [平台目标架构](0005-agent-platform-target-architecture.md) 的第 2、3 阶段，以及本文第 12 节的验证与落地路线。
- 复审日期：2027-01-23（暂定），在共享工作区双机试验或快照模式原型完成后提前复审。
- 前置方案：[共享工作区](0006-shared-sandbox-workspace.md) 讨论文件服务与沙箱挂载同一份持久目录，是本文的基线。本文进一步把临时本地盘、工作区服务、版本提交和算力调度纳入目标设计。

## 1. 背景与结论

共享云盘能够消除应用层双向文件镜像，是合理的方向。但“所有文件都放在网络文件系统上”并不是最终形态：

- 沙箱内的 `.venv`、`node_modules`、构建缓存、编译产物、临时文件和 Git 操作会产生大量小文件 I/O。网络文件系统在这些负载上可能比本地 SSD 慢，而且文件锁、元数据缓存、断线恢复都需要单独验证。
- 多个子 Agent 并行执行时，即使共享同一目录，也仍然需要明确的写入协调，否则会互相覆盖。
- 文件写入共享目录不等于前端列表已经刷新，也不等于已经形成可长期取回的交付版本。
- 需要把“在哪里计算”“工作文件在哪里”“正式成果在哪里”分开管理。

建议的最终方向是：

> **统一 Workspace Service + 持久化存储 + 沙箱本地高速计算 + 按需共享与版本发布 + 独立算力调度。**

共享工作区继续作为低复杂度的首选执行方式。当任务出现大文件、大量小文件、长时计算、多 Agent 独立实验或跨地域执行时，再按工作区选择版本快照和本地计算模式。不同任务可以使用不同的存储执行模式，但工作区和成果对用户、Java API、前端保持统一语义。

## 证据基线

- 代码基线 `b8c1cc1cd`，核对日期 2026-12-23。
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceWriteTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceReadTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceEditTool.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/file/WorkspaceProviderRegistry.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/adapter/port/CuteToolFileArtifactAdapter.java`
  - `cute-tool/cute_tool/tool/user_sandbox_manager.py`
  - `cute-tool/cute_tool/tool/e2b_sandbox_backend.py`
  - `cute-tool/cute_tool/db/file_table.py`
  - `docker-compose.yml`
- 关键数据表 / 事件字段：`ai_agent_artifact`、`FileInfo`、`e2b_user_sandbox`、`e2b_session_context`、`request_id`、`storage_key`、`file_hash`。本文中的 `workspaceId`、文件版本、快照和调度字段属于目标设计，当前尚未落地。
- 保护测试：`Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/workspace/LocalFsWorkspaceProviderWatchTest.java`、`cute-tool/tests/test_workspace_mirror.py`、`cute-tool/tests/test_e2b_sandbox_backend.py`、`cute-tool/tests/test_user_sandbox_manager.py`。这些测试保护现有链路，不能证明本文新架构的性能、隔离或故障恢复保证。
- 已知漂移与现有契约见 [工作区与成果](../architecture/workspace-and-artifacts.md)、[文件发布契约](../reference/file-service-artifact-publishing-contract.md)、[E2B 生命周期](../reference/e2b-user-sandbox-lifecycle-contract.md)。

## 2. 目标全景

```mermaid
flowchart TB
    User["Web / 桌面端 / 手机 / IM"] --> Control["Java 业务控制中心<br/>用户、会话、项目、任务、权限、费用、验收、账本"]
    Control --> Runtime["Java Agent Runtime<br/>Agent Loop、上下文、多智能体、工具调度、自动修复"]
    Runtime --> Workspace["Python Workspace Service<br/>工作区、上传下载、预览、版本、检索、发布"]
    Runtime --> SandboxManager["Sandbox Manager<br/>算力调度、配额、健康检查、休眠与恢复"]
    Control --> MySQL[("MySQL<br/>业务事实、元数据、执行账本")]
    Runtime --> MySQL
    SandboxManager --> SandboxA["Sandbox A<br/>本地 SSD + 工作区视图"]
    SandboxManager --> SandboxB["Sandbox B<br/>本地 SSD + 工作区视图"]
    SandboxManager --> SandboxC["Sandbox C<br/>GPU / 高内存"]
    Workspace --> Shared[("共享文件系统 NAS<br/>活动工作区")]
    SandboxA --> Shared
    SandboxB --> Shared
    SandboxC --> Shared
    Workspace --> Object[("对象存储 S3 / OSS<br/>正式成果、版本、备份")]
    Control --> Redis[("Redis<br/>缓存、限流、临时协调")]
```

逻辑职责可以分开部署，初期不必为每个方框建立独立服务器。生产上，MySQL 仍是核心业务事实来源；共享文件和对象存储保存文件内容；Redis 用于可重建的缓存和临时协调，不能成为不可恢复的业务事实唯一来源。

## 3. 五个核心角色

| 角色 | 主要职责 | 不承担的职责 |
|---|---|---|
| Java 业务控制中心 | 用户、组织、项目、会话、任务、权限、模型管理、配额、执行账本、验收、通知 | 不直接运行不受信任的命令，不把工作区字节作为唯一事实来源 |
| Java Agent Runtime | 推理循环、计划、上下文、多智能体、工具调度、模型调用、自动修复 | 不关心具体算力服务器和底层存储供应商 |
| Python Workspace Service | 工作区生命周期、文件上传下载、预览、文档转换、全文检索、缩略图、版本、校验、发布和归档 | 不承担 Agent 思考和工具决策 |
| Sandbox Manager | 算力节点和沙箱调度、CPU/GPU 分配、资源和时长限制、健康检查、休眠与恢复 | 不决定用户任务目标，不直接修改业务账本 |
| Sandbox Worker | 在隔离沙箱内执行 `Read`、`Write`、`Edit`、`Glob`、`Grep`、`Bash`、Python 和文档处理 | 不持有宿主机管理凭证，不越过工作区授权范围 |

Java Runtime 与 Workspace Service 通过明确的执行协议连接。算力节点接收的是工作区 ID、相对路径、工具参数、任务和执行尝试 ID、操作 ID、执行权版本、预期文件版本、超时和取消信息；不能把宿主机路径、数据库密码或对象存储管理密钥交给模型或用户脚本。

## 4. 存储分层

### 4.1 为什么不能把全部工作文件都放在 NAS

网络共享存储适合共享活动和成果文件，但以下操作通常应留在沙箱本地磁盘：

- `pip`、`uv`、`npm` 等依赖安装及虚拟环境；
- `.git`、构建目录、编译缓存；
- 临时数据库、临时 CSV/JSON、视频分片、图像中间结果；
- 大规模 Glob、Grep、目录遍历和反复读写的临时文件；
- 大型数据分析的中间计算；
- 任务结束后不需要长期保留的缓存。

这并不等于共享存储不能使用，而是应按文件价值和访问方式分层。E2B 等托管环境的官方文档也提示网络卷的小文件和锁操作存在限制，具体限制与版本相关，部署前需实测；当前项目尚未验证任何云盘或沙箱供应商的跨机共享能力。

### 4.2 推荐的沙箱目录

```text
Sandbox
├── /workspace/                  需要持久化和共享的工作区
│   ├── inputs/                  用户上传的原始输入
│   ├── documents/               长期维护的文档
│   ├── scripts/                 需要保留的脚本
│   ├── outputs/                 用户可见的交付成果
│   └── shared/                  多 Agent 共享资料
├── /scratch/                    算力节点本地 SSD，可丢弃
│   ├── temp/                    临时文件
│   ├── build/                   构建产物
│   ├── processing/              中间计算
│   └── cache/                   可重建缓存
├── /opt/                        预装或模板运行环境
└── /home/agent/                 运行时环境、虚拟环境、用户缓存
```

只有 `/workspace` 需要进入共享或版本发布路径。`/scratch`、虚拟环境和缓存不需要被 Python 文件服务扫描，也不应该进入正式成果版本。

| 文件类型 | 推荐位置 |
|---|---|
| 用户上传文件、Agent 生成的脚本、Excel、Word、PDF、报告 | 持久工作区或输入快照 |
| 需要跨会话继续修改的项目源码 | 持久工作区或版本快照 |
| `.venv`、`node_modules`、编译缓存、临时视频分片 | 沙箱本地 SSD |
| 大规模计算中间文件 | 本地 SSD，必要时按需读取共享输入 |
| 正式交付成果的历史版本 | 对象存储 |
| 工作区归属、权限、版本、任务关联 | MySQL 元数据及 Workspace Service 索引 |

## 5. Python Workspace Service 的职责

“Python 文件服务”可以扩展为统一的工作空间服务，向所有调用方提供稳定的工作区与文件协议。

```text
Workspace Service
├── 工作区管理：创建工作区、挂载准备、空间配额、快照
├── 文件管理：上传、下载、路径解析、权限范围校验
├── 内容处理：预览、格式转换、缩略图、文档解析、全文检索
├── 版本管理：固定版本、内容哈希、历史恢复、差异比较
├── 发布管理：成果登记、归档、保留期限、清理
└── 数据面协调：为对象存储生成短期授权访问地址
```

### 5.1 稳定文件身份

文件在前端、Agent 工具、历史会话和任务账本中使用稳定身份，路径可以变化，存储地址不能成为业务身份：

```json
{
  "fileId": "file_10086",
  "workspaceId": "ws_001",
  "path": "reports/竞品分析.xlsx",
  "version": 7,
  "contentHash": "sha256:...",
  "size": 284610,
  "status": "READY"
}
```

文件卡片、任务复盘和历史会话通过 `fileId` 与版本查找内容。未来从本地磁盘迁移到 NAS、从 NAS 归档到对象存储时，不需要改写业务记录和前端入口。永久身份、版本和权限由 Java 与企业级元数据管理，内容服务负责校验和取回。

### 5.2 原始上传、工作区与正式成果

建议将三个阶段分开：

1. **上传区**：用户上传原始文件，先写入独立的输入对象，确认完整后再提供给工作区，避免上传中断留下半个文件。
2. **活动工作区**：Agent 和用户在工作区中编辑、生成、整理。这里允许临时文件、重写和频繁变化。
3. **正式成果**：验收通过的成果固定为不可变版本，写入对象存储并保留归属、哈希、任务、来源和版本。后续修改产生新版本，不能覆盖旧交付。

## 6. 沙箱本地计算与版本化提交

共享挂载适合普通文件生成、单写入者的 Office 修改和需要实时观察工作区的任务；对于大型项目、长时计算、多 Agent 并行实验和跨节点执行，应提供“工作区快照/版本提交”模式。

### 6.1 工作区快照流程

```mermaid
flowchart LR
    Base["工作区基础版本 v100"] --> A["Sandbox A<br/>本地工作区"]
    Base --> B["Sandbox B<br/>本地工作区"]
    Base --> C["Sandbox C<br/>本地工作区"]
    A --> AOut["提交变化：数据清洗结果"]
    B --> BOut["提交变化：分析结果"]
    C --> COut["提交变化：报告草稿"]
    AOut --> Service["Workspace Service<br/>校验、冲突检查和发布"]
    BOut --> Service
    COut --> Service
    Service --> Next["新版本 v101"]
```

每个沙箱先获得明确的输入基础版本，执行期间高频读写使用本地磁盘。任务结束或到达检查点时，只提交本次产生的变化，而不是持续比较两棵目录。提交时校验基础版本和文件版本；冲突时保留分支或请求用户决定，不允许静默覆盖。

与现有双向镜像相比，这种方式把“两边都有文件，需要猜测谁更新”改成“从哪个版本开始，提交了哪些变化”。但它仍然需要传输输出文件，不能理解为完全不传输数据；大量只读数据集可通过不可变引用和本地缓存减少重复传输。

### 6.2 多 Agent 并行

多个子 Agent 可以共享同一个只读输入版本，在各自沙箱或输出目录中独立工作：

```text
原始数据 v1
├── Agent A → 线性回归结果 → /agents/agent-a/
├── Agent B → 随机森林结果 → /agents/agent-b/
└── Agent C → 神经网络结果 → /agents/agent-c/
```

主 Agent 汇总和比较结果，必要时选择胜出方案发布为新版本。这样既避免并行 Agent 覆盖同一文件，也为任务分支、历史恢复、实验对比提供基础。

### 6.3 写入模式选择

| 任务类型 | 推荐模式 |
|---|---|
| 生成 Word、PPT、HTML 报告 | 共享工作区，单写入者 |
| 修改 Excel、整理文件 | 共享工作区，单写入者 |
| 大型 Java/Node 项目编译 | 本地工作区 + 版本提交 |
| `pip`、`npm`、构建缓存 | 本地 SSD |
| 大规模数据分析、视频处理 | 输入按需获取，本地计算，发布输出 |
| 多 Agent 并行实验 | 独立快照和独立输出目录 |
| 用户私人电脑任务 | 本地授权工作区，不越权上传云端 |

每个工作区在创建时选定一种有效写入模式，避免同一份文件同时走共享写入和镜像同步。初期优先落地“共享工作区 + 本地临时盘”；根据实测数据再决定哪些工作负载进入快照模式。

## 7. Sandbox Manager 与算力池

Sandbox Manager 把具体算力供应商和服务器隐藏在统一接口之后。Agent 只描述能力、资源和安全要求，由调度器选择节点和沙箱规格。

```text
                    Agent 工具请求
                         │
                         ▼
                  Sandbox Manager
          ┌──────────────┼──────────────┐
          ▼              ▼              ▼
       CPU 池         GPU 池         浏览器池
      Node 001       Node 004       Node 006
      Node 002       Node 005       Node 007
```

| 规格 | 示例能力 | 适用场景 |
|---|---|---|
| Lite | 1 核 / 1GB | 简单脚本、文件检查 |
| Standard | 2 核 / 4GB | Office、普通 Python |
| Analysis | 4 核 / 8GB | 数据分析、较大 Excel |
| Heavy | 8 核 / 16GB | 大文件、复杂编译 |
| GPU | 按需分配 | 图片、模型推理、计算 |
| Browser | 独立浏览器环境 | 网页操作与登录态 |

这些是设计示例，不是当前容量承诺。

### 7.1 请求形状

```json
{
  "workspaceId": "ws_10086",
  "capabilities": ["python", "pandas", "openpyxl"],
  "memory": "4GB",
  "cpu": 2,
  "timeoutSeconds": 300
}
```

调度器负责复用、创建、选择节点、限制并发、等待资源、挂载工作区和回收沙箱。Agent Runtime 不需要知道运行在哪个供应商或哪台服务器。

### 7.2 生命周期

```text
用户开始任务
  → 申请执行环境
  → 分配沙箱并挂载工作区
  → 连续执行多个工具
  → 空闲
      ├─ 短时间继续调用 → 复用
      ├─ 长时间等待用户 → 保存必要状态并休眠
      └─ 任务完成 → 发布成果并释放资源
```

原则是：**工作区长期存在，计算资源按需分配。** 沙箱销毁后，工作区文件仍由持久化存储保存；重新创建沙箱并挂载即可继续访问文件。但 Python 进程、内存变量、临时安装的依赖不会仅凭文件挂载自动恢复，需要通过环境模板、依赖声明、任务检查点或经评估的沙箱快照单独恢复。

## 8. Java 文件工具如何变薄

当前 `WorkspaceWriteTool` 等工具在 Java 进程内直接处理工作区根目录、实际路径、文件存在性、类型、内容版本和符号链接等细节。目标架构中，Java 只保留与 Agent 决策和安全策略有关的职责：

```text
Agent 调用 Write
  → Java Tool Runtime
      参数校验、用户权限、预算、风险、审批、执行账本
  → 统一执行协议
  → Sandbox Worker
      路径范围、符号链接、文件版本、编码、实际读写、变化回执
```

Java 服务器可以不挂载用户的工作区，也不需要读写用户文件内容。这样新增文件、文档、Office、命令等工具时，核心 Agent 引擎不需要不断扩张对本地文件系统的了解。模型只能看到必要内容，原始大文件通过引用和受控读取进入上下文。

## 9. 控制面与数据面分离

大文件下载不应全部经过 Python 应用服务器转发。建议把访问流程拆成两条路径：

```text
控制路径：用户请求 → Java 权限校验 → Workspace Service → 限时访问授权
数据路径：用户浏览器 ←──────────────→ 对象存储（直达上传/下载）
```

Workspace Service 负责登记、校验、预览、转换和授权；对象存储负责大文件数据传输。这样未来用户和文件增长时，不会把所有流量都压在一个 Python 进程上。授权地址应基于服务端确认的文件版本，具备短期有效期，并检查用户和项目的访问权限。

## 10. 三个方案的比较与取舍

| 维度 | 双向文件镜像 | 全部挂载共享文件系统 | 分层方案 |
|---|---|---|---|
| 应用层同步 | 多且复杂 | 很少 | 按需提交 |
| 小文件与构建性能 | 依赖镜像策略 | 可能受网络 I/O 影响 | 本地 SSD 更好 |
| 文件一致性 | 两边变化难判断 | 由共享视图提供 | 以版本和发布语义为核心 |
| 多 Agent 并行 | 容易覆盖 | 仍需写协调 | 快照或独立输出目录 |
| 大规模数据处理 | 受同步策略限制 | 受共享存储吞吐影响 | 输入按需读取，本地计算 |
| 跨地域部署 | 同步成本高 | 网络延迟敏感 | 可切换本地与发布路径 |
| 沙箱销毁后恢复 | 依赖同步成功 | 共享目录可保留 | 共享目录与成果版本均可保留 |
| 初期实现成本 | 已有部分基础 | 中等 | 较高，可分阶段 |
| 长期维护与扩展 | 一般 | 较好 | 更清晰，但需要更多基础设施 |

共享文件系统仍是早期最简单、收益最高的改造方向。分层方案不是否定它，而是明确它适合的活动工作区范围，并把计算、临时盘、版本和正式成果拆开治理。实际性能排序需要用现有工作负载做压测，不能只凭架构图判断。

## 11. 推荐落地方案

### 第一阶段：最小可运营架构

| 服务器或组件 | 部署内容 |
|---|---|
| 业务服务器 | Java API、Agent Runtime、调度器、MySQL 访问 |
| 文件服务器 | Python Workspace Service、上传下载、预览、文档处理 |
| 算力服务器 | Sandbox Manager、多个隔离沙箱、本地 SSD |
| 共享存储 | NAS 或经实测的共享文件系统，保存活动工作区 |
| 数据库 | MySQL，保存任务、账本、权限、文件版本元数据 |

对象存储、Redis 根据实际需求引入；初期保持单机/少节点可安装，不要提前拆成过多服务。

### 第二阶段：规模与可靠性

- 把 Java API 与 Agent Runtime 拆成可独立部署的运行角色；
- 算力服务器扩展为多个节点，支持 CPU/GPU 分类和资源回收；
- 增加任务调度、尝试、检查点、执行权和跨节点恢复；
- 增加正式成果版本、归档和内容校验；
- 增加统一用量、预算和失败任务恢复；
- 用压测决定是否引入 Redis、消息队列和专用工作流引擎。

### 第三阶段：平台化

- 云端沙箱与用户本地电脑统一为可授权执行环境；
- 接入多种算力供应商和设备能力；
- 支持工作区快照、任务分支和多 Agent 并行实验；
- 支持按能力、资源、地域和成本自动调度；
- 支持定时任务、条件触发和长期无人值守；
- 让 Java、Python、浏览器、计算节点都可独立扩缩容。

## 12. 最终原则与验证门槛

长期坚持四条原则：

1. **Java 决定做什么。**
2. **算力沙箱负责实际执行。**
3. **Python Workspace Service 管理工作文件。**
4. **持久化存储独立保存有价值的结果。**

验证至少覆盖：

- 两台不同机器上的文件服务与沙箱能读写同一个受限工作区；
- 写完关闭后另一节点能重新打开，内容哈希一致；
- 大量小文件、构建、依赖安装和大型数据计算在本地盘与共享盘上的耗时差异；
- 两个任务、两个用户之间无法越权访问文件和挂载；
- 沙箱宕机、网络断开、写满、停止和接管时，旧进程不能继续无提示覆盖结果；
- 事件丢失或重复时，工作区刷新和成果版本最终可恢复；
- 沙箱销毁后，已发布报告仍可通过对象存储下载；
- 个人自部署仍能以较少组件启动，不因目标架构增加不必要的运维成本。

在完成双机共享工作区实验、真实负载压测和故障注入前，本文保持 `proposed` 状态，不把设想写成当前实现。
