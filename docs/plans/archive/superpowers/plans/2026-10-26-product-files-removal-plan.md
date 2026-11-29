# 移除 AgentContext.productFiles 兼容层

> 状态：**待审批**（2026-10-26）
> 执行者：由其他 agent 实施。本计划按「可直接执行」标准编写：所有改动点均经代码核实，含文件路径、行号、现状代码、目标代码、验收命令。

---

## 0. 前置风险：一个未定位的 bug（与本计划无关，但需知悉）

排查子 Agent 详情面板「流式卡住、切 tab / 刷新后自动补齐」时，静态读码已确认后端观察链自洽：

- `SubAgentRunner.java:228` open → `:408` close，投影贯穿子 Agent 整个执行区间
- `SessionProjectionRegistry.listLive(childSessionId)` 应能命中
- 命中则 `AgentSessionStreamHub.java:125` 调 `conn.release()`，`live=true`，`offer()` 直接 `sendLocked()`

但**没有证据**区分两种根因：

| 根因 | 判据 |
|---|---|
| A. 连接断开、前端缺重订 | `useSubAgentSession.ts:172-177` 无 `follow_pending` 退避分支；`frameCount > 0` 时 `loadReplayIfNoLiveFrames()` 直接 return |
| B. 连接活着但后端没推 | 前端收到过 `follow_pending`，或 Network 里请求仍 pending |

**判定方法（三选一）**：
1. 复现时看 DevTools → Network：`session/{childSessionId}/stream` 是「挂着」还是「已结束」
2. 看后端日志：`observe attached` / `observe idle` / `observe rejected` 三者之一
3. 前端 `handleMessage` 打印 `packageType`，看是否出现过 `follow_pending`

**本计划不修这个 bug**，仅记录在案。它与 productFiles 移除无依赖，可并行处理。

---

## 1. 设计意图

`ToolArtifactRegistry.java:13` 的注释已宣告方向：

> registry 是生成文件来源的唯一事实来源，**productFiles 仅作为兼容视图维护**。

`AgentContext.productFiles` 与三个既有收敛决策冲突：

1. **与 prompt cache 架构冲突**：`ReactImplAgent.think():80` 注释「system 固定；productFiles/nextStep 不注入（prompt cache）」，而 `BaseAgent:252-258` 仍在把文件块拼进 user 消息前缀。前者是当前决策。
2. **与「一切以工作区文件为准」冲突**：`WorkspaceService.resolveRoot(sessionId)` 是按 sessionId 可重建的纯函数；`productFiles` 是内存 List，父 `AgentContext` 一销毁就丢。
3. **与「子会话身份独立」冲突**：`SubAgentContextFactory:137` 的父拷贝让子 Agent 依赖父的运行时快照。

**目标：`productFiles` 就像没存在过一样。** 字段、setter、拷贝、prompt 拼装、注册参数全部移除。

### 1.1 文件引用的新基准

移除后，所有「Agent 要引用某个文件」的场景统一为两条路径，按输入形态分流：

| Agent 传入 | 路径 | 下游消费点 |
|---|---|---|
| `http(s)://...` 网络图片 URL | HTTP GET → 字节 → base64 data URL → 发给远程 | `ImageGenerationClient.java:672` 的 `http(s)` 分支 |
| 工作区相对路径（`cat.png` / `output/cat.png`） | `Files.readAllBytes` → base64 data URL → 发给远程 | `ImageGenerationClient.java:668` 的 `data:` 分支 |
| `data:image/png;base64,...` | 原样透传 | `:668` |

两条路径最终都汇合到 `LoadedImage`（`ImageGenerationClient.java:663` `loadImageReference`），由 `:967` `toDataUrl` 统一 base64 后发给上游 AI 服务。

**为什么必须转成 data URL**：上游是 OpenAI 兼容的远程服务（`application-dev.yml:241` → `https://www.micuapi.ai`，协议见 `ImageGenerationClient.java:412` `buildJsonRequest(joinUrl(baseUrl, "/v1/chat/completions"), ...)`），参考图在 message content 里只能是 URL 字符串（`:404-405`）：

```json
{"type": "image_url", "image_url": {"url": "..."}}
```

远程服务**无法访问本机文件系统**，所以路径必须在 Java 侧变成内容自包含的形式，data URL 是唯一选择。

**本地文件为什么跳过 HTTP**：原实现（`normalizeReference():714-720`）会把裸文件名拼成 `previewBaseUrl + "/preview/" + requestId + "/" + fileName`，再 `:676` 发一次 HTTP GET 把文件下载回来——为了读同一台机器上的本地文件，绕了「HTTP → 自己的 Tomcat → cute-tool FastAPI → 查 SQLite → 读磁盘 → HTTP 回来」四跳。改为 `Files.readAllBytes` 后一跳直达，同时消除了 preview URL 的 key 语义问题（原 404 的成因）。

**data URL 与 base64 的开销说明**：本地文件会被 base64 编码一次（`toWorkspaceDataUrl`），再被 `decodeDataUrl` 解回来（`:668` 分支），最后 `toDataUrl` 又编码一次发给远程。看起来做了三遍，但 base64 是纯 CPU 操作，相比省掉的 4 跳网络可忽略；且不为省一次 base64 去改 `ImageGenerationClient` 的入参契约（现只吃 URL 字符串）不划算。

**明确的非目标**：本计划**不修改** `ImageGenerationClient` 的任何代码。`normalizeReference` 的裸文件名兜底拼接路径保留（虽然 `ImageGenerationTool` 不再产生裸文件名输入，但该方法是公共下载逻辑，其他调用方仍可能用到）。

---

## 2. 改动清单（已逐处核实）

### A-1 `domain/agent/runtime/agent/AgentContext.java`

| 行 | 现状 | 处置 |
|---|---|---|
| 190 | `List<File> productFiles;` | 删字段 |
| 718 | `.productFiles(copyFiles(productFiles))`（`toBuilder` 内） | 删该行 |
| 742-746 | `ensureProductFiles()` 私有方法 | 删方法 |
| 780 | `toString()` 内 `", productFiles=" + productFiles +` | 删该片段 |
| 653-657 | `registerGeneratedArtifact` 传 `ensureProductFiles()` | 改为不传第三参 |

A-1 第 5 项目标代码：

```java
public ToolArtifactBinding registerGeneratedArtifact(ToolArtifactSource source, File file) {
    // 工具产物登记到唯一 registry；前端可见列表由 ledger/toolCall 绑定派生，
    // 不再另维护会话级兼容文件列表。
    return toolArtifactRegistry.registerGeneratedFile(source, file);
}
```

**同时检查**：删字段后 `copyFiles(List<File>)` 是否还有其他调用方。若无，一并删除。核实：
```bash
grep -rn "copyFiles" --include=*.java .
```

### A-2 `domain/agent/runtime/artifact/ToolArtifactRegistry.java`

| 行 | 现状 | 处置 |
|---|---|---|
| 11 | javadoc「productFiles 仅作为兼容视图维护」 | 删该句 |
| 27-48 | `registerGeneratedFile(source, file, productFiles)` | 签名去掉第三参；删 `addFileIfAbsent(productFiles, file)` 调用；更新 `@param` |
| 93-101 | `addFileIfAbsent(List<File>, File)` | 删方法 |

目标签名：

```java
public synchronized ToolArtifactBinding registerGeneratedFile(ToolArtifactSource source, File file) {
    Objects.requireNonNull(source, "toolArtifactSource must not be null");
    Objects.requireNonNull(file, "file must not be null");
    ToolArtifactBinding binding = ToolArtifactBinding.builder()
        .source(source)
        .file(file)
        .build();
    if (!containsBinding(binding)) {
        bindings.add(binding);
    }
    return binding;
}
```

**保留不动**：`bindings` 核心存储、`findBindingsByToolCallId`、`listVisibleBindings`、`containsBinding`、`sameBinding`。
**检查**：`sameFile()` 若仅被 `addFileIfAbsent` 调用，一并删除（grep 确认）。

### A-3 `domain/agent/runtime/subagent/SubAgentContextFactory.java`

| 行 | 现状 | 处置 |
|---|---|---|
| 137 | `.productFiles(parent.getProductFiles() == null ? new ArrayList<>() : new ArrayList<>(parent.getProductFiles()))` | 删整行 |

删后检查 `java.util.ArrayList` import 是否还有其他使用方。

### A-4 `domain/agent/runtime/agent/BaseAgent.java`

| 行 | 现状 | 处置 |
|---|---|---|
| 252-258 | `if (context != null && context.getProductFiles() != null && ...) { ... userContent = filesBlock + "\n\n" + userContent; }` | 删整段 |

删后确认 `FileUtil` import 是否还有其他使用方；若无，一并删 import。

### A-5 `domain/agent/runtime/util/FileUtil.java`

| 行 | 现状 | 处置 |
|---|---|---|
| 38 | `formatAvailableFilesUserBlock(List<File> files)` | 删方法 |

**删除前提**：全仓 grep 确认唯一调用方是 A-4：
```bash
grep -rn "formatAvailableFilesUserBlock" --include=*.java .
```
预期只剩 `BaseAgent:253`（已删）与测试 `FileUtilAvailableFilesBlockTest`。

### A-6 `domain/agent/runtime/tool/common/CodeInterpreterTool.java`

| 行 | 现状 | 处置 |
|---|---|---|
| 82 | `List<String> fileNames = ctx.getProductFiles().stream().map(File::getFileName).collect(Collectors.toList());` | 改为扫 `workspaceRoot` 顶层 |

目标代码：

```java
List<String> fileNames = listWorkspaceTopLevelFileNames(ctx);
```

新增私有方法（风格对齐同类现有 `private` 方法）：

```java
/**
 * 列出工作区顶层文件名，替代原 productFiles 视图。
 * 目录不存在 / workspaceRoot 未配置时返回空列表（降级，不抛异常）。
 */
private List<String> listWorkspaceTopLevelFileNames(AgentContext ctx) {
    String root = ctx == null ? null : ctx.getWorkspaceRoot();
    if (StringUtils.isBlank(root)) {
        return List.of();
    }
    try {
        Path workspace = Path.of(root.trim());
        if (!Files.isDirectory(workspace)) {
            return List.of();
        }
        try (Stream<Path> entries = Files.list(workspace)) {
            return entries
                    .filter(Files::isRegularFile)
                    .map(path -> path.getFileName().toString())
                    .sorted()
                    .collect(Collectors.toList());
        }
    } catch (Exception e) {
        log.warn("{} list workspace file names failed root={}", ctx.getRequestId(), root, e);
        return List.of();
    }
}
```

**语义说明**：原 `productFiles` 可能含子目录文件（`output/a.png`）。取一层会漏。这是**有意的语义收窄**——code_interpreter 只需知道「有哪些输入文件可用」，深层文件 Agent 可用 `workspace_list` 自行发现。若后续发现需要深层，改 `Files.walk(workspace, 2)`。

**不改 Python 协议**：`CodeInterpreterRequest.fileNames` 字段保持不变。

### A-7 `domain/agent/runtime/tool/common/ImageGenerationTool.java`

本文件改动最大，但**净效果是删除多于新增**：删 8 个方法、1 段三目，新增 2 个方法。

#### A-7-a｜`execute():69-76` — 引用归一入口

现状：

```java
String mode = StringUtils.trimToEmpty(params.get("mode"));
List<String> fileNames = toStringList(params.get("fileNames"));
// 仅在未显式要求文生图时，才兜底复用当前轮图片，避免误伤明确的 images 模式。
if (fileNames.isEmpty() && shouldReuseContextImages(mode)) {
    fileNames = collectContextImageFileNames(context);
} else {
    // Agent 常传裸文件名；先映射到 productFiles 里的可访问 URL，避免按 sessionId 重拼 preview 导致 404。
    fileNames = resolveReferenceList(fileNames, context);
}
List<String> maskFileNames = resolveReferenceList(toStringList(params.get("maskFileNames")), context);
```

改为：

```java
String mode = StringUtils.trimToEmpty(params.get("mode"));
List<String> fileNames = resolveImageReferences(toStringList(params.get("fileNames")), context);
List<String> maskFileNames = resolveImageReferences(toStringList(params.get("maskFileNames")), context);
```

**注意**：`mode` 变量在 `:83` 仍被使用（`.mode(StringUtils.isBlank(mode) ? null : mode)`），不要连带删掉。

#### A-7-b｜新增 `resolveImageReferences` 取代 `resolveReferenceList`

```java
/**
 * 把 Agent 给的图片引用归一为下游可直接消费的字符串，按输入形态分流两条路径。
 * <ul>
 *   <li>{@code http(s)://} 与 {@code data:}：原样透传，由下游 {@code loadImageReference}
 *       的对应分支处理——网络 URL 走 HTTP GET 下载后转 data URL。</li>
 *   <li>其余视为工作区相对路径：{@code Files.readAllBytes} 直读本地字节转 data URL，
 *       跳过 preview URL 那趟自调用 HTTP。</li>
 * </ul>
 * 解析失败（文件不存在 / 路径越界 / 绝对路径）时保留原值，交由下游报出明确错误。
 */
private List<String> resolveImageReferences(List<String> refs, AgentContext context) {
    if (refs == null || refs.isEmpty()) {
        return new ArrayList<>();
    }
    List<String> resolved = new ArrayList<>(refs.size());
    for (String ref : refs) {
        String value = StringUtils.trimToEmpty(ref);
        if (StringUtils.isBlank(value)) {
            continue;
        }
        if (looksLikeDirectUrl(value)) {
            resolved.add(value);
            continue;
        }
        String dataUrl = readWorkspaceImageAsDataUrl(context, value);
        resolved.add(StringUtils.isNotBlank(dataUrl) ? dataUrl : value);
    }
    return resolved;
}
```

#### A-7-c｜新增工作区直读方法

```java
/**
 * 读工作区内图片文件并转 data URL。
 * <p>只接受工作区相对路径：绝对路径、越界路径（含 {@code ../}）一律返回 null，
 * 避免 Agent 借引用读到工作区外的任意文件。相对路径可含子目录（{@code output/cat.png}），
 * 不做 basename 截断。</p>
 */
private String readWorkspaceImageAsDataUrl(AgentContext context, String relativePath) {
    try {
        Path root = resolveWorkspaceRoot(context);
        if (root == null || StringUtils.isBlank(relativePath)) {
            return null;
        }
        Path candidate = Path.of(relativePath.trim());
        if (candidate.isAbsolute()) {
            return null;
        }
        Path file = root.resolve(candidate).normalize();
        if (!file.startsWith(root) || !Files.isRegularFile(file)) {
            return null;
        }
        byte[] bytes = Files.readAllBytes(file);
        String mime = Files.probeContentType(file);
        return "data:" + (StringUtils.isBlank(mime) ? "image/png" : mime) + ";base64,"
                + Base64.getEncoder().encodeToString(bytes);
    } catch (Exception e) {
        log.warn("read workspace image failed sessionId={} path={}",
                context == null ? "unknown" : context.getSessionId(), relativePath, e);
        return null;
    }
}

/** 解析并规范化工作区根；未配置或目录不存在时返回 null。 */
private Path resolveWorkspaceRoot(AgentContext context) {
    if (context == null || StringUtils.isBlank(context.getWorkspaceRoot())) {
        return null;
    }
    Path root = Path.of(context.getWorkspaceRoot().trim()).toAbsolutePath().normalize();
    return Files.isDirectory(root) ? root : null;
}
```

#### A-7-d｜删除清单（「复用会话图片」能力已确认删除）

**用户已确认（2026-10-26）**：删除「复用会话图片」隐式兜底。Agent 要基于已有图片生成，必须显式传 `fileNames`。

| 方法 | 行 | 删除理由 |
|---|---|---|
| `collectContextImageFileNames()` | 146-158 | 依赖 `productFiles`。「复用会话图片」是隐式魔法——Agent 未显式传 `fileNames` 时自动塞入本会话全部图片，与显式 `fileNames` 意图重复；`:70` 那条补丁注释（「避免误伤明确的 images 模式」正是在防它误伤）可一并消失 |
| `shouldReuseContextImages()` | 160-162 | 只被 A-7-a 的三目使用，随之失效 |
| `resolveReferenceList()` | 191-214 | 被 A-7-b 取代 |
| `findProductFileUrl()` | 225-258 | 依赖 `productFiles`，被 A-7-b 取代 |
| `isImageFile(File)` | — | 只被 `collectContextImageFileNames` 使用 |
| `resolveImageReference(File)` | — | 只被 `collectContextImageFileNames` 使用 |
| `basename()` | 261-271 | **grep 确认**：若仅被 `findProductFileUrl` 调用则删。`ImageGenerationClient` 有自己的 `extractFileName`，不依赖这个方法 |
| `isImageFileName(String)` | — | **grep 确认**：删除上述方法后若无调用方则删；否则保留 |

**保留不动**：
- `looksLikeDirectUrl()`（`:216-223`）—— 网络 URL / data URL 透传判据，A-7-b 仍需要
- `resolveOutputFileName()`、`buildFailurePayload()` 等与本次改动无关的方法

#### A-7-e｜import 调整

**新增**：`java.nio.file.Files`、`java.nio.file.Path`、`java.util.Base64`
**删除**：随 A-7-d 失效者（`org.wwz.ai.domain.agent.runtime.dto.File` 若本文件不再使用、`java.util.Arrays` 若仅服务 `isImageFileName` 的扩展名列表、`java.util.Collections` 若仅服务 `collectContextImageFileNames`）

**执行时必须逐个确认**，不要凭本文猜测——以编译器报错与 IDE unused import 提示为准。

#### A-7-f｜下游零改动（重要）

`ImageGenerationClient` **一行都不改**。两条路径由它既有的分支天然承接：

```java
// ImageGenerationClient.java:668  data: 分支（本地文件走这条）
if (normalized.startsWith("data:")) {
    DecodedData decoded = decodeDataUrl(normalized, MAX_INPUT_FILE_BYTES, label);
    validateInputSize(decoded.getBytes(), label);
    return new LoadedImage(label + ".png", decoded.getMimeType(), decoded.getBytes());
}
// ImageGenerationClient.java:672  http(s) 分支（网络 URL 走这条）
if (normalized.startsWith("http://") || normalized.startsWith("https://")) {
    Request request = new Request.Builder().url(normalized).get().build();
    ...
}
```

两者最终都产出 `LoadedImage`，由 `:967` `toDataUrl` 统一 base64 后发给上游。大小限制沿用已有 `MAX_INPUT_FILE_BYTES`（`:51`，4MB），**非新增限制**。

`normalizeReference():714-720` 的裸文件名兜底拼接路径**保留**——虽然 `ImageGenerationTool` 不再产生裸文件名输入，但该方法是公共下载逻辑。

### A-8 测试改动

| 测试 | 现状 | 处置 |
|---|---|---|
| `app/test/.../domain/FileUtilAvailableFilesBlockTest.java` | 8 个用例测 `formatAvailableFilesUserBlock` | **删整个文件**（被测方法已删） |
| `app/test/.../spring/ai/AgentToolCollectionFactoryTest.java:556,582` | 直接 `parentContext.getProductFiles().add(...)` | 若用例意图是「子 context 不共享父文件列表」，该断言已无意义 → 删这两条；否则改写为 `registerGeneratedArtifact` 维度 |
| `app/test/.../spring/ai/WorkspaceSessionFileMaterializerTest.java:44` | `productFiles.add(File.builder()...)` | 改为 `registerGeneratedArtifact(...)` 或等价 registry 调用 |

**执行前必须跑**：
```bash
grep -rn "productFiles\|ProductFiles" --include=*.java . | grep -v "/target/"
```
预期改动后零命中。

---

## 3. 验收标准

1. `mvn clean test -DskipTests=false`，与基线一致：`domain 546/0/0`、`app 846/2/35`
   - 基线 6 个失败类均为已知：`ConfigProfileLoadingTest`、`DataSourceConfigProfileTest`、`AiClientApiDaoTest`、`AiClientModelDaoTest`、`AiClientToolMcpConfigDaoTest`（需真实 MySQL）、`DeepSearchBuilderCompatibilityTest`
2. `grep -rn "productFiles\|ProductFiles" --include=*.java .` 零命中
3. `mvn clean install -DskipTests` 全模块 SUCCESS
4. **CodeInterpreterTool**：workspaceRoot 含 2 文件 + 1 目录时，`fileNames` 只含那 2 个文件名且有序
5. **CodeInterpreterTool**：`workspaceRoot` 为 null / 目录不存在时返回空列表，不抛异常
6. **ImageGenerationTool｜本地文件路径**：相对路径 `cat.png` → 返回 `data:image/png;base64,` 前缀
7. **ImageGenerationTool｜子目录保留**：相对路径 `output/cat.png` → data URL 内容应是 `output/cat.png` 那个文件，**不是**根下的 `cat.png`（回归防 basename 截断）
8. **ImageGenerationTool｜路径穿越防护**：`../../etc/passwd` 与 `/etc/passwd` 均走不到本地读取（前者 `startsWith` 拦下，后者 `isAbsolute` 拦下），最终保留原值交给下游
9. **ImageGenerationTool｜网络 URL 透传**：`https://example.com/a.png` 与 `data:image/png;base64,xxx` 均原样返回，不进本地读取分支
10. **ImageGenerationTool｜解析失败降级**：工作区内不存在的 `missing.png` → 保留原值 `missing.png`（由下游报错，不静默吞掉）
11. **ImageGenerationClient 零改动**：`git diff --stat Cute-agent-infrastructure` 不含 `ImageGenerationClient.java`

---

## 4. 决策记录（2026-10-26 已全部确认）

| # | 决策 | 结论 |
|---|---|---|
| 1 | `FileUtil.formatAvailableFilesUserBlock` 是否连带删除？ | **删**（唯一调用方是 A-4 将删的代码） |
| 2 | `AgentToolCollectionFactoryTest:556/582` 两条父子文件隔离用例？ | **删除**（断言语义已消失） |
| 3 | `CodeInterpreterTool` 的 `fileNames` 只取一层？ | **接受**（深层文件由 `workspace_list` 覆盖） |
| 4 | 「复用会话图片」隐式兜底是否删除？ | **删**。Agent 要基于已有图片生成必须显式传 `fileNames` |

---

## 5. 遗留问题（本计划不含，需后续专题）

本轮对话识别出「子会话作为一等公民」的缺口。判断标准：**凡描述会话身份的字段，必须能仅凭 sessionId 重建，禁止从父的运行时快照继承。**

| # | 问题 | 位置 | 严重度 |
|---|---|---|---|
| 1 | `model` / `thinking` / `thinkingEffort` / `agentType` 从父内存拷贝，ledger 无记录 | `SubAgentContextFactory:100-101,123` | 🔴 子会话续跑静默回退默认模型 |
| 2 | `dateInfo` 拷 spawn 那天，永不刷新 | `SubAgentContextFactory:127` | 🟡 模型算错相对时间 |
| 3 | `workspaceRoot` 运行时继承父路径，现算得 `skilloutput/{childSessionId}`，两者分裂 | `SubAgentContextFactory:122` vs `WorkspaceService.resolveRoot` | 🔴 同一子会话两种工作区 |
| 4 | `parent_session_id` 只记一层，无法沿链上溯 | `SubAgentSessionPortAdapter:47` | 🟡 嵌套 3 层以上树形导航断裂 |
| 5 | 子会话缺「发起新 run」入口 | `AgentRunController` 只有 stop/inject | 🔴 「进入子会话自由对话」无路 |
| 6 | 子会话流式卡住 | 见 §0 | 🔴 未定位 |
| 7 | `withBackgroundTasks` 传播多余 | `SubAgentContextFactory:119` | 🟢 无害（子 Agent 工具已被 `SubAgentToolFilter` 剥离，永不读） |
| 8 | 工作记忆侧链挂父 session | `persistSubWorkingMemory` 按父寻址 | 🟡 子会话续跑读不到自身执行内容 |

**建议**：合成独立 spec（如 `027-subagent-first-class-session`），与 §0 的 bug 修复一起规划。

---

## 6. 已取消的备选方案（记录决策依据）

原计划包含「preview URL 由 requestId 寻址改为 sessionId 寻址」任务，**已取消**。

**取消理由**：该任务要解决的是「裸文件名拼出的 preview URL 跨 run 404」。但根因是那次 HTTP 往返本身多余——`ImageGenerationClient.loadImageReference():672-690` 拿到 URL 后只是下载再转 data URL，而文件本来就在本地工作区。本地文件改为 `Files.readAllBytes` 直读后：

- 不依赖 preview URL 的 key 语义（404 从根源消失）
- 零网络往返（省掉「HTTP → 自己的 Tomcat → cute-tool FastAPI → 查 SQLite → 读磁盘 → HTTP 回来」四跳）
- 改动只在 `ImageGenerationTool`，不涉及 Python 侧与数据库迁移
- 不需要 `file_id` 算法改动，因此没有存量数据失联风险

**保留的两条路径**（见 §1.1）：网络 URL 仍走 HTTP GET 下载（Agent 可传任意网上图片），本地相对路径走直读。`ImageGenerationClient` 零改动，两个分支由它既有的 `:668` / `:672` 天然承接。

**保留的兜底**：`ImageGenerationClient.normalizeReference():714-720` 的裸文件名拼 preview URL 逻辑不动——虽然 `ImageGenerationTool` 不再产生裸文件名输入，但该方法是公共下载逻辑。
