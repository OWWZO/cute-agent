# Quickstart: AI热点（AIHOT Java 全量移植）

**Feature**: `033-aihot-java-port`  
**目标环境**: Windows 开发测试；Linux 服务器生产部署（Docker 兼容）  
**相关文档**: [plan.md](./plan.md)、[spec.md](./spec.md)、[data-model.md](./data-model.md)、[contracts/](./contracts/)

本指南描述实现阶段的启动、对拍、故障演练、性能和文档验证步骤。实现尚未开始时，下列 `hotspot` 配置、迁移文件和脚本属于计划交付物。

## 1. 环境要求

### 1.1 Windows 开发机

| 组件 | 要求 | 用途 |
|---|---|---|
| JDK | 21 | 后端编译和运行 |
| Maven | 3.9+ | 多模块构建（仓库未内置 Maven Wrapper） |
| Node.js | 20+，建议 22/24 | 现有 `ui/` 前端 |
| pnpm | 9/10，与 `ui/pnpm-lock.yaml` 匹配 | 前端依赖 |
| MySQL | 8.4 | 热点表与现有 Cute-agent 数据 |
| Docker Desktop | 支持 WSL2 / Docker Compose | 并行运行 AIHOT 对拍环境 |
| Git | 最新稳定版 | 源码与变更管理 |

所有命令在 PowerShell 中执行。不要使用裸 `bash`；需要 Bash 时使用 Git Bash 的绝对路径。

### 1.2 目录约定

- Cute-agent 仓库：`D:\Java Code\ai-agent\Cute-agent`
- AIHOT 参照仓库：`D:\aihot\AIHOT-main`
- 本地 MySQL 数据库：`ai-agent-station`（默认与 Cute-agent 同一 MySQL 实例；热点表统一 `hotspot_` 前缀）
- 热点本地数据目录：`D:\Java Code\ai-agent\Cute-agent\data\hotspot`（开发阶段可配置）

## 2. 数据库准备

### 2.1 创建数据库

如果本机还没有 Cute-agent 数据库：

```powershell
mysql --default-character-set=utf8mb4 -u root -p -e 'CREATE DATABASE IF NOT EXISTS `ai-agent-station` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;'
```

数据库需要 MySQL 8.4，并启用 `ngram` 全文解析器和 `InnoDB`。热点表不依赖 PostgreSQL、Redis、pg-boss 或额外消息中间件。

### 2.2 执行迁移

实现落地后，先应用基础 schema，再按文件名顺序应用 `migrations/` 中的热点迁移。推荐进入 MySQL 客户端后用 `SOURCE` 执行，避免 PowerShell 管道编码差异：

```powershell
mysql --default-character-set=utf8mb4 -u root -p ai-agent-station
```

进入 MySQL 客户端后执行：

```sql
mysql> SOURCE C:/Java Code/ai-agent/Cute-agent/Cute-agent-app/src/main/resources/db/schema.sql;
mysql> SOURCE C:/Java Code/ai-agent/Cute-agent/Cute-agent-app/src/main/resources/db/migrations/20261223_hotspot_core.sql;
```

迁移必须幂等或带版本校验；失败时停止启动，不允许带着不完整表结构运行 worker。检查关键表：

```powershell
mysql --default-character-set=utf8mb4 -u root -p ai-agent-station -e "SHOW TABLES LIKE 'hotspot_%';"
```

应至少看到 `hotspot_source`、`hotspot_article`、`hotspot_publication`、`hotspot_fact`、`hotspot_story`、`hotspot_report`、`hotspot_receipt`、`hotspot_job`、`hotspot_search_document`、`hotspot_cache_version` 等表。

### 2.3 配置数据源

实现阶段新增独立热点连接池，约定配置前缀为 `hotspot.datasource`；未填写时回落到 Cute-agent 现有 `spring.datasource.mysql.*`。本地开发可直接沿用 `application-dev.yml` 的 MySQL 地址，生产必须使用环境变量注入。

本地示例（环境变量或 `application-dev.yml`，不要提交真实密码）：

```powershell
$env:HOTSPOT_DB_URL = "jdbc:mysql://127.0.0.1:3306/ai-agent-station?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true"
$env:HOTSPOT_DB_USERNAME = "root"
$env:HOTSPOT_DB_PASSWORD = "123456"
```

热点连接池与现有业务池分离，默认建议 `maximum-pool-size=10`、`minimum-idle=2`、`connection-timeout=30000`；API 与 worker 各自按角色分配，不能与工作台连接池共用最大连接数。

## 3. 启动 Java 后端

### 3.1 首次构建

```powershell
cd "D:\Java Code\ai-agent\Cute-agent"
mvn -DskipTests install
```

### 3.2 启动 API 角色

API 角色默认启动，承载公开页面接口、后台接口、RSS、MCP、Agent Markdown、媒体代理和静态发现文件，不主动执行采集、模型、归组和报告任务：

```powershell
mvn -pl Cute-agent-app spring-boot:run
```

默认开发配置端口为 `8100`。健康检查：

```powershell
curl.exe -i http://127.0.0.1:8100/web/health
curl.exe -i http://127.0.0.1:8100/actuator/health
```

### 3.3 启动 Worker 角色

推荐用两个终端分别运行 API 和 worker：

```powershell
mvn -pl Cute-agent-app spring-boot:run "-Dspring-boot.run.profiles=dev,hotspot-worker"
```

Worker 不监听业务 HTTP 端口，执行六类信源采集、正文抽取、判重、预筛、评分、写作、翻译、归组、热度、日报/周报/月报、清理、备份和通知投递。Worker 通过 `hotspot_job` 队列、租约和心跳与 API 解耦。

### 3.4 单进程开发模式

需要快速联调时，可以在 API 进程内同时开启 worker 角色：

```powershell
$env:HOTSPOT_WORKER_IN_API = "true"
mvn -pl Cute-agent-app spring-boot:run
```

生产环境必须关闭 `HOTSPOT_WORKER_IN_API`，API 与 worker 分开部署；开发模式也要保证不把“读者打开页面触发模型调用”带入任何路径。

### 3.5 启动后自检

```powershell
# 公开 API
curl.exe -i "http://127.0.0.1:8100/api/hotspot/v1/items?limit=5"

# Agent 使用说明
curl.exe -i "http://127.0.0.1:8100/api/hotspot/v1/agent"

# MCP initialize（兼容旧版协议）
curl.exe -s http://127.0.0.1:8100/api/hotspot/mcp `
  -H "Content-Type: application/json" `
  -H "Accept: application/json, text/event-stream" `
  -d '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26","capabilities":{},"clientInfo":{"name":"local-smoke","version":"1.0.0"}}}'
```

预期：公开 API 返回 JSON 或空列表（尚未采集时正常）；Agent 返回 `text/markdown`；MCP 返回 `protocolVersion` 和 `serverInfo`，且 `Cache-Control: no-store`。

## 4. 启动前端

```powershell
cd "D:\Java Code\ai-agent\Cute-agent\ui"
pnpm install
pnpm dev
```

Vite 默认端口 `3000`，开发代理和 `SERVICE_BASE_URL` 指向 `http://127.0.0.1:8100`。打开：

- 公开热点站：`http://localhost:3000/hotspot`
- 后台热点：`http://localhost:3000/workspace/hotspot/sources`（需先登录管理员账号）

前端验收命令：

```powershell
cd "D:\Java Code\ai-agent\Cute-agent\ui"
pnpm test
pnpm lint
pnpm build
pnpm check:tokens
```

## 5. 本机 AIHOT 对拍

### 5.1 并行运行参照站

AIHOT 默认也使用 `3000` 端口，必须给参照站换端口，避免与 Vite 冲突。先准备 `D:\aihot\AIHOT-main\.env`，至少配置：

```dotenv
SITE_URL=http://localhost:3001
LLM_BASE_URL=http://host.docker.internal:18080/v1
LLM_API_KEY=local-fake-key
LLM_MODEL=fake-model
EMBEDDING_BASE_URL=http://host.docker.internal:18080/v1
EMBEDDING_API_KEY=local-fake-key
EMBEDDING_MODEL=fake-embedding
EMBEDDING_DIMS=256
COLLECT_ENABLED=false
MODEL_CALLS_ENABLED=true
```

启动：

```powershell
cd "D:\aihot\AIHOT-main"
$env:PORT = "3001"
$env:SITE_URL = "http://localhost:3001"
docker compose up -d --build
```

确认参照站可用：

```powershell
curl.exe -i http://localhost:3001/api/v1/items?limit=1
curl.exe -i http://localhost:3001/api/v1/agent
```

停止参照站时保留数据卷，或显式清理后重建：

```powershell
docker compose stop
# 需要全新对拍时再执行，注意会清空参照站数据
# docker compose down -v
```

### 5.2 共用本地假模型

准备一个本机 OpenAI 兼容假服务（实现阶段放在 `scripts/hotspot/fake-openai` 或测试代码中），监听 `0.0.0.0:18080`，提供：

- `POST /v1/chat/completions`
- `POST /v1/embeddings`

要求：

1. 按请求中的模型、提示词类型和输入文本做确定性哈希，返回固定结构的评分、分类、四分类关系、摘要或 256 维向量。
2. 记录每次请求的 `purpose`、输入 hash、模型和返回结果，便于核对“是否在读者请求期间发生了模型调用”。
3. 支持故障模式开关：`ok`、`rate_limit`（429）、`server_error`（500）、`timeout`、`accept_then_timeout`（用于结果不明回执）。
4. Java 侧使用 `http://127.0.0.1:18080/v1`，Docker 中的 AIHOT 使用 `http://host.docker.internal:18080/v1`；如果 Docker Desktop 的 host 别名不可用，改用宿主机局域网地址并保证防火墙只对本机/测试网段放行。

两边必须使用同一批信源、同一模型名、同一提示词版本、同一分类词表和同一份黄金样本。

### 5.3 推送同一批资料

双方都通过外部推送接口写入同一批条目，避免第一次对拍受外网信源波动影响。以同一组 `sourceId`、标题、URL、发布时间和 `raw` 标记分别请求：

- AIHOT：`POST http://localhost:3001/api/ingest/items`
- Java：`POST http://127.0.0.1:8100/api/hotspot/ingest/items`

推送后等待双方 worker 把任务处理完；检查：

- Java 后台 `/workspace/hotspot/runs` 没有异常积压；
- AIHOT `/api/v1/items?mode=selected` 与 Java `/api/hotspot/v1/items?mode=selected` 都出现相同资料；
- 假模型日志中没有任何来自公开 GET 请求的调用。

### 5.4 黄金样本

实现阶段先固化以下样本（建议目录 `Cute-agent-app/src/test/resources/hotspot/golden/`）：

| 样本 | 规模 | 标注内容 | 用途 |
|---|---|---|---|
| 精选样本 | 100～200 条 | `select` / `reject` / `either`、分类、理由 | 对比预筛、双评分和精选结果 |
| 关系样本 | 100～200 对 | 同一件事 / 同一故事后续 / 无关 / 汇总稿 | 对比归组四分类和合并决策 |
| 热度样本 | 20 个事件 | 预期 Top 20 排序 | 对比热度榜 |
| 日报样本 | 3～5 个自然日 | 日报栏目、头条、跟进关系和引文 | 对比日报规则编排 |
| 公开出口样本 | 每个主要路由至少 1 条 | 字段、排序、分页、ETag/304、撤回可见性 | 对比 API、RSS、MCP、Agent Markdown |

样本由 AI 辅助初标、用户抽检确认；标注和模型、提示词、阈值一起版本化。任何提示词或模型变更后，必须重新跑黄金样本，不能只看线上观感。

### 5.5 对拍方式

实现阶段提供可重复执行的对拍脚本（例如 `scripts/hotspot/compare.ps1`），至少比较：

1. **精选**：相同输入下 `selected` 集合的一致率 ≥ 95%；差异项列出分数、理由、模型和 prompt version。
2. **关系四分类**：macro-F1 差距 ≤ 0.03；统计每类样本数、混淆矩阵和灰区模型仲裁命中率。
3. **热度 Top 20**：重合率 ≥ 90%；同时比较参与者数、来源数、时间窗和半衰期计算结果。
4. **日报规则**：头条、栏目、同一事件单条、后续进展判定和空期跳过行为一致。
5. **公开出口**：字段、排序、分页、404/410/308、撤回、仅摘要、`Cache-Control`、ETag/304 和 MCP 工具文本一致。

对拍输出保存为带时间戳的报告；发现差异先定位到具体阶段（采集、清洗、分析、归组、热度、报告、投影），不要先调总阈值掩盖问题。

## 6. 故障注入与恢复演练

在独立测试环境或 Testcontainers 中执行，不要对生产数据库操作。

| 场景 | 操作 | 预期 |
|---|---|---|
| Worker 被杀 | 在 worker 终端按 `Ctrl+C`，或结束该 worker 进程；不要按 `java` 进程名批量杀进程 | 运行中任务租约过期后回到可领取状态；10 分钟内自动回收或明确失败；不永久卡住 |
| MySQL 短暂不可用 | 停止专用测试 MySQL 容器后重启，或使用 Testcontainers 启停数据库 | API 返回可读的 503/降级结果，worker 退避重试；恢复后继续处理，不丢任务 |
| 模型 429/500/超时 | 切换假模型故障模式 | 失败按分类重试或暂停；不重复计费；预算耗尽记录 `skipped` |
| 重复投递 | 同一信源、同一 URL 重复推送同一批资料 | 只创建一条 `hotspot_article`；修订按规则追加；不重复入队 |
| 结果不明回执 | 假模型 `accept_then_timeout` | 回执进入 `unknown`，不自动重发；超时后只自动放行一次；再次不明等待管理员核对 |
| 人工撤回/覆盖 | 后台撤回内容并改标题/精选/归组 | 所有公开出口同步变化；缓存按版本失效；审计有前后值 |
| 备份恢复 | 手动触发一次备份，恢复到临时 MySQL 实例 | 表行数、关键校验和、上传文件清单一致；恢复后服务可启动 |

对拍前先执行一次干净启动，确保没有旧的 `hotspot_job`、回执或缓存快照影响结果。

## 7. 性能与容量验证

### 7.1 基准目标

| 场景 | 目标 |
|---|---|
| 公开读接口缓存命中 | p95 < 100 ms |
| 公开读接口缓存未命中 | p95 < 300 ms |
| 搜索接口 | p95 < 500 ms |
| 50 QPS 公开读混合流量 | 错误率 < 1% |
| 搜索并发过载 | 快速返回 `503` + `Retry-After`，不影响普通浏览 |
| 读者请求期间模型调用数 | 0 |

### 7.2 压测方法

实现阶段提供 `scripts/hotspot/load-public.js`（k6 或等价工具），流量比例建议：

- 80%：首页/列表/事件/报告等可缓存读取；
- 15%：条目详情和事件详情；
- 5%：搜索与标签筛选。

命令示例（安装 k6 或使用 Docker 运行）：

```powershell
docker run --rm -i -e BASE_URL=http://host.docker.internal:8100 grafana/k6 run - < scripts\hotspot\load-public.js
```

压测时同时观察：

- MySQL 连接池使用率、慢查询、锁等待；
- `hotspot_job` 队列积压和 worker 处理速率；
- `hotspot_cache_version` 刷新延迟；
- 进程内存、GC、磁盘缓存大小；
- 搜索 503 比例和 `Retry-After` 是否被客户端遵守。

压测前至少跑一遍 10 分钟 50 QPS，不能只跑几秒的瞬时峰值后判定通过。

## 8. Linux / Docker 部署

### 8.1 运行角色

生产建议独立部署：

1. **api 容器/进程**：仅提供 HTTP 读接口、后台 API、RSS、MCP、Agent Markdown、媒体和静态发现文件。
2. **worker 容器/进程**：运行全部后台任务和定时任务；不暴露业务端口。
3. **MySQL 8.4**：可为本机容器或托管实例；热点表独立连接池。
4. **Nginx**：同域反向代理 API，并托管 SPA 与预渲染 HTML。

API 可水平扩展；worker 多实例通过 `hotspot_job` 的 `FOR UPDATE SKIP LOCKED` 和租约协作；缓存失效通过 `hotspot_cache_version` 轮询收敛，不要求 Redis 或粘性会话。

### 8.2 环境变量

至少配置：

```text
HOTSPOT_SITE_URL=https://hotspot.example.com
HOTSPOT_SITE_NAME=AI热点
HOTSPOT_DB_URL=jdbc:mysql://mysql:3306/ai-agent-station?...
HOTSPOT_DB_USERNAME=...
HOTSPOT_DB_PASSWORD=...
HOTSPOT_INGEST_TOKEN=至少16位随机值
HOTSPOT_MCP_ALLOWED_HOSTS=hotspot.example.com
HOTSPOT_WORKER_IN_API=false
```

模型密钥沿用 Cute-agent 现有模型配置或环境变量，不复制第二套凭据管理。飞书/钉钉通知、IndexNow、百度推送默认关闭，按需启用。

### 8.3 数据目录与备份

宿主机或卷内准备：

- `/data/hotspot/uploads`：联系二维码、反馈截图等上传文件；
- `/data/hotspot/media-cache`：图片代理和分享图缓存；
- `/data/hotspot/prerender`：SEO 预渲染 HTML 与 manifest；
- `/data/hotspot/backups`：每日备份，保留 14 天。

备份内容至少包含 MySQL 逻辑备份、上传文件和预渲染 manifest；每日由 worker 执行一次，备份成功/失败都记录运行记录。每季度做一次恢复演练，确认备份可恢复到空库。

### 8.4 Nginx 约定

- `/api/hotspot/` → Java API；遵循应用返回的 `Cache-Control`，不额外延长缓存期。
- `/api/hotspot/mcp`、`/api/hotspot/admin/`、`/api/hotspot/ingest/` 禁止代理缓存。
- `/hotspot/` 与 `/workspace/hotspot/` → SPA/预渲染目录；存在预渲染 HTML 时优先返回，否则回退 `index.html`。
- 图片代理使用应用返回的签名地址；需要时通过内部 location 配合 `X-Accel-Redirect` 输出缓存文件，禁止直接把磁盘目录暴露成公开静态目录。
- 不把 `/api/hotspot/feed*.xml`、`sitemap.xml`、`llms.txt` 做成长期静态文件，必须按应用缓存头重新验证。

## 9. 测试与文档门禁

### 9.1 后端与前端

```powershell
cd "D:\Java Code\ai-agent\Cute-agent"
mvn -pl Cute-agent-app -am test -Dskip.tests=false -DskipTests=false

cd ui
pnpm test
pnpm lint
pnpm build
pnpm check:tokens
```

涉及 MySQL 队列、`FOR UPDATE SKIP LOCKED`、FULLTEXT ngram、事务与并发时，必须使用 Testcontainers MySQL 8.4 跑真实数据库，不用 H2 顶替。

### 9.2 文档同步

每个阶段同步更新 `docs/reference/`、`docs/architecture/`、`docs/product/feature-matrix.md`、`docs/reference/test-suite-map.md` 中受影响的文档，收尾执行：

```powershell
cd "D:\Java Code\ai-agent\Cute-agent"
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

通过标准：输出包含 `failures: 0`、`broken links: 0`、`broken code anchors: 0`。

## 10. 上线前检查清单

- [ ] 46 张移植表 + 3 张 Java 专用表迁移成功，索引和约束生效。
- [ ] API 与 worker 分进程启动；读者页面访问期间零模型调用。
- [ ] 六类信源至少各有 1 个可用测试源；抓取失败不推进游标。
- [ ] 外部推送令牌不是占位值，限流生效；未知信源默认隔离。
- [ ] 公开 API、站点 API、RSS、Agent Markdown、MCP、搜索共用同一公开读取层。
- [ ] 撤回、仅摘要、人工覆盖在网页、API、RSS、MCP 和搜索中同步生效。
- [ ] 预算、回执与结果不明处理通过故障演练。
- [ ] 黄金样本达到精选 ≥ 95%、关系 macro-F1 差距 ≤ 0.03、热度 Top 20 ≥ 90%。
- [ ] 50 QPS 公开读压测达标；搜索过载返回 503 + `Retry-After`。
- [ ] 备份、恢复、清理演练完成；飞书/钉钉默认关闭。
- [ ] 公开页与后台桌面/移动端验收完成，SEO 元数据与预渲染可用。
- [ ] `scripts/check-docs.ps1` 通过，文档与代码同步。
