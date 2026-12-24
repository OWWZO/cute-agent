# Contract: Outbound Dispatch

**位置**：`Cute-agent-case/src/main/java/org/wwz/ai/application/agent/channel/`
**职责**：把 `AgentStreamProjection` 的帧流转换为一次平台出站。**零修改现有主链路**。

## 1. 挂载契约

### 1.1 主路径：`AgentStreamProjection.addDownstream`

```java
// ChannelObserverAttacher
public void attach(String sessionId, String requestId, ChannelTarget target) {
    aggregator = new ChannelFrameAggregator(requestId, target, adapter, artifactResolver);
    replyRegistry.track(requestId, target);

    List<AgentStreamProjection> live = sessionProjectionRegistry.listLive(sessionId);
    if (live.isEmpty()) {
        ledgerFallback(requestId, target);
        return;
    }
    for (AgentStreamProjection projection : live) {
        projection.addDownstream(aggregator, 0L);   // 从 0 开始，补发全部缓冲帧
    }
}
```

**为什么 `lastEventSeq = 0`**：`addDownstream` 会 `replayBufferedFrames(next, lastEventSeq, wasClosed)` 补发缓冲帧（`AgentStreamProjection.java:119`）。从 0 开始保证不丢任何帧。代价是重复处理，但 `ChannelFrameFilter` 只认 `result + finished`，重复帧是幂等的（见 §2.3）。

### 1.2 依赖的 `addDownstream` 既有语义（已核对）

| 语义 | 位置 | 对 IM 的意义 |
|---|---|---|
| 补发缓冲帧 | `:119` | attach 晚于 run 开始时不丢终帧 |
| 投影已关闭时自动 `complete()` | `:120-122` | run 已结束但投影还在 registry 时能正常收尾 |
| `onAbort` 自动摘除观察者 | `:432-455` | aggregator 若被标记 aborted 不会泄漏 |
| `ObserverSink` 与 SSE 观察者并列 | `:113` | 不影响 SSE 主链路 |

### 1.3 兜底路径：Execution Ledger

触发条件：`sessionProjectionRegistry.listLive(sessionId)` 为空。

```java
private void ledgerFallback(String requestId, ChannelTarget target) {
    DialogueRun run = ledgerReadRepo.queryRunByRequestId(requestId);
    if (run == null || !isTerminal(run.getStatus())) {
        log.warn("IM fallback: run not found or not terminal, requestId={}", requestId);
        return;
    }
    String text = run.getFinalSummaryText();
    if (StringUtils.isNotBlank(text)) {
        adapter.pushText(target, text);
    }
    List<ArtifactRecord> artifacts = ledgerReadRepo.queryArtifactsByRunId(run.getId());
    List<ChannelAttachmentRef> refs = toAttachmentRefs(artifacts, requestId);
    String body = StringUtils.isNotBlank(text)
        ? text + ChannelAttachmentFormatter.format(refs)
        : ChannelAttachmentFormatter.format(refs);
    if (StringUtils.isNotBlank(body)) {
        adapter.pushText(target, body);
    }
}
```

**对应 Hermes**：`cron/scheduler.py:1467` 的 live-adapter 优先 / standalone 兜底，逻辑同构。

## 2. 帧过滤契约（`ChannelFrameFilter`，纯函数）

### 2.1 规则

```java
public static boolean shouldDeliver(AgentSessionStreamFrame frame) {
    return frame != null
        && "result".equals(frame.getPackageType())
        && frame.isFinished()
        && StringUtils.isNotBlank(frame.getResponseAll());
}
```

### 2.2 被丢弃的 packageType 及理由

| packageType | 来源 | 丢弃理由 |
|---|---|---|
| `heartbeat` | `AgentStreamProjection.buildHeartbeat` | 心跳，无内容 |
| `follow_idle` | `buildFollowIdle` | 续流空闲提示 |
| `follow_pending` | `buildFollowPending` | 续流退避提示 |
| `tool` / `tool_result` | `BaseAgentStreamEventHandler` | IM 不展示工具卡片 |
| `plan` | 同上 | 计划面板是 Web 专属 UI |
| `agent_stream` | 同上 | 中间轮发言，会与终答重复 |
| `stream_settle` | 同上 | 仅用于关流，不带正文 |

### 2.3 幂等性要求

同一 `requestId` 的终帧可能被投递多次（补发缓冲 + live 推送）。`ChannelFrameAggregator` 必须：

```java
private final AtomicBoolean delivered = new AtomicBoolean(false);

@Override
public void send(Object payload) {
    if (!(payload instanceof AgentSessionStreamFrame frame)) return;
    if (!ChannelFrameFilter.shouldDeliver(frame)) return;
    if (!delivered.compareAndSet(false, true)) return;   // 只发一次
    doDeliver(frame);
}
```

## 3. `ChannelFrameAggregator`

```java
public class ChannelFrameAggregator implements AgentSessionStream {

    private final String requestId;
    private final ChannelTarget target;
    private final ChannelAdapter adapter;
    private final ChannelArtifactResolver artifactResolver;
    private final AtomicBoolean delivered = new AtomicBoolean(false);

    @Override
    public void send(Object payload) { ... }              // §2.3

    @Override
    public void complete() { }                            // 无需动作

    @Override
    public void completeWithError(Throwable t) {
        // run 失败也要告知用户，不能静默
        adapter.pushText(target, "处理失败：" + safeMessage(t));
    }

    @Override
    public boolean isAborted() {
        return false;   // IM 观察者永不自认 abort（否则会被 projection 摘除）
    }
}
```

### 3.1 `isAborted()` 必须恒为 `false`

`AgentStreamProjection.forwardIfLive` 遍历 `liveObservers()` 时用 `!sink.stream.isAborted()` 过滤（`:404-412`）；`wireObserverAbort` 在 abort 时会把 observer 从列表移除（`:436`）。

如果 aggregator 返回 `true`，会被静默摘除，导致回复丢失。**IM 没有「下游断开」的概念**（REST 发送是无状态的），所以恒返回 `false`。

### 3.2 `completeWithError` 必须出站

Hermes 的对应行为：agent 失败时仍向用户投递错误提示（`cron/scheduler.py::_summarize_cron_failure_for_delivery`）。静默失败会让用户以为机器人挂了。

## 4. 出站顺序契约

```
1. 文本（正文）
2. 若文本成功且存在产物 → 追加「📎 附件」段落，作为**同一条消息**发送
```

**不做多次发送**：正文与附件段落拼成一个字符串，一次 `pushText`。理由：QQ 侧多条消息会打断阅读顺序，且多消耗一次被动窗口配额。

```java
String body = frame.getResponseAll();
List<ChannelAttachmentRef> attachments = artifactResolver.resolve(requestId);
if (!attachments.isEmpty()) {
    body = body + "\n\n" + ChannelAttachmentFormatter.format(attachments);
}
ChannelPushResult r = adapter.pushText(target, body);
if (!r.success()) {
    log.warn("IM push failed. requestId={} error={}", requestId, r.error());
}
```

**文本失败时不单独发附件**：用户看到孤立链接无法理解上下文。

## 5. 产物解析（`ChannelArtifactResolver`）

```java
public List<ChannelAttachmentRef> resolve(String requestId) {
    DialogueRun run = ledgerReadRepo.queryRunByRequestId(requestId);
    if (run == null) return List.of();
    return ledgerReadRepo.queryArtifactsByRunId(run.getId()).stream()
        .filter(a -> "output".equals(a.getArtifactRole()))
        .filter(a -> "visible".equals(a.getVisibility()))
        .map(a -> new ChannelAttachmentRef(
            a.getFileName(),
            urlPolicy.toClickableUrl(a.getPreviewUrl(), requestId, a.getFileName())))
        .filter(a -> StringUtils.isNotBlank(a.fileName()))
        .collect(toList());
}
```

**注意**：这里**不过滤** `clickableUrl` 为空的行——空串表示「链接不可用」，仍然要展示文件名（见 §9.2）。

### 5.1 为什么不用 `MEDIA:` 文本协议

Hermes 用 `MEDIA:/path/x.png` 标签是因为它的 agent 输出只有纯文本流。本项目产物是结构化的：

- `ai_agent_artifact` 表有 `download_url` / `preview_url` / `mime_type` / `visibility` / `artifact_role`
- `SummaryReplayResultResolver.resolve` 目前返回**空** `fileList` / `artifactRefs`（`SummaryReplayResultResolver.java:29`），说明文本里根本没有可靠的产物清单

所以从表查是唯一正确路径。

### 5.2 用 `preview_url` 而不是 `download_url`

| 字段 | 语义 | IM 用途 |
|---|---|---|
| `preview_url` ← `domainUrl` ← `/preview/{id}/{name}` | 浏览器内联预览（`Content-Disposition: inline`） | ✅ 贴链接用这个 |
| `download_url` ← `ossUrl` ← `/download/{id}/{name}` | 强制下载（`attachment`） | ❌ 不用 |

用户要的是「点开看内容」，`download_url` 会触发下载而非预览。

### 5.3 兜底时机

主路径（`result` 帧到达）时 run 可能**尚未**写入 `final_summary_text`（ledger 落库在 `finishRun` 之后）。因此：

- **文本**：优先用 `frame.getResponseAll()`（实时帧，一定有内容）
- **产物**：在文本发出后异步查表，若查不到则延迟重试一次（`+500ms`）

```java
private void deliverArtifactsAsync(String requestId) {
    scheduler.schedule(() -> {
        List<ChannelAttachmentRef> refs = artifactResolver.resolve(requestId);
        // ... 拼段落后 pushText
    }, 500, MILLISECONDS);
}
```

> **实现注意**：异步补发意味着可能发出**第二条**消息。这与 §4「一次发送」冲突。实际策略：先同步查一次（大概率已有），查不到才异步补发。补发时只发附件段落，不带正文。

## 6. `ChannelReplyRegistry`

```java
@Component
public class ChannelReplyRegistry {
    private final ConcurrentHashMap<String, Entry> byRequestId = new ConcurrentHashMap<>();

    record Entry(ChannelTarget target, Instant expiresAt) {}

    public void track(String requestId, ChannelTarget target, Duration ttl) { ... }
    public Optional<ChannelTarget> lookup(String requestId) { ... }
    // 定时清理：每 60s 扫一次过期项
}
```

**TTL**：`ReplyWindow.ttl * 2`。理由：run 可能长时间运行，target 需要在窗口关闭后仍保留（用于 WARN 日志与降级提示）。

**内存上限**：`10_000` 条，超限按 `expiresAt` 最旧淘汰。

## 7. 并发同会话

`submitAgentQuery` 内部 `activeAgentRunRegistry.begin` 抛 `AgentConcurrentRunException` 时：

```java
catch (AgentConcurrentRunException e) {
    adapter.pushText(target, "上一条消息还在处理中，请稍候再试");
    return;   // 不落 run，不挂观察者
}
```

不做消息排队：QQ 用户会自己重发，排队会让上下文时序混乱。

## 8. 观察者挂载失败隔离

```java
try {
    projection.addDownstream(aggregator, 0L);
} catch (Exception e) {
    log.warn("IM observer attach failed, falling back to ledger. requestId={}", requestId, e);
    ledgerFallback(requestId, target);
}
```

**绝不向上抛**：IM 挂载失败不能影响 SSE 主链路（`submitAgentQuery` 已经返回，异常会冒泡到调用方）。

## 9. 附件链接组装

### 9.1 URL 来源与转换

`ai_agent_artifact.preview_url` 由 cute-tool 生成（`cute-tool/cute_tool/db/file_table_op.py:233`）：

```python
f"{os.getenv('FILE_SERVER_URL')}/preview/{requestId}/{fileName}"
```

`FILE_SERVER_URL` 的取值决定 URL 是否可直接投递给 QQ 用户：

| 环境 | `FILE_SERVER_URL` | DB 中的 `preview_url` | `toClickableUrl` 结果 |
|---|---|---|---|
| 生产（docker-compose） | `${PUBLIC_TOOL_URL}/v1/file_tool` = `https://域名/tool/v1/file_tool` | `https://域名/tool/v1/file_tool/preview/...` | **透传**（已是公网） |
| 本地开发 | `http://127.0.0.1:1601/v1/file_tool` | `http://127.0.0.1:1601/v1/file_tool/preview/...` | **空串**（不可达） |
| 本地 + 内网穿透 | 同本地 | 同本地 | **重建**为 `{publicBaseUrl}/v1/file_tool/preview/...` |

### 9.2 格式化契约（`ChannelAttachmentFormatter`）

**有链接**：

```
📎 附件
1. sales_chart.png
   https://域名/tool/v1/file_tool/preview/im-xxx/sales_chart.png
2. report.pdf
   https://域名/tool/v1/file_tool/preview/im-xxx/report.pdf
```

**链接不可用**（本地开发）：

```
📎 附件
1. sales_chart.png（当前环境文件链接不可用）
2. report.pdf（当前环境文件链接不可用）
```

**规则**：

| # | 规则 |
|---|---|
| F1 | 段落以 `\n\n📎 附件\n` 开头，与正文之间空一行 |
| F2 | 每条格式 `{序号}. {fileName}`，序号从 1 开始 |
| F3 | 有链接时，URL 另起一行缩进 3 空格（QQ 会自动识别为可点击链接） |
| F4 | 无链接时，文件名后追加 `（当前环境文件链接不可用）` |
| F5 | 文件名为空时跳过该条，不产生空行 |
| F6 | 列表为空时**不输出**整个段落（不留空的「📎 附件」标题） |
| F7 | URL 中的路径段 MUST 做 URL 编码（文件名可能含中文/空格） |

### 9.3 不可达判定（`ChannelUrlPolicy.isUnreachable`）

| 模式 | 例子 | 判定 |
|---|---|---|
| 回环 IPv4 | `127.0.0.1`、`127.*` | 不可达 |
| 回环主机名 | `localhost`、`localhost.localdomain` | 不可达 |
| IPv6 回环 | `[::1]` | 不可达 |
| 私网 A | `10.*` | 不可达 |
| 私网 B | `172.16.*` ~ `172.31.*` | 不可达 |
| 私网 C | `192.168.*` | 不可达 |
| 容器主机名 | `cute-tool`、`cute-sandbox`、`host.docker.internal`（无点单段） | 不可达 |
| 无 scheme 相对路径 | `/v1/file_tool/...` | 不可达 |
| 公网 IP / 域名 | `https://example.com/...` | 可达 |

**判定必须在 URL 解析后对 `host` 做**，不能对整串做字符串匹配（避免 `https://example.com/127.0.0.1` 误判）。

### 9.4 配置项

```yaml
cute:
  channel:
    # 产物链接对外基地址。留空 = 透传 DB 中的 preview_url（生产推荐）。
    # 本地开发或内网穿透时填对外地址，例如 https://xxx.ngrok.io/tool
    public-base-url: ""
```

**重建时的拼接规则**（与前端 `buildFilePreviewUrlForBrowser` 对齐，`ui/src/utils/fileUrl.ts:26-38`）：

```
{publicBaseUrl}/v1/file_tool/preview/{urlEncode(requestId)}/{urlEncodePath(fileName)}
```

`urlEncodePath` 按 `/` 切段后逐段 `encodeURIComponent` 再拼回，保留相对目录结构（与 `fileUrl.ts:33-37` 一致）。

### 9.5 与前端的一致性要求

同一个文件，Web UI 与 QQ 必须指向同一个预览页。验证方式：

```
Web UI 点击文件名 → 浏览器地址栏
QQ 点击链接       → 浏览器地址栏
两者 path 部分必须完全一致（host 可不同）
```

若不一致，说明 `publicBaseUrl` 配置错误或 `ChannelUrlPolicy` 的重建规则偏离了 `buildFilePreviewUrlForBrowser`。
