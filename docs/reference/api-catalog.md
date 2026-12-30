---
title: API 目录
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-26
verified_commit: working-tree
scope: Cute-agent-trigger controllers
source_zread:
supersedes:
superseded_by:
---

# API 目录

## 它解决什么问题

本文列出 `Cute-agent-trigger` 中所有 Controller 的业务域，而不是展开每个字段。字段级契约以 Controller、VO 和 `docs/reference/api-reference.md` 为准。

## 证据基线

- 代码基线：2026-12-26 热点对齐工作区（分支 `hotspot/parity-fix`）
- 核对日期：2026-12-26
- 主要代码入口：
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/application/auth/AuthControllerTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ConversationHistoryControllerTest.java`
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/subagent/SubAgentDefinitionAdminApplicationServiceTest.java`
  - `Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/agent/AgentWorkspaceControllerTest.java`

## Controller 分组

### 主对话与运行

| Controller | 主要职责 |
|---|---|
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java` | 主对话流式入口 |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentRunController.java` | run 注入、停止、运行控制 |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentSessionQueryController.java` | 已有会话内发起新一轮 run（含子会话） |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentSessionStreamController.java` | 会话观察流 |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentSessionCapabilityController.java` | 会话能力快照 |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationHistoryController.java` | 会话历史、回放、会话树、手动重命名 `PATCH /api/agent/conversation/sessions/{sessionId}/title` |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentCommandController.java` | 命令 ACK 对账（运行中与落库后） |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentSessionInboxController.java` | Inbox 队列写入口（cancel/resume/edit/retry）与账本级撤销 `POST /api/agent/sessions/{sessionId}/rewind` |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationProjectionController.java` | canonical 展示行：会话快照、更早分页与观察流；直接子 Agent 目录 `GET /api/agent/conversation/sessions/{sessionId}/subagents`；按轮补齐 `/turns/{turnId}/rows` 与只读展示回放 `/turns/{turnId}/replay`；支持 detail=summary；帧序为 hello → snapshot → delta/notice → heartbeat |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentDiagnosticsOverviewController.java` | 连接预算诊断 overview：返回控制流连接数与活跃投影会话数 |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationDiagnosticsController.java` | 会话级诊断：`sinks`、`liveSessions`、队列计数、live/cold 差异 |

主对话与会话续问入口遇到 `inject_failed` 时统一返回 HTTP 503，data 固定包含 `accepted`、`mode`、`activeRequestId`、`retryable` 四个字段。该失败响应不随 ingress 协议头版本裁剪，`activeRequestId` 为 null 时仍保留字段。成功响应继续按协议版本映射。

### HITL 与文件

| Controller | 主要职责 |
|---|---|
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentAskUserController.java` | AskUser 恢复 |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentPlanApprovalController.java` | 计划审批 |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentDesktopControlController.java` | 桌面控制确认 |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentFileController.java` | 文件产物；对话附件上传返回 `resourceKey` 与工作区 `relativePath` |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentWorkspaceController.java` | 工作区 |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentFaviconController.java` | 搜索结果站点图标兜底代理 `GET /api/agent/favicon?domain={domain}`；匿名可读（`<img>` 无法带 Authorization），域名白名单 + OutboundUrlGuard 钉住公网 IP，首页 `<link rel="icon">` 发现与常见路径兜底，同域名并发合并，成功内存缓存 24h 并落盘（`cute.favicon-cache-dir`）/ 失败内存缓存 10min；前端优先使用搜索源返回的 `faviconUrl` |

### cute-tool 搜索与抓取端点

| HTTP 入口 | 请求字段 | 响应字段 | 说明 |
|---|---|---|---|
| POST /v1/tool/web_search | `requestId`、`query`、`mode`、`maxResults`、`allowedDomains`、`blockedDomains`（两者互斥）、`startDate`、`endDate`（`YYYY-MM-DD`，含边界，`startDate <= endDate`）、`includeImages`（默认 `false`） | `code`、`data[{title, url, snippet, publishedDate, author, faviconUrl?, canonicalUrl?, normalizedUrl?, images[]}]`、`provider`、`timeFilter?`、`imageResult`、`attempts`、`requestId` | 字段名同时接受 snake_case（`start_date` 等，`populate_by_name`）；非法日期或起止倒置返回参数错误。`timeFilter` 与 `imageResult` 是整次搜索顶层状态，不逐条重复；`publishedDate`、`author` 缺失写 `unknown`，`images` 只含图片 URL 与来源页元数据 |
| POST /v1/tool/web_fetch | `requestId`、`url`、`timeoutSeconds`（默认 30，范围 5–300） | `data{title, finalUrl, content, contentFormat, wordCount, contentSource, metadata, statusCode, statusText, linkCandidates}` | `metadata` 补齐标题、作者、发布时间、来源 URL 等元数据；DeepSearch 合并补抓结果时只补搜索文档缺失的元数据，不覆盖搜索 `timeFilter` |
| POST /v1/tool/embedding/text | `inputs`（非空）、`normalize`（默认 `true`）、可选 `model`、`dimensions`（≥1） | `vectors`、`dimension`、`model` | 共享文本向量代理；未传 `model`/`dimensions` 时沿用服务端 `TEXT_EMBEDDING_*` 配置，传入时单次覆盖，响应 `model` 回显覆盖值或服务端默认；热点事件归组固定使用 `text-embedding-v4` / 256 维 |

代码入口：`cute-tool/cute_tool/api/tool.py`、`cute-tool/cute_tool/model/protocal.py`、`cute-tool/cute_tool/tool/search_component/`、`cute-tool/cute_tool/tool/web_fetcher.py`。路由与时间/图片语义见 `docs/reference/websearch-provider-routing-contract.md`。

### cute-tool Home 端点（共享根目录迁移阶段 1 只读 + 阶段 2 工具语义，2026-12-29）

内部接口（Java `HomeFileClient` 读写与搜索路径），全局 HMAC 中间件自动覆盖、无豁免；只挂 `api`/`all` 角色，`sandbox` 角色不挂。成功 `{code:200, data:{...}}`，错误 `{code, message, errorCode}`。逻辑路径为 owner + Home 相对 POSIX 路径，`path` 相对 `cwd` 解析；`skills/<name>/...` 先查用户 Home 的 skills 目录，未命中回退系统技能根且 `readonly:true`。

| HTTP 入口 | 请求字段 | 响应字段 | 说明 |
|---|---|---|---|
| POST /v1/home/stat | `ownerId`、`path`、`cwd?` | `exists`、`path`、`type`、`isDir`、`size`、`mtimeMs`、`hash`、`version`、`readonly`、`homeVersion` | 不存在回 `exists:false`（200）；hash/version 只查 `home_file` 索引，未索引为 null、不现场算哈希 |
| POST /v1/home/list | `ownerId`、`path`、`cwd?`、`cursor?`、`limit`（默认 200） | `entries[]`（目录带 `hasChildren`/`childCount` 可见子项数）、`nextCursor`、`homeVersion` | 目录优先、名称序，游标分页；黑名单子项不展示不计数 |
| POST /v1/home/tree | `ownerId`、`path`、`cwd?`、`maxDepth?`、`maxEntries`（默认 5000）、`knownVersion?` | `entries[]`（扁平、带 `depth`）、`truncated`、`homeVersion` + `ETag` 头 | `knownVersion` 与当前 `homeVersion` 相等回 304 + ETag |
| POST /v1/home/read | `ownerId`、`path`、`cwd?`、`offset`、`limitBytes`（默认 1MiB、上限 16MiB）、`offsetLine?`/`limitLines?` | `content` 或 `contentBase64`、`encoding`、`truncated`、`nextOffset`/`nextOffsetLine`、`totalLines?` | 字节切片或 1 起行切片；两种模式编码探测同口径（UTF-8/UTF-16LE BOM、严格 UTF-8、GB2312/GBK/GB18030 往返校验，与 edit 的 `text_codec` 一致），`content` 正常返回并以 `encoding` 标注（UTF-8 为 `utf-8`，其余 `gbk`/`utf16le` 等 wire 名）；真二进制或切片无法按探测编码严格解码才回 `contentBase64` + `encoding:base64` |
| POST /v1/home/write | `ownerId`、`path`、`cwd?`、`content`、`ifMatch?`、`idempotencyKey?`、`sessionId?` | `type`（create/update）、`filePath`、`content`、`structuredPatch`、`originalFile`、`version`、`hash`、`homeVersion`、`encoding`、`lineEndings`、`hasBom` | 阶段 2 子段 A：原子写、编码/换行/BOM 保持（解码剥 BOM、写回按原文件保持）、symlink 拒绝；落盘同机记账推进 `homeVersion`；Java `workspace_write` 已切此端点，覆盖冲突映射 `write_file_stale` 并要求重读 |
| POST /v1/home/edit | `ownerId`、`path`、`cwd?`、`oldString`、`newString`、`replaceAll?`、`ifMatch?`、`idempotencyKey?`、`sessionId?` | `filePath`、`oldString`、`newString`、`originalFile`、`structuredPatch`、`replaceAll`、`matchStrategy`、`version`、`hash`、`homeVersion`、`attempts`、`casRetried` | 8 级匹配 + 引号保持 + 删除连尾随换行；`oldString:""` 创建/空白替换；.ipynb 拒绝、1GB 上限 |
| POST /v1/home/glob | `ownerId`、`pattern`、`path?`、`cwd?`、`maxResults?`（默认 100） | `durationMs`、`numFiles`、`filenames`（Home 逻辑路径）、`truncated`、`homeVersion` | 手写 glob 翻译（`**/` 零层、`*`/`?` 不跨 `/`、`{a,b}` 字面 alternation、无 `/` 按文件名全深度）；**不支持字符类 `[abc]`**（字面匹配，工具描述已写明）；跳 VCS/symlink/denylist，mtime 倒序 |
| POST /v1/home/grep | `ownerId`、`pattern`、`path?`、`cwd?`、`glob?`、`outputMode`、`beforeContext`/`afterContext`/`context`（或 `-B`/`-A`/`-C`）、`showLineNumbers`、`onlyMatching`、`ignoreCase`、`type`、`headLimit`（默认 250，0 不限）、`offset`、`multiline`、`timeoutMs` | `mode`、`durationMs`、`numFiles`、`filenames`、`content`、`entries[]`、`numMatches`、`truncated`、`appliedLimit?`/`appliedOffset?`、`engine`、`homeVersion` | ripgrep 二进制主引擎（`CUTE_RG_PATH` 或 PATH `rg`）+ Python fallback；**pattern 不 trim**；三种 output_mode、上下文、分页、multiline |

write/edit 并发口径（CAS，迁移计划 5.13）：`ifMatch` 为空不校验、0 要求文件不存在、正整数要求等于 `home_file.version`。edit 版本冲突在 Python 侧重读最新内容重新应用匹配（最多 3 次退避，`casRetried:true`）——旧 `ifMatch` 的 edit 成功不是漏检 stale，而是 by-design 重应用：外部改动保留在结果里，`oldString` 已被外部改没则回 `OLD_STRING_NOT_FOUND`（`details.casRetried:true`）且不覆盖外部内容；只有读-写窗口内连续被抢改、3 次仍冲突才生成 `<name>.conflict-<时间>` 副本并回 409（`details.conflictPath`）；write 覆盖冲突不盲重试，直接 409 `HOME_VERSION_CONFLICT`（`details` 带 `currentVersion`/`currentHash`）让 Agent 重读。`idempotencyKey` 同 owner 内重放返回首次结果（`idempotentReplay:true`）、不重复落盘/记账，同 key 不同 op/path 回 409 `HOME_IDEMPOTENCY_CONFLICT`。工具语义错误码原样保留 Java 工具码（`OLD_STRING_NOT_FOUND`、`AMBIGUOUS_REPLACE`、`FILE_NOT_EXIST`、`write_symlink_refused`、`grep_invalid_pattern` 等），错误响应可带 `details`。系统技能只读路径写回 403 `HOME_READONLY`。grep 双引擎已知分歧固化：fallback 不尊重 .gitignore、fallback glob 逗号不拆、fallback 正则为 Python `re`（rg 不支持 lookahead 且报错不降级）；structuredPatch 用 difflib，重复行多时 hunk 切分可能与 java-diff-utils 不逐字一致。

错误码：`HOME_PATH_INVALID` 400（owner 非法、绝对/盘符/UNC/`~`/NUL/`..` 逃逸、symlink 逃逸、密钥类 denylist 命中）、`HOME_NOT_FOUND` 404、`HOME_NOT_DIR`/`HOME_IS_DIR` 400、`HOME_TOO_LARGE` 413（`limitBytes` 超 16MiB）。密钥类 denylist（迁移计划第 4 节黑名单的密钥类，清单在 `cute-tool/cute_tool/home/denylist.py`：`.env*`、`*.pem`、`*.key`、`credentials*`、`*secret*`、`id_rsa*`/`id_ed25519*`/`id_ecdsa*`/`id_dsa*`、`.netrc`/`_netrc`、`.git-credentials` 与 `.ssh`/`.aws`/`.gnupg` 目录）：按逻辑路径逐段大小写不敏感匹配、任一段命中整条拒绝，symlink 真实目标命中同样拒绝；各端点目标本身命中回 `HOME_PATH_INVALID` 400（与路径非法同码，Java 侧转 `WorkspaceAccessException`），list/tree 子项与 glob/grep 结果命中直接隐藏/排除（不展示、不占分页/截断计数）。索引与变更日志三表 `home_file`/`home_change`/`home_replica` 在 Python 侧 SQLite，`homeVersion` 为该 owner 最新 change `seq`，文件 `version` 为写入它的 `seq`；write/edit 记账已成为 `homeVersion` 生产者。阶段5面板已消费 `knownVersion`/`homeVersion`：Java 暴露 files/list 一层与 home-version 探针，未变 304。代码入口：`cute-tool/cute_tool/api/home.py`、`cute-tool/cute_tool/home/`。

## 工作区下载与分页补充

| 代码入口 | 职责 | 主文档 |
|---|---|---|
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentWorkspaceController.java` | /api/agent/workspace/{sessionId}/archive、/api/agent/workspace/files/tree、/api/agent/workspace/files/list、/api/agent/workspace/files/stat、/api/agent/workspace/home-version、/api/agent/workspace/{sessionId}/content、/api/agent/workspace/cwd | `docs/reference/workspace-archive-api.md`、`docs/architecture/session-preview-contract.md` |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationHistoryController.java` | 会话列表、详情、偏好与 bootstrap | `docs/reference/history-pagination-cursor-contract.md`、`docs/reference/session-preferences-contract.md`、`docs/architecture/session-bootstrap-recovery-contract.md` |

### cute-tool shell 会话控制面

| HTTP 入口 | 职责 |
|---|---|
| POST /v1/shell/sessions | 启动 `exec_command` 会话；窗口内结束直接返回 `exited`，否则返回 `session_id` |
| POST /v1/shell/sessions/{id}/input | 轮询输出、写 stdin、向 idle PTY 发送新命令 |
| POST /v1/shell/sessions/{id}/terminate | 停止 shell 会话（`task_stop` 使用） |
| GET /v1/shell/sessions/{id} 与 GET /v1/shell/sessions | 查询/列表，用于 UI、孤儿清理和 Java 重启认领 |
| GET /v1/shell/completions/pending | 内部签名；待投递 completion（返回 `{seq, envelope}`，供 Java 30 秒低频补投） |
| POST /v1/shell/completions/{seq}/ack | 内部签名；Java 补投成功后标记 `delivered` |
| POST /v1/shell/completions/{seq}/requeue | 内部签名；手动把 `dead` completion 重置为 `pending` 并触发一次投递 |
| GET /v1/shell/completions/stats | 内部签名；返回各投递状态的计数与最老待投递年龄 |

代码入口：`cute-tool/cute_tool/api/shell_routes.py`、`cute-tool/cute_tool/tool/shell_session.py`。边界与运行时契约见 `docs/reference/command-execution-boundary-contract.md`、`docs/reference/cute-tool-runtime-contracts.md`。

历史 completion 批量导出端点已删除：它没有生产调用方，且是唯一能按 seq 导出全部租户终端输出的入口。内部签名与补投口径见 `docs/reference/configuration-catalog.md`、`docs/architecture/background-wake-and-session-inbox.md`。

### 事件网关接口（Java）

| HTTP 入口 | 鉴权 | 职责 |
|---|---|---|
| POST /internal/events/ingest | `X-Cute-Timestamp` + `X-Cute-Nonce` + `X-Cute-Signature`（HMAC-SHA256，±300s，nonce 按来源去重） | 接收 Python Shell 完成事件等内部事件；验签 → 幂等 → 事务落库 → 提交后唤醒；请求体默认上限 256KB，超限 413 |
| POST /internal/events/{eventId}/replay | 同上 | 以 `version` 乐观锁抢占并重放 `FAILED` / `IGNORED` / `RECEIVED` 外部事件，Inbox 幂等键追加 `:r{replayCount}`；并发重试只有一方成功；`ROUTED` / `REJECTED` / `SUPERSEDED` 拒绝重放 |
| POST /external/webhooks/github | `X-Hub-Signature-256` | GitHub WebHook 适配器（push / pull_request / issues / workflow_run） |
| POST /external/webhooks/generic | 同内部 HMAC 头（`cute.events.generic-secret`） | 通用 HMAC WebHook；`type` 必须命中注册订阅 |

代码入口：`Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/events/**`、`Cute-agent-case/src/main/java/org/wwz/ai/application/agent/events/EventIngestApplicationService.java`。`/internal/**` 与 `/external/webhooks/**` 绕过用户登录过滤器，由自身签名校验保护。

`FAILED` 事件再次投递时会以 CAS 重新认领为 `PROCESSING` 并重试，不会误判成 `DUPLICATE`；`ROUTED` / `IGNORED` 重复投递返回 `DUPLICATE`，`REJECTED` 保持拒绝。同一 `(source, idempotencyKey)` 换 `eventId` 重试时，旧行标为 `SUPERSEDED` 并记录 `superseded_by_event_id`。WebHook 请求体默认上限 256KB（`cute.events.max-body-bytes`），在验签前按 `Content-Length` / 有界读取拒绝。

### Workspace 内容版本与缓存

GET /api/agent/workspace/files/tree 与 GET /api/agent/workspace/files/stat
返回文件和 `version`；内容端点接收 `v`，并按版本返回。路径口径
（阶段2子段C）：`path` 参数与响应 `relativePath` 都是 homePath
（Home 相对逻辑 POSIX 路径，如 `workspace/reports/a.md`），
`sessionId` 只作归属定位，跨会话同 Home 文件同一 homePath 可达；
响应形状不变，previewUrl/downloadUrl 由后端按 homePath 拼：

- `files/tree` 支持 `sessionId`、可选 `path`、`limit`、`maxDepth`、`knownVersion`（未变 304），以及
  `includeDirectories=false|true`。默认 `false` 只返回文件，保持旧文件清单兼容；
  右侧工作区目录浏览器显式传 `path=<当前层>&maxDepth=1&includeDirectories=true`，
  只遍历当前目录这一层。目录条目格式为 `directory=true`、`size=0`、
  `contentType=null`、`relativePath` 相对工作区根；忽略目录、symlink 和越界路径
  继续按 `LocalFsWorkspaceProvider` / `WorkspacePathGuard` 规则处理，`truncated` 与
  `total` 继续随响应返回。
- `v` 与当前版本一致：`Cache-Control: private, max-age=31536000, immutable`、`ETag`；
- `v` 缺失或与当前版本不一致：`Cache-Control: private, no-cache`、最新内容、`X-Workspace-Version`；
- `If-None-Match` 命中当前 ETag：304。

预览探针重载时内容端点还可接收一次性 `rev`。带 `rev` 时强制
`Cache-Control: private, no-cache`，并且即使 `If-None-Match` 命中也不返回 304；
`rev` 不写回 catalog，只用于本次渲染绕过旧缓存。

详细契约见 `docs/reference/workspace-archive-api.md`。

### 会话 cwd

- `GET /api/agent/workspace/cwd?sessionId=...` 返回当前会话 Home 相对 cwd（`{sessionId,cwd}`），默认 `workspace`。
- `PATCH /api/agent/workspace/cwd?sessionId=...&cwd=workspace/projects/demo` 手动切换/进入项目：`cwd` 必须是 Home 相对逻辑路径、规范化后为已存在目录，校验会话归属后持久化到 `dialogue_session.cwd_rel` 并返回 `{sessionId,cwd}`；非法路径、非目录或无权限返回 `UN_ERROR` 与消息。前端文件面板已接 cwd 面包屑（点击祖先段切换、目录双击进入），Agent 运行中切换用 `workspace_cd` 工具。

### 工作区懒加载一层与版本探针（阶段5）

```http
GET /api/agent/workspace/files/list?sessionId=...&path=...&cursor=...&limit=500&knownVersion=...
GET /api/agent/workspace/home-version?sessionId=...&knownVersion=...
```

- files/list 只回 `path` 目录的一层子项（复用 Home API list 语义）：
  目录带 `hasChildren`/`childCount`，黑名单目录不展示；单层上限 500，
  `nextCursor` 非空即截断、可继续翻页。带 `knownVersion` 且未变、
  非翻页时回 HTTP 304（ETag 即版本号），前端复用已缓存层。
- `home-version` 是拉取探针：未变 304，变了回 `{homeVersion}`。
  面板开着时前端每 4 秒探一次，关面板/页面隐藏停探针；版本号汇总
  主 Agent、子 Agent 与其他会话的全部写入。
- 旧 `POST/DELETE /api/agent/workspace/watch` 实时监听接口已删除。

### 会话行投影与直接子 Agent 目录

```http
GET /api/agent/conversation/sessions/{sessionId}/rows
GET /api/agent/conversation/sessions/{sessionId}/rows/older
GET /api/agent/conversation/sessions/{sessionId}/rows/stream
GET /api/agent/conversation/sessions/{sessionId}/turns/{turnId}/rows
GET /api/agent/conversation/sessions/{sessionId}/turns/{turnId}/replay
GET /api/agent/conversation/sessions/{sessionId}/subagents
    ?endedCursor=<opaque>
    &endedLimit=20
    &protocolVersion=3.0
```

- 会话行协议当前为 `3.0`；主版本不匹配（例如旧 `2.0` 标签页）返回协议不兼容错误，
  客户端应提示刷新。
- `state.subagents` 形状为
  `{ revision, childSessionIds, running: RunningSubagent[], endedTotal, degraded? }`；
  `running` 元素含 `childSessionId / agentId? / toolCallId? / subagentType / title /
  summary? / status / startedAt?`，不再使用 `string[]`。
- 目录端点先校验会话访问权限，只返回当前会话**直接**子 Agent，不分页整棵树、
  不回放 messages/run；`endedLimit` 默认 20、上限 100；`endedCursor` 是 opaque
  base64url `(endedAt, childSessionId)`，非法游标返回结构化错误而不是回第一页。
- 目录查询按“运行中名册 + 已结束分页”拆开：运行中名册单独读取；已结束页只按
  cursor 查当前页，并按页内 `childSessionId` 批量补直接派发/后台任务元数据；无子会话
  的终态后台任务只在第一页合并并计入 `endedTotal`。每页不再重查三路各 500 条全量
  名册。
- 响应包含 `revision / childSessionIds / running[] / ended { total, items[],
  nextCursor, hasMore } / degraded?`。
- 普通主会话 `/rows` 只返回主会话自己的行；子 Agent/孙 Agent 面板打开后继续使用同一
  个 `/rows` 与 `/rows/stream` 按需加载，不新增第二套轨迹协议。按 `requestId` 定位
  轮次先查 run 摘要取 `turnId`，按 `turnId` 取整轮优先走
  `ExecutionLedgerQueryService.queryRunsByTurnId`，只有历史数据缺少 `turn_id` 时
  才做有界兼容回退。
- `/sessions/{sessionId}/tree` 保留原语义与有界树可视化，不承担名册分页职责；
  其 100 节点上限不影响头部名册与目录分页。
- `/turns/{turnId}/replay` 是只读展示回放：复用冷读单轮投影，一次返回根轮次与
  `subSessions` 子 Agent 树，响应节点为既有 `ConversationSnapshot`，另带
  `meta.truncated / omittedSubSessionIds / missingSubSessionIds`。它不重新执行
  Agent、不写库、不建立 SSE；实现见 `ConversationTurnReplayApplicationService`
  与 `ui/src/conversation/replay/`。

精选会话的旧单 run 回放端点 `GET /api/agent/featured-conversations/{featuredId}/runs/{requestId}/replay`
处于兼容期：前端已改走 `GET /api/agent/featured-conversations/{featuredId}/rows`，旧端点仍可用，
响应头返回 `Deprecation: true` 与 `Link: </api/agent/featured-conversations/{featuredId}/rows>; rel="successor-version"`，
避免旧前端缓存直接 404。

### Agent 能力

| Controller | 主要职责 |
|---|---|
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/BrowserPairingController.java` | 本机浏览器配对能力 |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/image/AgentImageGenerationController.java` | 图片生成 |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentFeaturedConversationController.java` | 精选会话 |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentBrowserController.java` | Agent Browser 云端会话 ensure/status/reset |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentTaskReviewController.java` | 任务审查 |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/OpenUiRepairController.java` | OpenUI 修复 |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/dataagent/DataAgentController.java` | 数据查询/RAG |

### 管理后台

| Controller | 主要职责 |
|---|---|
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/AiClientApiAdminController.java` | API 配置管理 |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/AiClientModelAdminController.java` | 模型配置管理 |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/AiClientToolMcpAdminController.java` | MCP/工具配置管理 |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/McpPromptAdminController.java` | MCP prompt 管理 |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/SkillAdminController.java` | Skill 管理 |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/SubAgentDefinitionAdminController.java` | 子 Agent 定义管理 |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/FeaturedConversationAdminController.java` | 精选会话管理 |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/admin/ChatMetricAdminController.java` | 指标字典管理：列表查询、新增、更新、按 id 删除（路由前缀 api/v1/admin/chat-metrics） |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/catalog/CatalogController.java` | catalog 查询、模型/子 Agent/MCP 创建、capabilities 聚合、Skill 包预览/上传/创建/URL 导入 |

### 热点公开出口（AIHOT 移植 B3）

热点公开出口统一使用 `/api/hotspot/**` 前缀，匿名只读、不触发模型调用；所有列表、事件、报告和媒体都经过同一公开投影与撤回/仅摘要规则，支持弱 ETag/304 与 `Cache-Control` 绝对剩余 TTL，MCP 响应固定 `no-store`。

MySQL 短暂不可用时，公开读若命中 stale/L0 快照仍返回 `200`，同时带
`X-Hotspot-Degraded: stale` 与 `Cache-Control: public, max-age=0, must-revalidate`；
没有可用快照才返回 `503` Problem JSON，且 `Cache-Control: no-store`。数据库恢复后自动回到正常读取，不触发模型调用。

| Controller | 路由 | 主要职责 |
|---|---|---|
| `HotspotV1Controller` | `/api/hotspot/v1/**` | 公开 API v1：items、hot-topics、stories、dailies、weeklies、monthlies、selected snapshot/changes |
| `HotspotFeedController` | `/api/hotspot/feed*.xml` | 精选摘要/全文、全部动态、日报/周报/月报、分类及全文 RSS |
| `HotspotAgentController` | `/api/hotspot/v1/agent/**` | 给 Agent 的 Markdown 说明及 latest/search/hot/story/daily/weekly/monthly |
| `HotspotMcpController` | `/api/hotspot/mcp` | 无状态 Streamable HTTP MCP JSON-RPC 与 7 个只读工具 |
| `HotspotDiscoveryController` | `/api/hotspot/sitemap.xml`、`/sitemaps/{file}`、`/llms.txt`、`/robots.txt`、`/openapi-v1.json`、`/manifest.webmanifest` | 发现文件与站点索引 |
| `HotspotImageProxyController` | `/api/hotspot/img-proxy` | 签名图片代理、Range、撤回与磁盘缓存 |
| `HotspotOgController` | `/api/hotspot/og/**` | 分享图与海报渲染 |

保护测试见 `docs/reference/test-suite-map.md` 的 B3 公开出口补充。

### 热点公开阅读站（AIHOT 移植 B4）

站点 API 前缀 `/api/hotspot/site`，匿名只读、不触发模型调用；所有读取都经过 `HotspotPublicQueryRepository` 的公开投影与撤回/仅摘要规则。查询参数宽松解析、未知参数忽略、含 NUL 返回 400；支持弱 ETag/304 与 `Cache-Control` 绝对剩余 TTL；错误统一 Problem JSON；撤回条目 410、合并事件 308、超末页 307。

| Controller | 路由 | 主要职责 |
|---|---|---|
| `HotspotSiteController` | `/api/hotspot/site/**` | meta、contact、changelog、stats、timeline、pool、items、original、markdown、availability、hot、stories、followups、groups、topics、search suggestions、reports |
| `HotspotFeedbackController` | `POST /api/hotspot/site/feedback` | 匿名反馈提交（multipart）：内容/邮箱/页面链接/截图校验，HMAC 来源限流与封禁，同内容重试幂等，返回 `201 {"id":...}` |

搜索使用 `hotspot_search_document` 的 MySQL FULLTEXT ngram 索引：标题 ×3、摘要 ×2、正文 ×1 加权，站点池 `tab=time` 只搜标题/摘要并按时间排序，`tab=relevance` 与 API v1 搜标题/摘要/正文并按加权相关度排序；`HotspotSearchService` 限制 4 并发 + 8 排队，超限返回 `503` + `Retry-After`。

反馈提交按 `(IP, UA 家族)` 的 HMAC（`source_hash` 24 位，原 IP 不落库）与网络 HMAC 共享限流：不同来源每小时最多 3 条、最多 20 次尝试；超限自动封禁 1 小时并返回 `429 + Retry-After`，永久封禁返回 `403`；截图按文件头识别 PNG/JPEG/WebP/GIF、最大 8 MiB 且必须可完整解码；错误统一 Problem JSON 且 `Cache-Control: no-store`。

前端公开页面注册在 `/hotspot/**`（`/hotspot` 首页、`/hotspot/all`、`/hotspot/items/:id`、`/hotspot/items/:id/original`、`/hotspot/hot`、`/hotspot/stories`、`/hotspot/story/:publicId`、`/hotspot/daily|weekly|monthly`、`/hotspot/topics`、`/hotspot/about|terms|privacy|changelog|more`），不放入登录守卫。

保护测试见 `docs/reference/test-suite-map.md` 的 B4 公开阅读站补充。

Phase 9 汇总回归见 `SecurityHardeningTest`（SSRF 内网拦截、XSS 清洗、图片代理签名、ingest 令牌与限流、MCP Host/Origin、后台鉴权、反馈截图限制）与 `PublicContractsTest`（v1 与站点 API 的参数校验、游标分页、ETag/304、合并 308、撤回 410、405，以及 RSS/Agent Markdown/MCP 撤回一致性），详见 `docs/reference/test-suite-map.md` 的 Phase 9 补充。

### 热点后台管理（AIHOT 移植 B5）

后台接口统一使用 `/api/hotspot/admin/**`，复用现有 JWT 登录态与 `ADMIN` 角色校验：
匿名请求返回 401，非管理员返回 403；成功响应统一包在 Cute-agent `Response<T>` 中。
所有列表查询都有分页上限；写操作要求 `reason`，版本化资源要求 `version`，并在同一
`hotspotTransactionManager` 事务内提交业务写入与 `hotspot_audit_log`。

| Controller | 路由 | 主要职责 |
|---|---|---|
| `HotspotAdminSourceController` | `/api/hotspot/admin/sources/**` | 信源列表/详情、草稿与已存信源试抓、新建、编辑、立即抓取、删除未使用信源 |
| `HotspotAdminRunsController` | `/api/hotspot/admin/runs/overview`、`/jobs/**`、`/workers` | 运行总览、任务分页、失败/死信重试、批量重排队和单进程角色心跳 |
| `HotspotAdminContentController` | `/api/hotspot/admin/content/**` | 内容搜索、全链路、人工字段覆盖、可见性、SEO 与重跑 |
| `HotspotAdminGroupingController` | `/api/hotspot/admin/content/{id}/grouping/**`、`/stories/**` | detach、move、regroup、事件合并和综述重写 |
| `HotspotAdminSettingsController` | `/api/hotspot/admin/settings`、`/budgets/**`、`/notifications/targets/**` | 设置总览、预算、通知目标启停和联系二维码上传 |
| `HotspotAdminModelController` | `/api/hotspot/admin/models/**` | 模型能力/用量总览与按能力切换，只影响新任务 |
| `HotspotAdminEvaluationController` | `/api/hotspot/admin/evaluations/**` | SelectBench 导入、运行列表与逐案例结果查询；启动时可用 `hotspot.evaluation.import-report` 自动导入评测报告 |
| `HotspotAdminFeedbackController` | `/api/hotspot/admin/feedback/**` | 反馈列表、状态/类型/备注更新、封禁/解封、截图读取与无痕删除 |
| `HotspotAdminOperationsController` | `/api/hotspot/admin/operations/status`、`/backup`、`/cleanup`、`/push`、`/push/indexnow`、`/push/baidu` | 运维总览、手动备份/清理、搜索引擎推送开关与触发；写操作要求 `reason` 并写审计 |

人工字段覆盖写入 `hotspot_editorial_override.fields`，再统一重建公开投影、搜索文档和
精选账本；禁止直接改公开投影绕过覆盖表。重跑与重分组以 `(queue, dedupe_key)` 保证同一
`requestId` 不重复入队、不重复触发付费调用：命中已有任务时返回原 `jobId` 和 `reused=true`。
`detach` 清除该资料的事实成员关系并写入 `standalone` 覆盖，自动归组不得重新挂接；
`regroup` 清除 standalone 与自动成员关系，保留人工成员关系。
`operations/push` 把覆盖开关写入 `hotspot_setting`（`discovery.push.indexNowEnabled`、
`discovery.push.baiduPushEnabled`）；IndexNow 指纹水位与百度 `known/day/remain` 保存在
`hotspot_discovery_push_state`，管理员手动触发同样受幂等水位约束。
告警扫描通过 `HotspotDeliveryService` 向通知目标投递：`NOW` 级告警即时发送并按小时节流，
`LATER` 级告警进入运营日报，恢复后发送恢复通知；`alerts.state` 持久化首次发生时间与级别。

后台页面注册在 `/workspace/hotspot/**`（`sources`、`runs`、`content`、`settings`），
由 `RequireAdmin` 校验管理员角色；页面测试见 `ui/src/pages/Hotspot/Admin/Admin.test.tsx`。

保护测试见 `docs/reference/test-suite-map.md` 的 B5 后台管理补充。

### 认证、渠道、浏览器

| Controller | 主要职责 |
|---|---|
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/auth/AuthController.java` | 注册、登录、刷新、登出、me |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/channel/ChannelBindingController.java` | 渠道绑定 |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/BrowserPairingController.java` | 浏览器配对 |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/InternalBrowserRpcController.java` | 内部浏览器 RPC |
| `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/bsk/BskAuthorizeController.java` | BSK 授权 |

## 契约读取规则

cute-tool 管理接口补充：`/v1/sop/*` 见 `docs/reference/sop-workspace-and-recall-contract.md`；MRAG `/documents/*`、`/mrag/sessions/*` 见 `docs/reference/mrag-workspace-contract.md`。

就绪探针补充：`cute-tool/server.py` 的 health 端点返回 `api` / `embedding` / `sandbox` 状态；默认不加载 embedding 模型，`?warmup=true` 才显式预热。Java 侧能力状态见 Actuator health 的 `dataAgentCapability` 组件。

- 路径、方法、入参、出参必须以 Controller 注解和 VO 为准。
- SSE 接口还要看 `AgentStreamResponseVO`、`AgentSessionStreamFrame` 和前端 services。
- 鉴权要求看 `AuthenticationFilter` 与资源 owner 校验，不要只看前端路由。
- 新增 Controller 时，必须更新本表并判断是否需要补 runbook 或 API reference。

## 修改检查清单

- 是否新增 Controller 但未登记？
- 是否改变了鉴权边界？
- 是否新增 SSE 端点但未登记事件协议？
- 是否影响前端 services 或管理页？
- 是否补了 Controller 测试？

## 共享根目录迁移阶段 3（2026-12-29）

- **CLI 桥**：捕获目录为 Home 语义 `.cute/artifacts/<tool>/<captureId>/`，本地只是临时中转；登记上传 Python 即追加一条 `home_change` 日志并删本地中转，`homePath` 是文件身份，不再传 `localPath`，不再发 `emitFileEvent`。bsk `screenshot` 纳入产文件命令（未指定 `--out` 注入捕获目录、已指定尊重路径仍登记），opencli `download` 同理；HostCli diff 只扫当前会话 cwd 子树。
- **直连传输**：附件/Skill 不分大小一律签名票直连 Python，控制与记账过 Java、字节不过 Java、无 Python 回调。前端唯一封装 `uploadFile(file, purpose)` 内部三步：`POST /api/agent/file/transfer/apply` 建 `file_record(pending)` 并签票 → 浏览器 `PUT {transferBase}/v1/home/transfer/upload?ticket=` 直传 staging（500MB 上限、魔数/哈希校验、原子落位）→ `POST /api/agent/file/transfer/confirm` 由 Java 经 Home API 核实哈希后标 `ready`。关页面未确认的 pending 由定时对账补 `ready/expired` 并清 staging 孤儿。Skill zip 在 Python 校验 zip slip/符号链接/压缩炸弹后原子装 `skills/<name>/`；`purpose=skill-parse` 直传解析不安装。旧 multipart 上传与 Skill zip 解析/上传端点已下线。
- **预览契约**：旧 sessionId 公开 URL 已下线。前端相对路径补前缀的唯一前缀是 `/api/agent/workspace/{sessionId}/content?path={homePath}`，该入口要求 preview 票据或登录态，302 到 Python 签名预览 URL；数据里带的 `previewUrl` 是签名 URL。**预览读票不过期**（王指令，2026-12-30）：`preview`/`file_preview` 票不写 `exp`、Python 验票跳过 `exp` 校验，历史已过期的预览链接同样放行；签名、kind、owner 与路径绑定照旧校验，无票/错票仍拒绝，无票无登录返回 401。上传票（一次性消费）与 `file_download` 票保持 900s 过期。`POST /api/agent/file/transfer/preview-url` 仍保留，给无票相对路径换带票 URL。安全口径：预览链接泄露即长期可读所绑文件（只读、只绑单个 owner+homePath 或 requestId+fileName），撤销只能轮换共享密钥（全部票据失效、需重启双端）或删/移文件。
- **file_record / session_state**：`file_record` 管所有用户文件（purpose 区分 attachment/skill/avatar/artifact，服务端生成物直接 `ready`）；已读/CuteUi 目录/技能视图/计划四类会话状态进 `session_state`，装配一条 `loadAll` 查询、轮次结束 upsert，磁盘状态 JSON 与 `.cute/plan.md` 落盘已删，计划以 DB 为准。
- **CodeMode**：六能力走 Home API，单次执行读缓存 + 写缓冲 overlay、成功后批量刷写登记，新增 `readMany({paths})` / `writeMany({files})`；`readCsv` 解析在 Python 只回 rows；`workspaceFile` 源码经 Home API 按需取、按哈希 LRU 缓存。
- **用户技能**：进 Home 归 Python，Java 经 API 读元数据与 `SKILL.md`，`skills_search` / `skill_view` / 提示词索引合并 Home 技能（同名 Home 优先），上传确认后新会话可用。
- **写路径记账**：工具写/edit、CLI 登记、直连落位、CodeMode 刷写各记一条日志；删除进回收站记 delete、重命名记 delete+upsert、外部写由 reconcile 对账记账。
