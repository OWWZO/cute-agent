---
title: 工作区五工具契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-22
verified_commit: working-tree
scope: domain workspace read/write/edit/glob/grep tools + path guard + budgets
source_zread:
supersedes:
superseded_by:
---

# 工作区五工具契约

## 适用范围

本文覆盖 `workspace_read`、`workspace_write`、`workspace_edit`、`workspace_glob`、`workspace_grep` 的模型可见入参、出参、路径语义、预算与降级边界；`workspace_list` 保持独立旧契约，只在路径解析部分一并说明。`docs/architecture/workspace-and-artifacts.md` 负责工作区、产物和预览总览，diff 细节见 `docs/architecture/workspace-edit-diff-contract.md`。

本轮对齐 ZCode 五个文件工具的核心能力；PDF、视频、notebook 解析、`gitDiff` 与 `perf` 后置到 P7，相关入参暂不暴露、相关文件类型明确失败。

## 证据基线

- 代码基线：`working-tree`（2026-12-22，基于 `master@8a8e45de`）
- 核对日期：2026-12-22
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/AbstractWorkspacePathTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceService.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspacePathGuard.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceReadTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceWriteTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceEditTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceEditMatcher.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceGlobTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceGlobSupport.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceGrepTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceTextSearchEngine.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceTextCodec.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceStructuredPatch.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceReadStateStore.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/contract/ToolOutputSchemas.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceTextCodecTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceStructuredPatchTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceTextSearchEngineTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/WorkspaceReadToolDescriptionTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceFileAccessToolTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceEditToolTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceReadImageLimitTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceReadDedupTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceReadStateCrossTurnTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/SkillFileAccessToolTest.java`

## 路径契约

- 写工具（`workspace_write` / `workspace_edit`）的 `file_path` 接受工作区相对路径、工作区内绝对路径和虚拟 `skills/<name>/...`；父目录自动创建；工作区外宿主绝对路径拒绝，写路径上的任何 symlink 组件也拒绝。虚拟 `skills/...` 映射到全局技能库，是当前明确保留的可写能力。
- 读工具（`workspace_read`）的 `file_path` 接受工作区相对路径、工作区内绝对路径和 `skills/...`；读路径解析真实路径后再校验允许根，工作区内 symlink 指向工作区外时拒绝。
- `workspace_glob` 的 `path` 是可选的搜索目录，缺省为工作区根；必须是目录、不能含通配符，通配符写在 `pattern` 里；返回路径统一相对工作区根。
- `workspace_grep` 的 `path` 是可选的搜索起点，缺省为工作区根；可以是文件或目录、不能含通配符。
- `..` 只能在工作区根内折叠，越界返回 `path is outside allowed roots`；`WorkspacePathGuard` 先规范化并校验字面允许 root，再对读目标解析真实路径，父目录 symlink 指向根外同样拒绝。
- 路径错误统一返回带 `errorCode`、`message`、`suggestion` 的结构化参数错误，不再只剩笼统的 `execute failed`。

## 通用出参约定

- 成功结果通过 `ToolResultPayload.okData(tool, fields)` 注入传输字段 `tool` / `ok`；模型可见序列化会剥离这两个信封字段，模型只看到下文的业务字段。失败结果走 `ToolResultPayload.failureFrom`，`detail` 保留 `type=tool_error`、`tool`、`errorCode`、`message`、`suggestion`。
- 输出 schema 的业务对象使用 `additionalProperties: false`，只允许契约声明的字段；顶层传输字段 `tool` / `ok` 仍被允许，不会误伤成功结果。
- 不再保留 `path`、`start_line`、`line_count`、`matches`、`diff`、`patch` 等旧字段，也不做运行时旧参数别名双轨。旧历史工具结果不做迁移、不做兼容读；旧会话的旧 diff 可能无法按新结构完整展示，这是已接受的产品取舍。

## workspace_read

### 入参

| 字段 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `file_path` | string | 是 | — | 工作区相对/工作区内绝对路径，或 `skills/...` |
| `offset` | integer | 否 | 从第 1 行开始 | 1-based 起始行；`0` 与 `1` 都从第一行切片，显式 `offset=0` 时结果保留 `startLine=0`；全程按 `long` 处理，最大安全整数 |
| `limit` | integer | 否 | 不设行数上限 | 正整数；全程按 `long` 处理；`READ_DEFAULT_MAX_LINES=2000` 只用于描述与续读提示 |
| `pages` | string | — | — | P7 PDF 能力启用后才动态暴露，本轮 schema 不包含 |

### 出参

`type` 为联合类型：

- `text`：`type`、`filePath`、`content`（不含行号前缀）、`numLines`、`startLine`、`totalLines`、`sizeBytes`、`bytesRead`、`truncated`、可选 `truncatedByTokenCap`、`partialViewNotice`。
- `image`：`type`、`base64`、`mimeType`（`image/jpeg` / `image/png` / `image/gif` / `image/webp`）、`originalSize`、`transformedSize`、`resized=false`、`compressed=false`、`compressionStrategy=original`、可选 `dimensions{originalWidth, originalHeight, displayWidth, displayHeight}`。
- `file_unchanged`：`type`、`filePath`。
- `video` / `pdf` / `parts` / `notebook` 分支保留在输出 schema union 中，但本轮执行路径对视频/PDF明确失败、不伪造分支结果。

### 行为

- 文本：默认整文件上限 256KB；显式传 `limit` 时不套整文件 256KB 上限，但仍受 25,000 token 估算上限约束。文件不超过 10MB 时走快速路径；超过 10MB 的范围读取使用流式增量解码，只保留选中行并统计总行数、实际读取字节数。默认读超过 token 上限时取可放入 85% 预算的前缀并给出带下一 `offset` 的 `partialViewNotice`，显式范围超限时直接返回 `read_output_too_many_tokens`。
- 文本读取支持 UTF-8、UTF-16LE、GB2312/GBK/GB18030（`WorkspaceTextCodec`）；CRLF 归一化为 LF 参与读取，模型观察文本按 `行号\t正文` 展示。`bytesRead` 返回本次范围读取实际读取的字节数。
- BOM 对齐 ZCode：UTF-8/UTF-16LE BOM 保留在解码内容字符串中，编码时按内容生成字节，不额外维护 `byteOrderMark` 标记；局部 Edit 未触碰 BOM 时会自然保留。
- 相同 `(filePath, offset, limit)` 且非 partial view、mtime+size 未变时返回 `file_unchanged`，模型文本为固定 unchanged stub。
- 空文件、offset 超过总行数时返回 `<system-reminder>` 提示；文件不存在时返回当前工作目录与相似文件名建议。
- 二进制扩展名（`.zip/.jar/.exe/.class/.wasm` 等）和阻塞设备路径在读取前拒绝；PDF/视频返回明确 deferred 错误，不尝试按 UTF-8 读。
- 图片：仅当 `AgentContext.supportsImage=true` 允许读取（模型元数据 `ai_client_model.supports_image`，默认 0/false）；原始输入上限 20MB、base64 上限 5MB；格式为 PNG/JPEG/GIF/WebP 且校验文件头；预算内原图字节透传，不缩放、不压缩、不重编码；仅返回 `ImageBlock` 媒体块，元数据留在结构化结果。
- 只有文本读取更新 `WorkspaceReadStateStore`（v2，partial view 不能作为可写基线）；图片/失败分支不写可编辑基线。

## workspace_write

### 入参

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `file_path` | string | 是 | 工作区内文件路径；父目录不存在时自动创建 |
| `content` | string | 是 | 写入后的完整内容 |

### 出参

`type`（`create` / `update`）、`filePath`、`content`、`structuredPatch`（`DiffHunk[]`，新建为 `[]`）、`originalFile`（新建为 `null`，更新为原内容）、`userModified=false`。

### 行为

- 已存在且非空的文件必须先有最新、非 partial 的 Read 状态，否则返回 `write_file_not_read`；Read 后文件变化返回 `write_file_stale`；完整 Read 且内容 hash 未变时允许容忍 mtime 抖动。
- 新建文件无需预读；已存在但内容为空的文件读取后按 ZCode 边界走 `create` 分支（`type=create`、`originalFile=null`、`structuredPatch=[]`），仍要求先读后写。
- 写入保留原编码、换行风格与文件权限；采用同目录临时文件原子替换；拒绝 symlink；写后更新 read-state 并登记工作区文件供预览刷新。BOM 不作为独立元数据补回：完整 Write 按模型传入内容写入，局部 Edit 因原内容包含 BOM 而自然保留。
- `workspace_write` 与 `workspace_edit` 可写入虚拟 `skills/<name>/...`（映射全局技能库）；工作区外宿主绝对路径与 symlink 写出仍拒绝。
- 不再使用旧 `maxWriteChars` 字符上限。

## workspace_edit

### 入参

| 字段 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `file_path` | string | 是 | — | 工作区内文件路径 |
| `old_string` | string | 是 | — | 要替换的原文；必须与 `new_string` 不同 |
| `new_string` | string | 是 | — | 替换后的文本；必须与 `old_string` 不同 |
| `replace_all` | boolean | 否 | `false` | 支持 `true/1/yes/y/on` 与 `false/0/no/n/off` |

### 出参

`filePath`、`oldString`（实际命中文本）、`newString`（实际写入文本）、`originalFile`（修改前全文）、`structuredPatch`（`DiffHunk[]`）、`userModified=false`、`replaceAll`；命中非精确策略时附带 `matchStrategy`、`matchCandidateCount`。

### 行为

- 与 Write 相同先读后编辑、stale 检查、原子写、编码/换行/权限保留、symlink 拒绝、写后 read-state 更新与文件登记；内容中的 BOM 由文本本身自然保留，不单独补写。
- 可编辑文件上限 1GB；CRLF/LF 归一化匹配后按原文件主换行风格写回。
- 8 级匹配顺序：`exact` → `quote_normalized` → `line_number_prefix_stripped` → `escape_normalized` → `unicode_escape_normalized` → `line_trimmed` → `indentation_flexible` → `block_anchor`；`replace_all=true` 时禁止后三种宽泛策略。
- 非 `replace_all` 下多候选返回唯一性错误；`quote_normalized` 命中后保留原文件弯引号风格；`indentation_flexible` 至少 2 行，`block_anchor` 至少 3 行且相似度阈值 0.8。
- 文件不存在且 `old_string=""` 允许创建新文件；已存在非空文件且 `old_string=""` 返回 `FILE_EXISTS_NO_OLD_STRING`；空文件允许写入；`.ipynb` 常规编辑拒绝并提示 NotebookEdit。

## workspace_glob

### 入参

| 字段 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `pattern` | string | 是 | — | glob 模式，例如 `**/*.ts`、`src/**/*.{ts,tsx}` |
| `path` | string | 否 | 工作区根 | 搜索目录；必须是目录、不能含通配符 |

### 出参

`durationMs`、`numFiles`、`filenames`（工作区根相对 POSIX 路径或 `skills/...`）、`truncated`。

### 行为

- 空 pattern 返回 `glob_invalid_pattern`；非目录 path 返回 `glob_invalid_path`。
- 先全量收集文件再按 mtime 降序、路径比较器（对齐 ZCode `localeCompare` 语义）升序排序，最后取前 100；超过 100 标记 `truncated=true`。
- 跳过 VCS 目录（`.git`、`.svn`、`.hg`、`.bzr`、`.jj`、`.sl`）与符号链接/非普通文件；支持 `{a,b}` brace 展开；无 `/` 的 pattern 同时按 basename 匹配。
- 返回路径统一相对工作区根，便于作为后续 Read/Edit 的 `file_path` 直接复用。

## workspace_grep

### 入参

| 字段 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `pattern` | string | 是 | — | ripgrep 兼容正则 |
| `path` | string | 否 | 工作区根 | 文件或目录；不能含通配符 |
| `glob` | string | 否 | — | 文件过滤，逗号或空白分隔；含 `{}` 整体保留 |
| `output_mode` | enum | 否 | `files_with_matches` | `content` / `files_with_matches` / `count` |
| `-A` / `-B` | number | 否 | — | 匹配后/前上下文行数，仅 content 有意义 |
| `-C` | number | 否 | — | `context` 别名 |
| `context` | number | 否 | — | 前后上下文行数，仅 content 有意义 |
| `-n` | boolean | 否 | `true` | content 模式显示行号 |
| `-i` | boolean | 否 | `false` | 忽略大小写 |
| `-o` | boolean | 否 | `false` | 只输出匹配片段，仅 content 有意义 |
| `type` | string | 否 | — | 文件类型，如 `js`、`ts`、`py`、`java`、`go`、`rust`；内置完整类型表 |
| `head_limit` | number | 否 | `250` | 跨模式生效；`0` 表示不限制 |
| `offset` | number | 否 | `0` | 先跳过 N 条再应用 `head_limit` |
| `multiline` | boolean | 否 | `false` | 多行模式，对应 ripgrep `-U --multiline-dotall` |

### 出参

`mode`、`durationMs`、`numFiles`、`filenames`（仅 `files_with_matches` 有值，其余为 `[]`）、content 模式下的 `content` / `numLines` / `numMatches`、count 模式下的 `content` / `numMatches`、`truncated`、可选 `appliedLimit`（仅截断时）与 `appliedOffset`（仅 `offset>0`）。

### 行为

- 打包原生 ripgrep 14.1.1（`tools/ripgrep/<platform>/rg`，校验 SHA-256 后解压到临时缓存）作为主引擎；支持 `windows/x64`、`linux/x64`、`macos/x64`、`macos/arm64`，不可用或运行失败时走完整 Java fallback（`cute.workspace.grep.engine=javascript` 可强制 fallback，`cute.workspace.rg` 可指定二进制）。两条路径共享过滤、分页、排序与输出模型。
- 空 pattern 或非法正则返回 `grep_invalid_pattern`；路径错误返回 `grep_invalid_path`；默认 30 秒超时。工具契约声明支持取消，取消/超时会终止 ripgrep 进程或中断 Java fallback，并返回 `grep_cancelled` / `grep_timeout`，不返回半截结果。
- ripgrep stdout/stderr 使用流式 UTF-8 字符解码，中文和 emoji 跨 8192 字节边界不会损坏。
- 以 ZCode 当前源码为 golden：有效 context 为 `context ?? -C`；有效 context 存在时只使用 `-C` 并忽略 `-A/-B`，为空时才分别使用 `-B/-A`。`type` 走内置扩展名表并在结果侧二次过滤，未收录类型按 `.type` 回退。
- ripgrep 路径的 `glob` 按空白/逗号拆分（含 `{}` 的整体保留）；Java fallback 按整个 `glob` 字符串作为一个模式匹配，这是两条引擎已明确记录的差异，不宣称逐字等价。
- `files` 按 mtime 降序、路径比较器升序；`files_with_matches` 按该顺序分页；`content` / `count` 保持搜索引擎返回的 entries 顺序，不再统一重排。二进制文件与 VCS 目录跳过，长行/大文件不中止整次搜索。
- 主引擎使用 Rust regex，Java fallback 使用 `java.util.regex.Pattern`；lookahead、inline flag 等语法能力存在差异，fallback 编译失败返回 `grep_invalid_pattern`。
- content 模式 `-n=true` 输出 `path:line:text`，`-n=false` 输出 `path:text`，`-o=true` 只保留非空匹配片段；count 模式输出 `path:count`。
- 分页语义：`head_limit` 缺省 250；`head_limit=0` 应用 offset 后全返回且 `truncated=false`；`appliedLimit` 只在 `truncated=true` 时出现，`appliedOffset` 只在 `offset>0` 时出现。

## 预算与配置

| 工具 | `maxInlineBytes` | `maxModelBytes` | 策略 |
|---|---|---|---|
| `workspace_read` | 256KB | 256KB | `TRUNCATE` |
| `workspace_write` | 1MB | 100KB | `TRUNCATE` |
| `workspace_edit` | 1MB | 100KB | `TRUNCATE` |
| `workspace_glob` | 100KB | 100KB | `ARTIFACT` |
| `workspace_grep` | 20KB | 20KB | `ARTIFACT` |

`autobots.autoagent.workspace` 当前仅保留 `enabled`、`root-template`、`max-list-entries`；旧 `max-read-chars`、`max-glob-results`、`max-grep-matches`、`max-write-chars` 已删除（`autobots.autoagent.skill` 下对应旧上限同样删除）。

## 关键不变量

- 五工具对外入参只使用 ZCode 字段名，不做旧别名兼容；`workspace_list` 仍保留自身 `path` / `file_path` 归一。
- 所有路径必须落在允许 root，越界和 symlink 逃逸拒绝；虚拟 `skills/...` 可读可写，仅工作区外宿主绝对路径拒绝。
- 读工具先读后写、写工具先读后写、编辑先读后编辑；partial view 不能作为编辑基线。
- 读文本的 `content` 不带行号前缀；行号由模型投影统一添加。
- 图片预算内原图透传，不自动缩放/压缩；`supportsImage=false` 时明确失败。
- Glob 返回工作区根相对路径；Grep 打包 rg 与 Java fallback 在过滤、分页和 entries 顺序上遵循各自引擎语义，已记录的 glob/正则差异不做假一致。
- 业务失败保留结构化 `errorCode` / `suggestion`，不得只返回笼统执行失败。

## 变更记录

- 2026-11-29：根据第 34 轮只读审计新增。
- 2026-12-21：五工具入参/出参对齐 ZCode；移除旧别名与旧配置项；Grep 增加打包 ripgrep 与完整 Java fallback；Read 增加图片媒体块与 `supportsImage` 门控；Write/Edit 改为 `structuredPatch`。
- 2026-12-22：审核修复：Grep 取消/超时与流式 UTF-8 解码；Read 10MB 以上流式范围读取与 `long` offset/limit；structuredPatch 算法内超时；读路径真实路径/symlink 校验；BOM 与 ZCode 对齐；结构化错误与严格输出 schema；删除历史迁移承诺。
