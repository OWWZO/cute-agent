---
title: 工作区五文件工具对齐 ZCode 移植计划
type: plan
status: active
owner: wwz
created: 2026-12-21
last_reviewed: 2026-12-21
scope: domain + infrastructure + app + ui + docs
---

# 工作区五文件工具对齐 ZCode 移植计划

> 2026-12-22 核查确认核心已完成，归档。P7 后置项（read 支持 PDF/视频、gitDiff、notebook）经王确认全部去掉，不做。

日期：2026-12-21
改造范围：`Cute-agent-domain`、`Cute-agent-infrastructure`、`Cute-agent-app`、`ui`、`docs`
参考基线：`D:\zcode\zcode\ZCode-main`（2026-12-21 工作区源码快照）
Cute 基线：`master` / `8a8e45de1dd8aa5fcdf6778023dc8bf666117c6a`

> 本计划只定义实施方案，不包含代码修改。
> 它是 `docs/plans/active/2026-12-15-tool-contract-quality-alignment-plan.md` 中 P4 对五个工作区文件工具的聚焦推进；不覆盖、不删除旧计划。

## 0. 一句话结论

把 `workspace_read`、`workspace_write`、`workspace_edit`、`workspace_glob`、`workspace_grep` 做成
**ZCode 五个文件工具在 Cute 运行时的等价移植**：

- 工具名继续使用 Cute 的 `workspace_*` snake_case；
- 入参字段名、必填/可选、默认值、类型与 ZCode 一致；
- 出参结构和核心行为与 ZCode 一致；
- 模型可见文本、错误分类和修正提示与 ZCode 对齐；
- 保留 Cute 的工作区安全边界、账本协议与历史回放能力（历史回放只读新结构）；
- 不做旧参数双轨，不保留 `path/start_line/line_count/regex/case_sensitive` 等旧入参入口；
- 不处理全局 `{ok, tool, data, error}` envelope 统一，也不改 `session_search`、`TaskStop`、`image_generation_tool` 等无关工具。

## 1. 目标与非目标

### 1.1 五个工具映射

| Cute 工具 | ZCode 对应工具 | 说明 |
|---|---|---|
| `workspace_read` | `Read` | 本轮完成文本、图片基础能力；视频、PDF 与 notebook 仅保留契约并后置 |
| `workspace_write` | `Write` | 新建/整文件覆盖；先读后写、原子写、结构化 diff |
| `workspace_edit` | `Edit` | 局部替换；先读后编辑、8 级匹配、结构化 diff |
| `workspace_glob` | `Glob` | 按模式查找文件；mtime 排序、VCS 跳过、brace 展开 |
| `workspace_grep` | `Grep` | ripgrep 语义内容搜索；打包原生 rg 主引擎 + 完整 Java fallback |

### 1.2 必须遵守的决定

1. **保留工具名**：不把 `workspace_read` 改成 `Read`，也不把五个工具改成 PascalCase。
   名称对齐不在本次范围，入参字段和运行时行为对齐才是本次目标。
2. **入参只保留 ZCode 一套**：
   - `workspace_read`：`file_path`、`offset`、`limit`、`pages`（`pages` 随 P7 的 `supportsPdf` 动态暴露，本轮不出现）
   - `workspace_write`：`file_path`、`content`
   - `workspace_edit`：`file_path`、`old_string`、`new_string`、`replace_all`
   - `workspace_glob`：`pattern`、`path`
   - `workspace_grep`：`pattern`、`path`、`glob`、`output_mode`、`-A`、`-B`、`-C`、`context`、`-n`、`-i`、`-o`、`type`、`head_limit`、`offset`、`multiline`
   旧字段不再作为别名存在；所有提示词、测试、前端目录、文档和调用方在同一批次迁移。
3. **保留 Cute 工作区边界**：
   - `file_path` 支持工作区相对路径与工作区内绝对路径；
   - 读工具额外允许虚拟 `skills/...`；
   - 工作区外绝对路径、越界 `..` 一律拒绝；
   - `workspace_glob` 的 `path` 只能是目录；`workspace_grep` 的 `path` 可以是文件或目录；
   - 输出路径统一为工作区相对 POSIX 路径或 `skills/...`，不把宿主绝对路径喂给模型。
4. **不复制 ZCode 的“任意绝对路径”策略**：
   ZCode `resolveWorkspacePath` 允许工作区外路径；这对 CLI 是产品选择，Cute 的沙箱边界是既有产品约束，必须保留。
5. **输出结构对齐 ZCode，但不改全局账本协议**：
   - 工具成功 `llmData` 的业务字段按 ZCode output schema 产出；
   - Cute 现有的 `okData` 仍在账本保留 `tool + ok`；
   - 模型通道继续由现有 `ToolObservationSerializer` 剥离系统注入的 `tool/ok`；
   - 失败仍走 Cute 现有失败载荷，只把 `errorCode`、`message`、`suggestion` 对齐 ZCode 语义。
6. **不做旧结构兼容，直接迁移到新结构**：
   删除 `ToolDisplayProjector` 和前端对旧 `path/startLine/lineCount/matches/diff` 的读取分支；
   历史回放直接读新 `filePath/content/structuredPatch/filenames` 等 ZCode 结构；
   已有会话里的旧工具输出和旧 `diff` 数据一次性改写为 `structuredPatch` 新形式；旧入参仍不保留。
7. **以 ZCode 当前源码实际行为为准，不靠猜测补功能**：
   ZCode `Read` 契约声明了 `notebook`，但当前 handler 没有 `.ipynb` 解析分支；`.ipynb` 实际按普通文件读取，`Edit` 会拒绝编辑 `.ipynb`。本次只对齐实际行为，不承诺实现 notebook 解析。

### 1.3 本轮确认取舍（2026-12-21）

按用户确认的产品价值排序，本计划分成“本轮必做”和“后置能力”两段；后置项未完成前，只能称为“核心文件工具对齐”，不能宣称五工具全量对齐。

**本轮必做**

1. `workspace_read` 文本、`workspace_write`、`workspace_edit`、`workspace_glob` 的核心逻辑。
2. `workspace_grep` 主引擎：随应用打包平台对应的原生 ripgrep，不依赖用户 PATH 或 Codex 环境的 `rg`。
3. `workspace_grep` 常规参数：`glob`、`output_mode`、`-i`、`-n`、`-o`、上下文、分页、`multiline` 等，按 ZCode 语义映射。
4. `workspace_grep` 的完整 JavaScript fallback：**不砍成最小降级**，按 ZCode `searchTextWithJavaScript` 的候选收集、过滤、搜索、计数、分页和排序逻辑完整移植到 Java。
5. 图片基础能力：20MB 输入、5MB base64、PNG/JPEG/GIF/WebP 读取，预算内原图透传，以及图片媒体块投递；本轮不做自动压缩、缩放或重编码，超限明确失败。
6. 前端适配与历史数据迁移：前端适配新字段和新 `structuredPatch` 的展示投影；删除旧结构读取兼容；旧 `diff` / 旧工具结果一次性迁移成新形式。

**按推荐简化，不追求“同款库”**

1. **结构化 diff**：引入 Java diff 库（首选 `java-diff-utils`，实施时锁定坐标和版本）输出 `structuredPatch` / `DiffHunk[]`；`UnifiedDiffBuilder` 的旧 diff 算法退役，不再保留两套 diff；不移植 npm `diff` 的内部算法，不把 hunk 切分细节作为跨实现逐字一致标准，差异仅影响展示时接受。
2. **文本编码**：使用 JDK `Charset` 处理 UTF-8、UTF-16LE、GB2312、GBK、GB18030，保留原有编码与换行；不引入 `iconv-lite`，不维护冷门编码检测表和所有编码别名。
3. **图片处理**：不做自动缩放、重编码和有损压缩；只用 JDK 图像能力读取尺寸元数据并校验格式，预算内原图字节透传；超限明确失败并提示裁剪/压缩。不引入 Jimp、Node sidecar 或 GraalJS。
4. **Grep `type` 映射**：完整移植 ZCode `TYPE_EXTENSION_MAP`（约 20 项，含 `c/cpp/csharp/css/html/json/markdown/md/sh/tsx/txt/yaml` 等）；未知类型沿用 ZCode 的 `.type` / `*.type` / `**/*.type` 回退语义。

**后置，不阻塞本轮验收**

1. PDF 与 Poppler：本轮不打包 `pdfinfo` / `pdftoppm`，不实现 PDF 原生/分页读取。
2. 视频读取与 `VideoBlock` 传输。
3. notebook 解析。
4. `gitDiff`、`perf` 等可选字段。
5. 冷门图片格式（TIFF/BMP、动图逐帧优化等）、WebP 重编码和后续可能需要的保守压缩策略。
6. 冷门编码检测表与编码别名。

### 1.4 与 ZCode 的有意差异

这些差异必须在实现文档和工具描述中明说，不能伪装成“完全一样”：

| 项 | ZCode | Cute 本计划 |
|---|---|---|
| 工具名 | `Read` / `Write` / `Edit` / `Glob` / `Grep` | `workspace_read` / `workspace_write` / `workspace_edit` / `workspace_glob` / `workspace_grep` |
| 路径权限 | 允许工作区外绝对路径 | 只允许工作区根及可读 skill 根；越界拒绝 |
| 输出路径值 | 多为绝对路径或相对 working directory | 统一为工作区相对 POSIX 路径或 `skills/...` |
| 图片编码 | Jimp 按预算缩放/压缩，WebP passthrough | 本轮不自动缩放/压缩/重编码；PNG/JPEG/GIF/WebP 预算内原图透传，超限失败 |
| 结构化 diff | npm `diff` 生成 hunk | 引入 Java diff 库生成 `structuredPatch`；保留结构和上下文行数，不要求 hunk 切分逐字一致 |
| 文本编码 | `iconv-lite` 检测 UTF-8/UTF-16LE/GB 系列 | JDK `Charset` 覆盖同样常见编码；不维护冷门编码表和别名 |
| 图片能力门控 | Read 图片分支直接返回图片媒体块 | Cute 本轮按 `supportsImage` 显式门控，`false` 时明确失败，避免“工具成功但模型不支持图片”的假成功 |
| PDF 依赖 | Poppler `pdfinfo` / `pdftoppm` | 本轮后置；后续实施时再单独确认 Poppler/PDFBox 与许可证 |
| 视频/PDF 模型能力 | ZCode 读取模型 `inputFormat` | 本轮只保证图片媒体块；视频/PDF 后置，未支持时明确失败，不假成功 |
| `gitDiff` / `perf` | Write/Edit 可带 `gitDiff`、`perf` | Cute 无对应 Git 能力时不伪造，字段缺省；`perf` 不进入模型可见输出 |
| 账本与前端 | CLI 会话内结果 | 前端适配新 `structuredPatch` 展示链路；不保留旧 diff 读取兼容，历史旧数据迁移成新结构 |

## 2. 背景与问题

### 2.1 ZCode 参考实现

契约：

- `D:\zcode\zcode\ZCode-main\apps\zcode-cli\packages\contracts\src\tools\read.ts`
- `...\contracts\src\tools\read-pdf.ts`
- `...\contracts\src\tools\write.ts`
- `...\contracts\src\tools\edit.ts`
- `...\contracts\src\tools\glob.ts`
- `...\contracts\src\tools\grep.ts`

实现：

- `...\packages\core\src\tool\handlers\read.ts`
- `...\packages\core\src\tool\handlers\read-text.ts`
- `...\packages\core\src\tool\handlers\read-image.ts`
- `...\packages\core\src\tool\handlers\read-video.ts`
- `...\packages\core\src\tool\handlers\read-pdf.ts`
- `...\packages\core\src\tool\handlers\write.ts`
- `...\packages\core\src\tool\handlers\edit.ts`
- `...\packages\core\src\tool\handlers\glob.ts`
- `...\packages\core\src\tool\handlers\grep.ts`
- `...\packages\core\src\tool\edit-matchers.ts`
- `...\packages\core\src\tool\read-file-state.ts`
- `...\packages\core\src\tool\diff.ts`
- `...\packages\adapters\src\fs\index.ts`
- `...\packages\adapters\src\fs\text-metadata.ts`
- `...\packages\adapters\src\image\jimp-compression.ts`
- `...\packages\adapters\src\pdf\index.ts`

### 2.2 Cute 当前实现

工具实现：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceReadTool.java`
- `.../WorkspaceWriteTool.java`
- `.../WorkspaceEditTool.java`
- `.../WorkspaceGlobTool.java`
- `.../WorkspaceGrepTool.java`
- `.../AbstractWorkspacePathTool.java`
- `.../WorkspacePathGuard.java`
- `.../WorkspaceService.java`
- `.../WorkspaceRuntimeOptions.java`
- `.../WorkspaceFileReadState.java`
- `.../WorkspaceReadStateStore.java`
- `.../UnifiedDiffBuilder.java`

契约与投影：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/contract/ToolOutputSchemas.java`
- `.../contract/ToolInputSchemaValidator.java`
- `.../ToolObservationFormatter.java`
- `.../ToolObservationBudget.java`
- `.../ToolObservationSerializer.java`
- `.../ToolResultPayload.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/display/ToolDisplayProjector.java`
- `Cute-agent-domain/src/test/resources/tool-contract-baseline.json`

多模态传输：

- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/llm/springai/SpringAiMessageMapper.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmModelBinding.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmModelCatalog.java`

### 2.3 已确认的关键缺陷

| 工具 | 当前问题 | ZCode 对照 |
|---|---|---|
| Read | 入参为 `path/start_line/line_count`；只按字符截断；无 token cap、无续读提示；行号格式为 `1 | ...`；read-state 没有 `isPartialView`；图片过大直接失败，不缩放/压缩；PDF/视频会落入文本读取 | `file_path/offset/limit/pages`；25,000 token 估算上限；`truncatedByTokenCap` + `partialViewNotice`；`${n}\t${line}`；图片压缩与视频/PDF 分支 |
| Write | 直接 `Files.writeString(UTF_8)`；无先读后写、无 stale、无原子写、不保留编码和行尾、无 `structuredPatch` | 先读后写；partial/stale 拒绝；临时文件 + rename；保留编码/换行；结构化 diff |
| Edit | 只做精确 `indexOf`；最多单一匹配；stale 只看 mtime 增长；没有 partial 标记；`.ipynb` 不拦截；输出旧字段 | 8 级匹配、宽泛匹配与 `replace_all` 互斥、partial/stale 拒绝、`.ipynb` 拒绝、`structuredPatch` |
| Glob | 扫描预算等于结果上限，容易过早停止；不跳过 VCS 目录；不支持 `{a,b}`；返回相对 `path` 的路径，后续调用断链 | 全量收集再按 mtime 排序；跳过 `.git/.svn/.hg/.bzr/.jj/.sl`；支持 brace；返回工作目录相对路径 |
| Grep | `Files.walk + BufferedReader`；任一行超长或文件超限会 `return true`，目录扫描把这当成截断并退出；无 glob/type/context/output_mode/分页/multiline；无二进制跳过 | ripgrep WASM + Worker；可取消/30 秒超时；完整过滤与分页；非法正则明确 `invalid_pattern` |

## 3. 公共基础改造

### 3.1 路径解析与参数入口

在 `AbstractWorkspacePathTool` / `WorkspaceService` 上收敛一个统一入口，避免五个工具各自从 Map 里猜字段：

- 读工具只接收 `file_path`，写/编辑只接收 `file_path`；
- `workspace_glob` / `workspace_grep` 接收 `path`，缺省为工作区根；
- 统一返回 `ResolvedWorkspacePath { absolutePath, agentVisiblePath, rootKind }`；
- `agentVisiblePath` 固定为工作区相对 POSIX 路径或 `skills/...`；
- 对 `file_path` / `path` 里的通配符、空路径、越界 `..`、工作区外绝对路径给出明确错误与 suggestion；
- 写路径拒绝 symlink 目标，避免临时文件 rename 把写入引到工作区外；
- 工具描述不再写“Never use host absolute paths”这种与实际行为不一致的绝对化表述，改成：
  “优先使用工作区相对路径；工作区内绝对路径可用；工作区外路径拒绝；读工具支持 `skills/...`。”

ZCode 的 `path-policy.ts` 允许工作区外路径，本次**不移植**该策略，只移植路径解析后的工具行为。

### 3.2 Read state v2

将 `WorkspaceFileReadState` 扩展为与 ZCode `ReadFileStateEntry` 等价的最小元数据：

```text
absolutePath
offset              // 缺省语义为 1
limit               // null 表示未提供
mtimeMs
sizeBytes
revisionId          // mtime:<truncated millis>:size:<bytes>
contentHash         // SHA-256，用于无全文时的内容比较
isPartialView       // 仅 token cap 截断为 true
truncatedByTokenCap
sourceTool          // Read / Write / Edit
readAt
```

行为约束：

- 去重 key 为 `(normalizedPath, offset ?? 1, limit ?? "")`，与 ZCode `createReadFileStateKey` 一致；
- `findLatestReadFileStateByPath` 按 `readAt` 取该路径最新一条，供 Write/Edit 做可写基线；
- `offset/limit` 是 range view，不等于 partial view；只有 `truncatedByTokenCap=true` 才标记 `isPartialView=true`；
- Write/Edit 遇到缺失或 `isPartialView=true` 的最新 Read 状态时拒绝，要求重新完整 Read；
- 跨轮 `WorkspaceReadStateStore` 只持久化上述元数据和 hash，不保存正文；
- 状态文件版本升级到 v2。旧 v1 条目不迁移为“可写基线”，首次 Read 后重新建立，避免把历史截断读取误判成完整读取；
- 压缩后清空 read-state 的语义保持不变。

### 3.3 文本编码、换行与原子写

新增共享文本文件编解码组件，按 ZCode `text-metadata.ts` + `atomicWrite` 的行为用 JDK `Charset` 实现，不引入 `iconv-lite`：

- 检测顺序：
  1. UTF-8 BOM；
  2. UTF-16LE BOM；
  3. 二进制判定（含 NUL，或控制字符比例超过 0.3）；
  4. 严格 UTF-8；
  5. 按 `GB2312 -> GBK -> GB18030` 做可回写验证，允许末尾最多 3 字节截断；
  6. 仍失败则返回 unsupported/binary 错误。
- 检测原文件主换行风格：CRLF 数量大于 LF 则 CRLF，否则 LF；
- Write/Edit 写回时保持原编码和原换行风格；
- 本轮只覆盖上述常见编码（UTF-8、UTF-16LE、GB2312、GBK、GB18030），不维护冷门编码检测表或编码别名；无法回写时返回 unsupported；
- 原子写：同目录临时文件 + 写入 + fsync + rename；保留原文件权限；拒绝 symlink；失败清理临时文件；
- 位于 Windows 时处理好 `ATOMIC_MOVE` 不支持时的安全回退，不能退化成直接截断覆盖。

### 3.4 结构化 Diff

ZCode `createStructuredPatch` 输出的 `DiffHunk` 结构为：

```json
{
  "oldStart": 1,
  "oldLines": 3,
  "newStart": 1,
  "newLines": 3,
  "lines": [" context", "-old", "+new"]
}
```

实现方式：

- 引入 Java diff 库（首选 `java-diff-utils`）生成 `DiffHunk[]`；`UnifiedDiffBuilder` 的旧 diff 算法退役，不保留第二套实现；不移植 npm `diff` 的内部算法；
- 上下文行数固定 3，与 ZCode 一致；
- diff 计算有界（ZCode 使用 5 秒 timeout）；超时或过大时返回空数组，不阻塞写入结果；
- `structuredPatch` 的字段、3 行上下文、超时/空数组降级语义必须对齐；hunk 切分 tie-break 允许与 npm `diff` 不同，不作为跨实现逐字 golden；
- 新工具输出只使用 `structuredPatch`；`ToolDisplayProjector` 读取 `structuredPatch` 并转换为现有前端需要的 unified diff 字符串；
- 删除旧会话结果里的 `diff` / `patch` 展示读取分支；历史旧 `diff` 数据一次性迁移为 `structuredPatch` 新形式。

### 3.5 搜索与 Glob 引擎

#### Glob

移植 ZCode `searchFiles`：

- 先完整遍历收集所有匹配项及 mtime，再排序，不再把扫描预算当结果上限；
- 目录遍历跳过 VCS 目录：`.git`、`.svn`、`.hg`、`.bzr`、`.jj`、`.sl`；
- 只返回普通文件，跳过目录与符号链接；
- pattern 规范化：反斜杠转 `/`、去掉开头 `./`；
- 支持 `*`、`**`、`**/`、`?`、`{a,b}`；不额外扩展 ZCode 不支持的 `[]` 字符类；
- pattern 不含 `/` 时同时按 basename 匹配；
- 排序：mtime 降序，mtime 相同按路径升序；
- 结果上限 100；收集完后再切片，`truncated = matches > 100`；
- `numFiles` 是本次返回数量，不是匹配总数；
- 返回路径相对工作区根，不是相对 `path`。

#### Grep

不能继续用当前 `Files.walk + BufferedReader`，需要把搜索实现收敛为可替换的 `WorkspaceTextSearchEngine`：

**主实现：ripgrep**

- 在应用发布物中按平台携带 ripgrep 可执行文件，解压到受控缓存目录并校验 SHA-256；不依赖 PATH 上“碰巧存在”的 rg；
- 不直接复用 Codex/用户环境的 `rg.exe`；
- 通过 `ProcessBuilder` 启动，设置搜索根目录，30 秒超时，取消时 `destroyForcibly`；
- 参考 ZCode `createRipgrepSearchPlan` 的参数：
  - `--no-config --hidden --color never --no-heading --with-filename --max-columns 500`
  - VCS 目录排除：`--glob !.git --glob !**/.git/**` 等六组
  - `multiline`：`-U --multiline-dotall`
  - `-i`、`-o`、context/`-A`/`-B`/`-C`、`--glob` 对应映射
  - `type` 先按内置扩展名表转成 `--glob`，解析结果后再经统一结果过滤器二次校验，不能直接照搬 `--type`
  - `type` 完整移植 ZCode `TYPE_EXTENSION_MAP`（约 20 项，覆盖 `js/ts/py/java/go/rust` 及 `c/cpp/csharp/css/html/json/markdown/md/sh/tsx/txt/yaml`）；未知类型按 ZCode 的 `.type` / `*.type` / `**/*.type` 回退
  - `output_mode=content` 用 `--json`；其他模式用 `-c`
  - 以 `-e <pattern> -- <target>` 结束，避免 pattern 以 `-` 开头被当成选项
- 退出码：
  - 0/1：成功/无匹配；
  - 2：解析为 `grep_invalid_pattern` 或 `grep_invalid_path`，不能退化成笼统 execute failed；
  - 超时：明确 timeout 错误；
  - 取消：明确 cancelled 错误。

**Fallback：Java 搜索实现（完整移植）**

用户已确认不能砍掉 fallback。按 ZCode `searchTextWithJavaScript` 完整移植到 Java，用于 ripgrep 运行时不可用的场景：

- 保留 ZCode 的候选收集、VCS 跳过、`glob`/`type` 过滤、二进制跳过和单文件读取逻辑；
- 支持三种 `output_mode`，以及 context、`-n/-i/-o`、`multiline`、`head_limit/offset`、计数和排序；
- 使用 Java 正则引擎；对 JS RegExp / ripgrep 与 Java 正则的语法差异，做尽可能的兼容转换；无法等价时返回明确提示，不能静默产生不同结果；
- fallback 也必须是完整目录搜索，不得因为单个长行/大文件中断整个目录；
- 主引擎与 fallback 共用结果模型、过滤、分页和模型文本生成；
- 测试必须明确覆盖“主引擎可用”和“强制 fallback”两条路径，并对同一 fixture 对比条目、计数、分页、排序和模型文本。

`WorkspaceGrepTool` 自身不再做文件遍历和正则匹配，只负责：

1. 解析参数与路径；
2. 调用搜索引擎；
3. 把结果映射为 ZCode `GrepOutput`；
4. 生成模型可见文本。

### 3.6 图片模型传输（本轮）与多模态后置

Cute 当前没有模型输入能力字段，`SpringAiMessageMapper` 会把：

- `VideoBlock` 变成 `[video omitted: ...]`；
- `FileBlock` 变成 `[file omitted: ...]`；
- 只有 `ImageBlock` 正常转成 Spring AI `Media`。

本轮只要求图片通道真正可用；PDF/视频能力后置到 P7：

1. 本轮先在模型绑定/模型目录元数据中增加 `supportsImage`：
   - `supportsImage`
   优先在模型配置表增加列并同步 DTO、Mapper、管理台；默认保守为 false，不按模型名字猜测。
   `supportsPdf` / `supportsVideo` 随 P7 一并落，不在本轮为未启用能力做迁移。
2. 每轮执行时把解析后的模型能力放入 `AgentContext`，工具通过 context 读取。
3. `SpringAiMessageMapper` 的图片块必须按现有 `Media` 通道发送；模型 `supportsImage=false` 时 Read 图片明确失败，不返回“工具成功但模型只看到占位文本”的假成功。
4. `ToolObservationBudget` 不能把合法图片（5MB base64）默默替换成占位文本；需要按 Read 图片契约调整媒体预算或明确单工具例外。
5. 本轮不暴露 `pages`，不实现 PDF/视频分支；对 PDF/视频返回明确错误，不能落入 UTF-8 文本读取或假成功。
6. P7 再补 `supportsPdf/supportsVideo`、`FileBlock/VideoBlock` 传输、Poppler/PDFBox 与视频能力。

### 3.7 结果预算与模型可见通道

把五工具的 `ToolContract.resultBudget` 对齐 ZCode：

| 工具 | `maxInlineBytes` | `maxModelBytes` | 策略 |
|---|---:|---:|---|
| `workspace_read` | 256KB | 256KB（文本） | truncate |
| `workspace_write` | 1MB | 100KB | truncate |
| `workspace_edit` | 1MB | 100KB | truncate |
| `workspace_glob` | 100KB | 100KB | artifact |
| `workspace_grep` | 20KB | 20KB | artifact |

同时确认三条通道互不混淆：

- `llmData`：给账本、测试、UI 和调试的结构化业务结果；
- `modelContent`：真正发给模型的文本或媒体块；
- `structuredOutput`：账本侧已有的强类型结果，不因本次结构升级无故改变。

现有 `ToolObservationSerializer` 在模型通道会剥掉 `okData` 注入的 `tool/ok`，账本仍保留。
因此本次不需要改全局 envelope，只要保证 `llmData` 符合 ZCode output schema、`modelContent` 符合 ZCode 模型文本格式。

### 3.8 旧配置与旧入口清理

当前以下配置项只服务这五个工具或与 ZCode 常量冲突：

- `WorkspaceRuntimeOptions.maxReadChars`
- `WorkspaceRuntimeOptions.maxGlobResults`
- `WorkspaceRuntimeOptions.maxGrepMatches`
- `WorkspaceRuntimeOptions.maxWriteChars`
- `WorkspaceRuntimeOptions.maxImageBytes`

实施时先核对引用面，再把五工具改为 ZCode 常量；只保留 `maxListEntries` 给 `workspace_list`。
同步清理 `AiAgentWorkspaceProperties`、`AiAgentSkillProperties`、对应 AutoConfiguration 和配置文档中的失效项，避免界面/文档继续暗示旧限制生效。

## 4. 逐工具契约

### 4.1 `workspace_read` ↔ ZCode `Read`

#### 入参

| 字段 | 类型 | 必填 | 默认 | 约束与说明 |
|---|---|---|---|---|
| `file_path` | string | 是 | — | 工作区相对路径或工作区内绝对路径；读工具允许 `skills/...`；越界拒绝 |
| `offset` | integer | 否 | 从第 1 行开始 | 非负整数，最大安全整数；ZCode 的 `offset` 是起始行，不是零基数组下标 |
| `limit` | integer | 否 | 不设行数上限 | 正整数，最大安全整数；`READ_DEFAULT_MAX_LINES=2000` 只用于工具描述与续读提示 |
| `pages` | string | 否 | — | 仅 PDF 且模型 `supportsPdf=true` 时暴露；1-indexed，支持 `"3"`、`"1-5"`、`"10-20"`，单次最多 20 页 |

注意：ZCode 存在边界行为：显式 `offset=0` 时输出 `startLine` 为 0，而缺省/1 从第 1 行开始。
本计划要求测试按 ZCode 实际结果锁定，不自行“修正”为更直觉的行为；若后续要改，属于明确的新产品决策。

#### 出参 union

**text**

| 字段 | 必填 | 说明 |
|---|---|---|
| `type` | 是 | `"text"` |
| `filePath` | 是 | 工作区可见路径 |
| `content` | 是 | 原始文本内容，不含行号前缀；行号由模型投影添加 |
| `numLines` | 是 | 本次返回行数 |
| `startLine` | 是 | 本次起始行 |
| `totalLines` | 是 | 文件总行数 |
| `sizeBytes` | 否 | 文件大小 |
| `bytesRead` | 否 | 本次读取字节数 |
| `truncated` | 否 | 仅 token cap partial view 为 `true`；普通 `offset/limit` 子集读取为 `false` |
| `truncatedByTokenCap` | 否 | 是否因 25,000 token 估算上限截断 |
| `partialViewNotice` | 否 | 续读提示，包含下一次 `offset` / `limit` |

**image**

`type`、`base64`、`mimeType`（`image/jpeg|png|gif|webp`）、`originalSize`；
可选 `transformedSize`、`resized`、`compressed`、`compressionStrategy`、`dimensions{originalWidth, originalHeight, displayWidth, displayHeight}`。

**video**

`type`、`base64`、`mimeType`（`video/mp4|quicktime|webm|x-matroska|x-m4v|x-msvideo`）、`originalSize`。

**pdf**

`type`、`filePath`、`base64`、`originalSize`、可选 `pages`。

**parts**

`type`、`filePath`、`numParts`、`originalSize`、`pages[]`（每项是 image 输出 + `pageNumber`）。

**file_unchanged**

`type`、`filePath`。

**notebook**

契约保留 `type`、`notebookPath`、`cells[]` 的 union 分支，与 ZCode 输出 schema 一致；
当前 ZCode handler 没有实际解析分支，本次不伪造 notebook 解析结果。

#### 行为与模型可见文本

- 默认整文件读取上限 256KB；显式传 `limit` 时不套整文件 256KB 上限，但仍受 token cap 约束；
- 不设 2000 行硬上限；`READ_DEFAULT_MAX_LINES=2000` 只用于工具描述、续读提示和完整读取建议；
- token 估算上限 25,000；
  - 初始整文件读取超过上限时，二分截取可放入 85% 预算的前缀，设置 `truncatedByTokenCap=true`，生成包含下一 `offset` 的 `partialViewNotice`；
  - 显式范围读取超过上限时直接失败，提示使用更小范围或搜索工具；
- 文本读取把 CRLF 归一化为 LF；模型文本使用 ZCode `cat -n` 风格：`${lineNumber}\t${line}`；
- 空文件、offset 超出总行数均返回带 `<system-reminder>` 的提醒；
- 相同 `(path, offset, limit)` 且非 partial view、mtime+size 未变时返回 `file_unchanged` stub，模型文本为 ZCode 原文：
  `Wasted call — file unchanged since your last Read. Refer to that earlier tool_result instead.`
- 文件不存在时给出当前工作目录及相似文件名建议（同 stem 优先，否则 Levenshtein 距离 <= 3）；
- 拒绝 ZCode 同款不支持二进制扩展名（`.zip/.jar/.exe/.class/.wasm` 等）和阻塞设备路径；
- 图片：
  - 最大原始输入 20MB；
  - 最大 base64 5MB；本轮不套用 2000px 自动缩放目标；
  - 支持 JPEG、PNG、GIF、WebP；GIF 作为图片基础能力回归本轮，不承诺动图逐帧优化；
  - 预算内原图字节透传，不自动缩放、不重编码、不做有损压缩；
  - 超过输入或 base64 上限时明确失败，并提示裁剪/压缩后再读；不自动降到低质量 JPEG；
  - WebP/GIF 在预算内也原样透传；
  - `resized=false`、`compressed=false`、`compressionStrategy="original"`（有该字段时）；尺寸元数据能读取则返回，不因此改变图片字节；
  - 模型可见内容只包含图片媒体块，不把尺寸元数据拼进文本（与 ZCode 一样，元数据留在结构化输出给 UI/调试）。
- 视频（P7 后置，本轮明确拒绝，不落入文本读取）：
  - 最大 30MB，不转码、不压缩；
  - 空视频失败；
  - 模型可见内容是视频媒体块。
- PDF（P7 后置，本轮明确拒绝，不落入文本读取）：
  - 原生 PDF 最大 20MB；超过 10 页必须传 `pages`；
  - 指定 `pages` 的单次上限 20 页；渲染输入上限 100MB；
  - 通过 Poppler `pdfinfo` 获取页数，`pdftoppm -jpeg -r 100 -f ... -l ...` 渲染；
  - PDF 检查超时 10 秒、可用性检查 5 秒、渲染超时 120 秒，外层工具超时至少 150 秒；
  - Poppler 不存在时返回明确配置错误，不退回 UTF-8 文本读取；
  - 模型支持 PDF 但不支持图片时，`pages` 请求失败，提示移除 `pages`。
- 只有文本读取更新 read-state；图片/视频/PDF 分支与 ZCode 一样不写入文本可编辑基线。

### 4.2 `workspace_write` ↔ ZCode `Write`

#### 入参

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `file_path` | string | 是 | 工作区内文件路径；父目录不存在时自动创建 |
| `content` | string | 是 | 要写入的完整内容 |

#### 出参

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `type` | `"create"` \| `"update"` | 是 | 新建或更新 |
| `filePath` | string | 是 | 工作区可见路径 |
| `content` | string | 是 | 写入后的完整内容 |
| `structuredPatch` | `DiffHunk[]` | 是 | 新建时为 `[]`；更新时为完整 diff hunk |
| `originalFile` | string \| null | 是 | 新建为 `null`；更新为原内容 |
| `userModified` | boolean | 否 | Cute 非交互式写入固定 `false` |
| `gitDiff` | object | 否 | 无 Git 集成时不返回，不伪造 |

#### 行为与模型可见文本

- 已存在文件必须先有该文件最新、非 partial 的 Read 状态，否则失败：
  - `errorCode=write_file_not_read`
  - `message=File has not been read yet. Read it first before writing to it.`
- Read 后文件变化则失败：
  - `errorCode=write_file_stale`
  - `message=File has been modified since read, either by the user or by a linter. Read it again before attempting to write it.`
- stale 判定与 ZCode 一致：revisionId 变化、整数毫秒 mtime 前进或 size 改变；若是完整 Read（非 partial，offset<=1 且无 limit）且当前内容与读取时内容 hash 相同，则允许写入，减少 mtime 抖动误报；
- 新建文件不需要预读；
- ZCode 边界：已存在但内容为空的文件，读取得到 `originalFile=""`，handler 的 `if (originalFile)` 为 false，因此输出走 `create` 分支（`type=create`、`originalFile=null`、`structuredPatch=[]`）；仍须满足先读后写/stale 检查。本计划按源码实际行为对齐，不擅自改成 `update`；
- 写入走 3.3 原子写，保留原编码/换行/权限，拒绝 symlink；
- 写入成功后更新 read-state 为整文件、`isPartialView=false`、`sourceTool=Write`；
- 保留 Cute 现有的工作区文件登记/预览刷新副作用；
- 模型可见文本使用 ZCode 原文：
  - create：`File created successfully at: <filePath> (file state is current in your context — no need to Read it back)`
  - update：`The file <filePath> has been updated successfully. (file state is current in your context — no need to Read it back)`
- 不再保留旧的 200,000 字符 `maxWriteChars` 人为限制；超大内容由输出预算/下游限制处理。

### 4.3 `workspace_edit` ↔ ZCode `Edit`

#### 入参

| 字段 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `file_path` | string | 是 | — | 工作区内文件路径 |
| `old_string` | string | 是 | — | 要替换的原文；必须与 `new_string` 不同 |
| `new_string` | string | 是 | — | 替换后的文本；必须与 `old_string` 不同 |
| `replace_all` | boolean | 否 | `false` | 支持语义布尔值：`true/1/yes/y/on` 与 `false/0/no/n/off` |

#### 出参

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `filePath` | string | 是 | 工作区可见路径 |
| `oldString` | string | 是 | 实际匹配到的原文（可能经过匹配策略归一化） |
| `newString` | string | 是 | 实际写入的新文本（可能经过引号风格保留） |
| `originalFile` | string | 是 | 修改前全文 |
| `structuredPatch` | `DiffHunk[]` | 是 | 结构化 diff |
| `userModified` | boolean | 是 | Cute 固定 `false` |
| `replaceAll` | boolean | 是 | 是否全量替换 |
| `matchStrategy` | string | 否 | 命中的匹配策略 |
| `matchCandidateCount` | integer | 否 | 候选位置数量 |
| `gitDiff` | object | 否 | 无 Git 集成时不返回 |

#### 匹配与写回

- 可编辑文件最大 1GB；
- CRLF/LF 先归一化为 LF 做匹配，写回时恢复原文件主换行风格；
- 8 级匹配顺序：
  1. `exact`
  2. `quote_normalized`
  3. `line_number_prefix_stripped`
  4. `escape_normalized`
  5. `unicode_escape_normalized`
  6. `line_trimmed`
  7. `indentation_flexible`
  8. `block_anchor`
- `replace_all=true` 时禁止后三种宽泛策略：`line_trimmed`、`indentation_flexible`、`block_anchor`；
- 各策略候选的唯一性判断与 ZCode 相同：同一个实际文本值可重复，不同值算 ambiguous；
- 非 `replace_all` 时若实际匹配出现多次，返回 `old_string is not unique...`；
- `indentation_flexible` 至少 2 行，`block_anchor` 至少 3 行且中间相似度阈值 0.8；
- `quote_normalized` 命中后保留原文件的弯引号风格；
- 只替换实际匹配文本，保存时原子写、保留编码/换行/权限；
- 文件不存在：
  - `old_string=""`：允许按 ZCode 语义创建新文件并写入 `new_string`；
  - 否则返回 `FILE_NOT_EXIST` 并给出同目录相似文件名建议；
- 文件已存在且 `old_string=""`：文件非空时返回 `FILE_EXISTS_NO_OLD_STRING`；空文件允许写入；
- `.ipynb` 编辑：按 ZCode 顺序，常规替换分支拒绝并返回 `File is a Jupyter Notebook. Use the NotebookEdit to edit this file.`；
- 先读后编辑：
  - 无最新非 partial 的 Read 状态：`FILE_NOT_READ`；
  - 文件 stale：`STALE_FILE`，提示重新 Read；
- 写入后更新 read-state 为整文件、`isPartialView=false`、`sourceTool=Edit`；
- 模型可见文本：
  - 普通编辑：`The file <filePath> has been updated successfully. (file state is current in your context — no need to Read it back)`
  - `replace_all=true`：`The file <filePath> has been updated. All occurrences were successfully replaced. (file state is current in your context — no need to Read it back)`

### 4.4 `workspace_glob` ↔ ZCode `Glob`

#### 入参

| 字段 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `pattern` | string | 是 | — | glob 模式，例如 `**/*.ts`、`src/**/*.{ts,tsx}` |
| `path` | string | 否 | 工作区根 | 搜索目录；必须是目录；工作区相对/工作区内绝对路径 |

#### 出参

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `durationMs` | integer | 是 | 非负耗时 |
| `numFiles` | integer | 是 | 本次返回数量 |
| `filenames` | string[] | 是 | 工作区相对 POSIX 路径或 `skills/...` |
| `truncated` | boolean | 是 | 匹配数是否超过 100 |

#### 行为与模型文本

- 空 pattern：`glob_invalid_pattern`，消息 `Glob pattern must not be empty`；
- `path` 不是目录：`Glob search path must be a directory: <path>`；
- 全量收集后按 mtime 降序、路径升序排序，再取前 100；
- 跳过六个 VCS 目录和符号链接/非普通文件；
- 支持 `{a,b}`；无 `/` 的 pattern 同时按 basename 匹配；
- 模型文本：
  - 无结果：`No files found`
  - 有结果：每行一个文件名
  - 截断：末尾追加 `(Results are truncated. Consider using a more specific path or pattern.)`
- 结果预算：100KB，artifact 策略。

### 4.5 `workspace_grep` ↔ ZCode `Grep`

#### 入参

| 字段 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `pattern` | string | 是 | — | ripgrep 兼容正则 |
| `path` | string | 否 | 工作区根 | 文件或目录；缺省工作区根 |
| `glob` | string | 否 | — | 文件过滤，逗号或空白分隔；含 `{}` 整体保留 |
| `output_mode` | enum | 否 | `files_with_matches` | `content` / `files_with_matches` / `count` |
| `-A` | number | 否 | — | 匹配后上下文行数，仅 content 有意义 |
| `-B` | number | 否 | — | 匹配前上下文行数，仅 content 有意义 |
| `-C` | number | 否 | — | `context` 的别名 |
| `context` | number | 否 | — | 前后上下文行数，仅 content 有意义 |
| `-n` | boolean | 否 | `true` | 显示行号，仅 content 有意义 |
| `-i` | boolean | 否 | `false` | 忽略大小写 |
| `-o` | boolean | 否 | `false` | 只输出匹配片段，仅 content 有意义 |
| `type` | string | 否 | — | 文件类型，如 `js`、`ts`、`py`、`java`、`go`、`rust`；完整覆盖 ZCode 内置类型表 |
| `head_limit` | number | 否 | `250` | 跨所有模式生效；`0` 表示不限制 |
| `offset` | number | 否 | `0` | 先跳过 N 条再应用 limit |
| `multiline` | boolean | 否 | `false` | 多行模式，对应 `-U --multiline-dotall` |

#### 出参

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `mode` | enum | 是 | 实际输出模式 |
| `durationMs` | integer | 是 | 非负耗时 |
| `numFiles` | integer | 是 | 始终为 `result.files.length`：`files_with_matches` 为分页后的返回文件数；`content`/`count` 为全部匹配文件数 |
| `filenames` | string[] | 是 | 仅 `files_with_matches` 返回路径；其余模式为 `[]` |
| `content` | string | 否 | content 模式为匹配行；count 模式为 `path:count` 行 |
| `numLines` | integer | 否 | content 模式返回的条目数 |
| `numMatches` | integer | 否 | 总匹配数或 count 总计 |
| `truncated` | boolean | 是 | 是否被 head_limit 截断 |
| `appliedLimit` | integer | 否 | 仅实际发生截断时返回生效上限 |
| `appliedOffset` | integer | 否 | 仅 `offset > 0` 时返回 |

#### 行为与模型文本

- 空 pattern 或非法正则：明确 `grep_invalid_pattern`，不能是笼统执行失败；
- 路径不存在/既非文件也非目录：`grep_invalid_path`；
- `files` 列表按 mtime 降序、路径升序；`files_with_matches` 输出此顺序，`content`/`count` 的 `entries` 保持搜索引擎输出顺序，不按 mtime 重排；
- `context` 与 `-C` 的优先级按 ZCode：`context ?? -C`；`-B`/`-A` 分别覆盖前/后上下文；
- `type` 先经完整 ZCode 内置扩展名表转成 `--glob` 并在结果解析后二次过滤；未收录类型按 `.type` 回退；
- 主引擎不可用时执行 3.5 的完整 Java fallback；两条路径共享输出模型、过滤和分页语义；
- content 模式：
  - `-n=true`：`path:line:text`
  - `-n=false`：`path:text`
  - `-o=true`：只保留非空匹配片段
- count 模式：`path:count`；
- `head_limit`/`offset` 与 ZCode `applyHeadLimit` 一致：
  - `head_limit=0`：应用 offset 后全返回，`truncated=false`
  - `head_limit` 缺省按 250
  - `appliedLimit` 只在 `truncated=true` 时出现
  - `appliedOffset` 只在 offset>0 时出现
- 模型文本：
  - content：内容或 `No matches found`；有分页信息时追加
    `[Showing results with pagination = limit: X, offset: Y]`
  - count：`path:count` 列表 + 空行 +
    `Found N total occurrences across M files.`，有分页时再加 `with pagination = ...`
  - files_with_matches：无结果 `No files found`；有结果
    `Found N file(s)...` 后逐行列出路径
- 长行/大文件不得中止目录搜索；二进制文件默认跳过；VCS 目录跳过；
- 超时 30 秒，取消/超时返回明确错误；
- 结果预算：20KB，artifact 策略。

## 5. 契约消费面与前端同步

实施时以下文件必须同步修改，不能只改工具类：

1. **输出 schema**
   - `ToolOutputSchemas.workspaceRead/workspaceWrite/workspaceEdit/workspaceGlob/workspaceGrep`
    - 按“逐工具契约”逐字段重写；Read 使用 union，Write/Edit 使用 `structuredPatch`，Glob/Grep 使用新字段。
2. **输入校验与契约基线**
   - `BaseTool#toParams(AgentContext)` 用于 Read 的 `pages` 动态 schema；本轮不暴露 `pages`，P7 才启用；
   - 删除五工具旧 `aliases`；
   - 更新 `ToolInputSchemaValidator` 相关测试；
   - 重新生成 `Cute-agent-domain/src/test/resources/tool-contract-baseline.json`。
3. **模型可见投影**
   - `ToolObservationFormatter` 的 `projectRead/projectWrite/projectEdit/projectGlob/projectGrep` 按 ZCode `formatModelContent` 重写；
   - Read 文本输出行号、`<system-reminder>`、续读提示和 unchanged stub；
   - 本轮图片返回媒体块，不再把元数据混进模型正文；视频/PDF 后置到 P7，未启用时明确失败；
   - Grep/Glob 截断和分页提示按 ZCode 原文；
   - Write/Edit 模型文本使用简洁成功消息，不再输出 diff 文本。
4. **展示投影与前端**
   - `ToolDisplayProjector#fileDiff` 直接读取 `structuredPatch` 并转换成 unified diff 字符串；
   - 删除 `diff` / `patch` 旧读取分支；
   - `ui/src/components/Dialogue/tools/toolMeta.ts`
   - `ui/src/components/Dialogue/tools/toolPreviewSource.ts`
   - `ui/src/components/Dialogue/tools/toolDiff.ts`
   - `ui/src/pages/ToolCatalog/toolCatalog.ts`
   - 前端工具目录示例参数改为 `file_path/offset/limit/old_string/new_string` 等 ZCode 字段。
5. **历史回放与数据迁移**
   - 不保留旧输出兼容读取；
   - 旧工具结果中的 `path/startLine/lineCount/matches/diff/patch` 一次性迁移/改写为 `filePath/content/structuredPatch/filenames` 等新结构；
   - `ConversationHistoryReplayService` 直接按新结构投影，前端只消费新结构。
6. **失败语义**
   - 不给全局失败 envelope 换结构；
   - 在现有 `ToolResultPayload.failureFrom` 的 detail 中保留 ZCode 风格 `errorCode`、`message`、`suggestion`；
   - 保留当前 Cute 失败卡片和账本字段。

## 6. 实施步骤

### P0 · 公共地基与能力前置

目标：先把五工具共同依赖的语义固定下来，避免每个工具各写一套。

1. 新增本轮 ZCode 常量与错误码定义（文本/图片/Write/Edit/Glob/Grep；视频/PDF 常量随 P7）。
2. 扩展 `WorkspaceFileReadState` / `AgentContext` / `WorkspaceReadStateStore` 到 v2。
3. 实现路径解析收敛、工作区边界错误、suggestion 机制。
4. 实现文本编码检测、换行保持、原子写、权限保持、symlink 拒绝。
5. 引入 Java diff 库生成 `DiffHunk[]`；`UnifiedDiffBuilder` 旧 diff 算法退役，unified diff 字符串统一由 `structuredPatch` 转换。
6. 增加 `supportsImage` 模型输入能力元数据及 `AgentContext` 传递；`supportsPdf` / `supportsVideo` 随 P7。
7. 确定 ripgrep 多平台打包/校验/解压方案，建立主引擎与完整 Java fallback 的接口和可用性错误；Poppler 随 P7。

验证：

- 新增编码/换行/原子写/回滚/权限/symlink 单元测试；
- `WorkspacePathSecurityTest`、`AbstractWorkspacePathToolTest` 覆盖允许/拒绝路径；
- Read state key、latest-by-path、partial 语义和 v1 丢弃迁移测试；
- `DiffHunk[]` 结构和由 `structuredPatch` 转换的 unified diff 测试通过；
- `supportsImage=false` 时图片读取明确失败；本轮不暴露 `pages`，不假成功发送视频/PDF。

### P1 · `workspace_read` 文本路径

1. 入参改为 `file_path/offset/limit`，移除旧别名；`pages` 字段设计保留，随 P7 的 `supportsPdf` 动态暴露。
2. 实现默认 256KB、25,000 token 估算、85% partial 目标；不设 2000 行硬上限。
3. 实现 `cat -n` 行号、空文件/越界提示、续读提示、unchanged stub。
4. 实现缺失文件 cwd + 相似文件名建议。
5. 实现不支持二进制扩展名/阻塞设备拒绝。
6. 文本读取写入 read-state v2。

验证：

- `WorkspaceReadToolRelativePathTest`、`WorkspaceReadDedupTest`、`WorkspaceReadStateCrossTurnTest` 迁移并通过；
- 新增 token cap、显式范围超限失败、offset=0 边界、空文件/越界、缺失建议、普通子集读取 `truncated=false` 测试；
- 模型投影输出与 ZCode golden 文本逐字一致（路径值按 Cute 规则除外）。

### P2 · `workspace_write` 与 `workspace_edit`

1. Write 入参改为 `file_path/content`，实现先读后写、stale、partial 拒绝、原子写、编码/换行保持、read-state 刷新。
2. Write 输出改为 `type/filePath/content/structuredPatch/originalFile/userModified`。
3. Edit 入参改为 `file_path/old_string/new_string/replace_all`，移植语义布尔值和 8 级匹配器。
4. Edit 实现 create-by-empty-old_string、`.ipynb` 拒绝、CRLF 归一化、引号风格保持、宽泛匹配限制、原子写和 read-state 刷新。
5. Edit 输出改为 ZCode 结构，移除旧 `path/replacements/charsBefore/charsAfter/diff` 新写入路径。
6. 更新 `WorkspaceFileRegistration` 调用，确保预览树/前端文件事件继续刷新。

验证：

- `WorkspaceEditToolTest`、`WorkspaceWriteSyncTest` 迁移；`UnifiedDiffBuilderTest` 迁移/替换为 Java diff 库的 `structuredPatch` 测试；
- 新增 read-before-write/edit、partial/stale、并发修改、原子失败清理、编码/行尾、symlink、8 策略、ambiguity、`.ipynb`、structuredPatch、已存在空文件走 create 分支测试；
- 确认模型文本为 ZCode 原文，且不把 `diff` 文本拼给模型。

### P3 · `workspace_glob` 与 `workspace_grep`

1. Glob：实现全量收集、VCS 跳过、brace、basename 匹配、mtime 排序、100 上限、工作区相对路径输出、ZCode 模型文本。
2. Grep：接入打包原生 rg 主引擎，补齐全部入参与输出模式、上下文、分页、multiline、type/glob、超时/取消、错误映射；`type` 完整覆盖 ZCode 内置映射表。
3. 完整移植 ZCode `searchTextWithJavaScript` 为 Java fallback，不能只做最小降级，并与主引擎共享结果模型、过滤、分页和模型文本。
4. 删除当前 `Files.walk + BufferedReader` 实现和 `scanBudget` 逻辑。

验证：

- 新增 Glob 排序、VCS、brace、截断、路径相对工作区根测试；
- 新增 Grep 多种 output_mode、`-n/-i/-o`、context、glob/type、multiline、head_limit/offset/0、非法正则、二进制、VCS、超长行/大文件不中断测试；
- 覆盖 ZCode `type` 表全部约 20 项及未知类型 `.type` 回退；
- 主引擎与完整 fallback 对同一 fixture 的 `GrepOutput`、计数、排序、分页和模型文本对比；
- 30 秒超时和取消测试（可用测试覆盖缩短超时值）。

### P4 · `workspace_read` 图片基础与模型图片传输（本轮）

1. 图片：实现 20MB 输入、5MB base64 校验，支持 JPEG/PNG/GIF/WebP，预算内原图透传；不做自动缩放、压缩或重编码，超限明确失败。
2. 更新 `SpringAiMessageMapper`，确保 `ImageBlock` 真正发送，图片不会被降级成省略文本后仍报成功。
3. 更新 `ToolObservationBudget` 图片上限，避免合法图片被静默省略。
4. 本轮对 PDF/视频返回明确错误，不落入文本读取、不暴露 `pages`。

验证：

- 图片格式/大小预算/原图字节透传/GIF/WebP/空文件测试；
- 模型请求体实际包含图片媒体块，而不是占位文本；
- `supportsImage=false`、损坏图片、超预算（含 WebP/大图）的明确失败测试；
- 账本落库大小检查（见“风险、待决策与建议”）。

### P5 · 展示、契约与前端收尾

1. 更新 `ToolOutputSchemas`、输入校验、`tool-contract-baseline.json`。
2. 更新 `ToolObservationFormatter`、`ToolObservationBudget` 和模型文本 golden。
3. 更新 `ToolDisplayProjector` 与前端 `toolMeta/toolPreviewSource/toolDiff/toolCatalog`，适配新 `structuredPatch` 投影和新字段。
4. 迁移历史旧 `diff` / 旧工具结果为新结构，删除旧结构兼容读取，验证历史回放只读新结构。
5. 清理旧 `WorkspaceRuntimeOptions` 字段和相关 properties/AutoConfiguration。

验证：

- `ToolInputSchemaValidatorTest`、`ToolOutputSchemaTest`、`ToolContractCoverageTest`、`ToolDisplayProjectorTest`、`ToolObservationFormatterTest`、`ToolObservationBudgetTest`；
- `ToolObservationEnvelopeStripTest` 证明模型通道不泄露 `tool/ok`、账本保留；
- UI：`toolRegistry.test.ts`、`toolPreviewSource.test.ts`、`toolCatalogModel.test.ts`、`toolCardModel.test.ts`、`toolDiff.test.ts`。

### P6 · 对照验收与文档同步

1. 用同一套临时工作区 fixture 在 ZCode 与 Cute 上跑五工具本轮核心路径，对比结构化输出与模型文本（路径显示规则、图片原图字节/本轮不压缩、diff hunk 切分按 1.4 的差异规则处理）。
2. 全量运行后端/前端相关测试。
3. 更新“文档影响”列出的文档。
4. 跑 `scripts/check-docs.ps1`，确保 `failures: 0`、`broken links: 0`、`broken code anchors: 0`。

### P7 · 后置多模态与扩展项（不阻塞本轮）

目标：保留与 ZCode 全量对齐的后续路线，但不阻塞 P0–P6 核心文件工具交付。P0–P6 完成不代表 P7 完成。

1. **PDF 与 Poppler/PDFBox**：确认部署与许可证方案；实现页数/页范围校验、原生 PDF 与 `pages` 渲染分支、超时、密码/损坏/Poppler 缺失错误；补 `supportsPdf` 与 `FileBlock/Media` 传输。
2. **视频**：实现 30MB、空文件拒绝、base64、`supportsVideo` 与媒体投递；先解决账本/请求体大媒体策略，不能假成功降级成占位文本。
3. **模型能力**：补 `supportsPdf` / `supportsVideo` 的配置表、DTO、Mapper 和管理台字段；`supportsPdf=true` 时动态暴露 `pages`，并按 ZCode 校验 `supportsImage`。
4. **大媒体落账**：确认视频/PDF 是否原样落账；推荐模型通道和实时结果保留 ZCode 字段，账本使用媒体 artifact 引用，前端仍能预览。
5. **低收益扩展**：`gitDiff`、`perf`、冷门图片格式、冷门编码、自动缩放/有损压缩；没有真实需求时继续不做。
6. **notebook**：仍不新增 `.ipynb` 解析器，只保留 ZCode union 契约分支。

## 7. 成功标准与验证方式

### 7.1 现有测试迁移

后端：

- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/security/WorkspacePathSecurityTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/AbstractWorkspacePathToolTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/AgentContextWorkspaceReadStateTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/WorkspaceReadToolDescriptionTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ToolObservationFormatterTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ToolObservationBudgetTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/contract/ToolInputSchemaValidatorTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/factory/ToolOutputSchemaTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/factory/ToolContractCoverageTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/conversation/display/ToolDisplayProjectorTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolObservationEnvelopeStripTest.java`
- `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceFileAccessToolTest.java`
- `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceReadToolRelativePathTest.java`
- `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceReadDedupTest.java`
- `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceReadImageLimitTest.java`
- `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceReadStateCrossTurnTest.java`
- `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceEditToolTest.java`
- `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceWriteSyncTest.java`
- `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/UnifiedDiffBuilderTest.java`（迁移/替换为 `structuredPatch` + Java diff 库测试）

前端：

- `ui/src/components/Dialogue/tools/toolRegistry.test.ts`
- `ui/src/components/Dialogue/tools/toolPreviewSource.test.ts`
- `ui/src/components/Dialogue/tools/toolDiff.test.ts`
- `ui/src/pages/ToolCatalog/toolCatalogModel.test.ts`
- `ui/src/conversation/render/toolCardModel.test.ts`

### 7.2 新增 golden fixture

建议新增 `Cute-agent-domain/src/test/resources/zcode-workspace-tool-parity/`：

- 每个工具一组输入 JSON + 临时文件 fixture + 期望 `llmData` JSON + 期望模型可见文本；
- 期望值从 ZCode 当前实现生成后固化到仓库，测试不依赖外部 ZCode 路径；
- 结构化字段、限制、排序、分页、错误分类和模型文本按 ZCode golden；路径显示规则和 diff hunk tie-break 按 1.4 的有意差异处理；图片只对比预算判定、格式、媒体块和原图字节，不对比 ZCode 的压缩结果；
- 覆盖：
  - Read 文本：普通、空文件、offset/limit、默认无 2000 行硬上限、token cap、ordinary range 的 `truncated=false`、offset=0、unchanged、缺失建议；
  - Read 图片：20MB/5MB 预算、JPEG/PNG/GIF/WebP 原图透传、超限失败；视频/PDF pages 留到 P7 补 golden；
  - Write：create/update、已存在空文件走 create 分支、先读后写、stale、编码/行尾；
  - Edit：8 种策略、ambiguous、replace_all、create-by-empty、`.ipynb`；
  - Glob：排序、VCS、brace、basename、截断；
  - Grep：三个 output_mode、context、-n/-i/-o、glob/type（完整 ZCode 类型表）、multiline、分页、非法正则、二进制、超长行；
  - Grep fallback：主引擎不可用时强制走完整 Java fallback，与主引擎对比同一 fixture 的输出、计数、排序、分页和模型文本。

### 7.3 验收标准

本轮 P0–P6 全部满足才算完成；P7 后置项不计入本轮完成条件：

- 本轮启用路径的模型可见输入 schema 与 ZCode 字段名/必填性/默认值一致（`workspace_read.pages` 随 P7 动态暴露），旧的 `path/start_line/line_count/regex/case_sensitive` 不再出现在 schema 中；
- 本轮五工具核心输出 `llmData` 通过 ZCode 对齐后的 `ToolOutputSchemas`，且与 golden fixture 一致；图片原图字节按透传校验，diff hunk tie-break 按 1.4 例外；
- 模型可见 `modelContent` 与 ZCode golden 一致（仅路径值、图片媒体字节按 1.4 差异归一化）；
- 工作区外路径、越界 `..`、写 symlink 全部拒绝；
- Read 文本截断后一定有续读提示；partial view 不能被 Write/Edit 当成可写基线；
- Write/Edit 已实现原子写、编码/换行保持、Java diff 库单一 `structuredPatch` 路径和 stale 拒绝；
- Glob 不再受扫描预算影响，Grep 不再被单个长行/大文件中断；
- Grep 主引擎和完整 fallback 测试都通过，非法正则不变成笼统失败；`type` 完整 ZCode 类型表覆盖并通过；
- Read 图片预算/格式/原图透传/GIF/WebP/超限失败和 `supportsImage` 传输通过；PDF/视频本轮明确拒绝且不落入文本读取；
- 历史旧 `diff` / 旧工具结果迁移为新结构，历史回放只读新结构并通过；旧读取兼容分支已删除；
- 不改变全局 `{ok, tool, data, error}` 方案，不改无关工具；
- 文档同步完成，`scripts/check-docs.ps1` 通过；未完成 P7 前不得对外宣称五工具全量对齐。

### 7.4 验证命令

```powershell
# 后端 domain 回归
mvn test -pl Cute-agent-domain -am -DskipTests=false

# 后端 app/工具集成回归
mvn test -pl Cute-agent-app -DskipTests=false

# 聚焦五工具相关测试时可先跑
mvn test -pl Cute-agent-app -Dtest='Workspace*Test,*Diff*Test,ToolObservation*Test' -DskipTests=false

# 前端
cd ui
pnpm test
pnpm lint

# 文档检查
cd ..
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

## 8. 风险、待决策与建议

### 8.1 实施前必须定案

1. **ripgrep 分发（已定案）**
   - 随应用携带多平台 ripgrep 可执行文件，固定版本、SHA-256 校验后解压执行；不依赖 PATH，也不复用 Codex/用户环境的 `rg.exe`。
   - Java fallback 必须完整移植 ZCode `searchTextWithJavaScript`，不能退化成只支持 `files_with_matches` 的最小降级。
   - 风险：包体积、各平台二进制、许可证声明；Java 正则与 JS RegExp / ripgrep 的语法差异必须显式提示，不能静默返回不同匹配。
2. **Poppler 分发与许可证（P7 后置）**
   - 本轮不打包 Poppler，也不实现 PDF 读取；
   - P7 再决定：打包 Poppler（先确认 GPL/许可证与跨平台发布），或引入 Apache 2.0 的 Java PDF 库实现 `PdfDocumentPort` 并登记渲染差异。
3. **模型能力元数据来源**
   - 本轮只落 `supports_image`，默认 false；`supports_pdf/supports_video` 随 P7；
   - 不按模型名称硬编码猜测；
   - 需要同步模型管理台、DTO、数据库迁移和文档。
4. **大媒体结果是否原样落账**
   - 本轮只涉及图片（最大 5MB base64），`ToolObservationBudget` 不得把合法图片静默替换成占位文本；
   - 视频（30MB，约 40MB base64）和 PDF 多页结果属于 P7；届时模型通道/实时结果保留 ZCode 字段，账本/历史回放优先用媒体 artifact 引用，前端仍能预览；
   - 该账本策略需要明确是否属于协议变更；若要求逐字落账，必须先验证数据库、请求体和回放性能上限。
5. **Read notebook 是否只保留契约**
   - ZCode 没有 `.ipynb` 解析实现，本计划建议只保留 union 类型，不额外实现解析器；
   - 若产品希望真正支持 notebook，应另立需求，避免把“对齐 ZCode”扩大成新功能。
6. **模型可见文案是否完全照搬英文**
   - 为满足“设计一模一样”，本计划默认逐字对齐 ZCode 的英文工具文本；
   - 若希望 Cute 中文文案，需接受与 ZCode golden 不一致，并单独维护语言层。

### 8.2 主要技术风险

- **Grep 兼容性**：Java 正则与 ripgrep Rust 正则并不完全等价，fallback 必须明确能力边界，不能默默给出不同匹配结果。
- **完整 fallback 的维护成本**：`searchTextWithJavaScript` 的候选收集、过滤、context、multiline、分页和计数都要移植；主引擎与 fallback 必须共享结果模型，并用同一 fixture 对照，避免两套逻辑漂移。
- **排序稳定性**：ZCode 使用 mtime + `localeCompare`；不同平台/Java Collator 可能产生 tie-break 差异，golden fixture 应固定同 mtime 和路径大小写场景并在 Windows/Linux 双跑。
- **图片策略差异**：本轮不做自动压缩、缩放或重编码；预算内原图直传，超限明确失败。这与 ZCode 的超限自动压缩策略不同；后续如要支持超大图，再单独设计保守压缩策略。
- **结构化 diff 差异**：Java diff 库的 hunk 切分可能与 npm `diff` 不同；必须保证 `DiffHunk[]` 结构、3 行上下文、超时/空数组降级和前端可应用性；`UnifiedDiffBuilder` 旧算法退役，不保留第二套实现。
- **历史数据迁移**：旧 `diff` / 旧工具结果需要一次性迁移到新结构；迁移前保留可回退备份，迁移后删除旧读取兼容分支，避免新旧结构长期并存。
- **大文件写入/编辑**：1GB 编辑上限和完整 diff 可能造成内存峰值；需按 ZCode 的 diff 超时/空 hunk 策略降级，不能 OOM。
- **模型请求体**：本轮图片 5MB base64 需检查供应商上限；视频 30MB、PDF 渲染多页在 P7 再补供应商级上限和错误提示，不能只依赖工具内预算。
- **跨轮 read-state**：清除、压缩、进程重启后的状态一致性要回归；不能把旧 v1 截断状态误当完整读取。

## 文档影响

- 新增/更新：实施时同步更新下方所列文档；本次只更新本计划，不改现有正文。
- 是否需要更新能力地图：是，更新 `docs/product/feature-matrix.md`。
- 是否需要更新架构文档：是，更新工作区、编辑 diff、文件预览相关架构/契约文档。
- 是否需要更新参考文档：是，更新工具目录、文件与图片工具、输出预算、配置目录。
- 是否需要写决策记录：是；ripgrep 原生分发与完整 fallback 已定案，实施时补决策记录；Poppler 分发/许可证、P7 媒体落账策略在 P7 定案后补。
- 是否需要更新 known-drift：是，记录与 ZCode 的有意差异（工具名、路径边界、图片不自动压缩/缩放、diff hunk 切分、编码范围、PDF/视频后置、账本媒体策略）。
- 是否需要重跑 zread：否；本次没有新增 zread 快照。
- 验证人 / 日期：实施人自查，完成时填写日期；最终以 `scripts/check-docs.ps1` 结果为准。

实施代码时必须同步更新以下文档（当前只新增本计划，不改这些正文）：

- `docs/reference/tool-catalog.md`：五工具入参、出参、示例全部改为 ZCode 字段。
- `docs/reference/workspace-browse-tool-contract.md`：Read/Glob/Grep 新契约、路径语义、超时/分页/媒体限制。
- `docs/architecture/workspace-edit-diff-contract.md`：Write/Edit read-state、原子写、8 级匹配、`structuredPatch`。
- `docs/reference/tool-contract.md`：`workspace_*` 工具契约与 resultBudget。
- `docs/reference/file-and-image-tools.md`：本轮图片原图透传、GIF 与模型图片门控；视频/PDF 随 P7 更新。
- `docs/architecture/workspace-and-artifacts.md`：工作区路径、文件登记、媒体落账策略。
- `docs/reference/tool-observation-and-output-budget-contract.md`：五工具预算、模型通道剥离 `tool/ok`、artifact 策略。
- `docs/reference/frontend-file-preview-contract.md`：前端适配 `structuredPatch` 展示投影，旧数据迁移与历史回放只读新结构。
- `docs/reference/configuration-catalog.md`：旧 workspace 配置项删除/保留说明。
- `docs/reference/test-suite-map.md`：新增/迁移测试保护关系。
- `docs/product/feature-matrix.md`：用户可见文件工具能力变化。
- `docs/architecture/known-drift.md`：记录与 ZCode 的有意差异（工具名、路径边界、图片不自动压缩/缩放、diff hunk 切分、编码范围、图片能力门控、PDF/视频后置、账本媒体策略）。
- `docs/README.md`、`docs/COVERAGE-MATRIX.md`：如新增计划/测试目录需要纳入索引，则同步更新。

## 结论与遗留项

本计划解决的是“同一套文件工具契约在 Cute 里被拆成多套语义”的问题：

- 入参从旧字段迁移到 ZCode 字段，并明确删除旧入口；
- 输出从零散字段迁移到 ZCode 结构，模型文本与账本投影分离；
- 读写状态、原子写、常见编码保持、结构化 diff、Glob 排序、Grep 主引擎与完整 fallback 都收敛为共享实现；
- 本轮打通图片基础能力（含 GIF，原图透传、不自动压缩）与模型图片传输；PDF/视频不再假装成功，统一后置到 P7。
- 前端适配新结构；旧 `diff` / 旧工具结果一次性迁移，不保留旧结构兼容读取。

本计划明确不做：

- 不做全局 `{ok, tool, data, error}` envelope 统一；
- 不改 `session_search`、`TaskStop`、`image_generation_tool`；
- 不把工具名改成 ZCode 的 PascalCase；
- 不开放工作区外路径；
- 不保留旧入参兼容别名，不保留旧输出/旧 diff 兼容读取；
- 本轮不实现 ZCode 本身没有的 notebook 解析，不伪造 `gitDiff`；
- 不移植 npm `diff` 的内部算法，不做自动图片压缩/缩放，不引入 Jimp；
- 不引入 Node sidecar 或 GraalJS 跑 Jimp，不引入 `iconv-lite`；
- 本轮不打包 Poppler、不实现 PDF/视频；未完成 P7 前不宣称五工具全量对齐。

实施顺序上，先 P0/P1 打通共享地基和文本 Read，再 P2 Write/Edit；P3 Glob/Grep（含完整 fallback）可并行推进；P4 图片基础与模型图片传输；最后 P5/P6 统一收口契约、前端、测试与文档。P7 的 PDF/视频等后置项单独排期，不阻塞本轮验收。
