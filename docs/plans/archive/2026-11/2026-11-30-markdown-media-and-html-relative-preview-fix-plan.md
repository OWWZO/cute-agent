---
title: Markdown 媒体与 HTML 相对资源预览修复方案
status: implemented
owner: wwz
created: 2026-11-30
last_reviewed: 2026-11-30
scope: ui Markdown media preview + file resolver + cute-tool preview fallback
supersedes:
superseded_by:
---

# Markdown 媒体与 HTML 相对资源预览修复方案

> 2026-12-22 计划审计确认已完成，归档。

> 目标：把 Markdown 内嵌媒体、非图片文件降级、HTML 子资源相对路径这三类问题一起收敛，
> 避免继续出现「聊天能看、预览裂图」「图片能看、视频不能看」「Markdown 能看、HTML 404」。

## 1. 背景

图片相对路径问题已经修完：`notes/观察笔记.md` 引用 `assets/cat03.jpg` 时，预览不再拼成
`notes/assets/cat03.jpg`，而是先按文档目录精确匹配工作区文件清单，再按工作区路径兜底。

当前还有四类缺口：

| # | 问题 | 现象 | 根因 | 优先级 |
|---|---|---|---|---|
| 1 | Markdown 与独立预览各维护一套媒体扩展名 | `.ogv`、`.aac`、`.weba` 两边判断不一致 | 扩展名集合重复，已经漂移 | P0 |
| 2 | `![]()` 指向非图片文件 | !\[报告\]\(a.pdf\) 显示裂图 | 图片语法被无条件交给 `<img>` | P0 |
| 3 | Markdown 媒体没有失败态 | 视频/音频编码不支持时只剩空白播放器 | `MarkdownMediaPlayer` 没有 `onError` | P1 |
| 4 | HTML 子资源仍按 HTML 目录解析 | `reports/report.html` 引用 `assets/x.png` 时 404 | iframe 由浏览器原生解析，前端没有按文件清单改写 | P0 |

## 2. 目标与非目标

### 2.1 目标

- Markdown 与独立文件预览共用同一份扩展名真相源。
- Markdown 图片语法指向 PDF / Office / 压缩包 / 3D 等非图片时，自动降级成文件卡，而不是裂图。
- Markdown 内嵌视频/音频失败时给出可理解的提示和下载入口。
- HTML 预览里的 `<img>`、`<video>`、`<audio>`、CSS `url()`、JS `fetch()` 在精确路径找不到时，
  能在同一会话内按唯一后缀回退到工作区根路径。
- 每一处行为变化都有修复前失败、修复后通过的测试。

### 2.2 非目标

- 不开启 Markdown 原始 HTML（`rehype-raw`）。这会引入脚本注入面，且需要另做 URL 改写。
- 不实现 PDF / Word / Excel / PPT 内部音视频播放。当前渲染器没有这条能力。
- 不解决 gltf 外部贴图、`.bin` 的跨目录解析；那是 3D 资源解析的独立问题。
- 不修改数据库 schema，不新增文件服务接口。
- 不把 HTML 改成 `srcDoc` 全量重写；动态脚本请求无法靠静态属性重写覆盖。
- 不改变现有“文档目录优先”的 Markdown 解析顺序。

## 3. 当前能力基线

### 3.1 Markdown 内嵌媒体

| 类型 | 当前支持 | 说明 |
|---|---|---|
| 图片 | 是 | 位图 + SVG；点击可放大 |
| 视频 | 是 | `mp4`、`mov`、`webm`、`m4v`、`ogv` |
| 音频 | 是 | `mp3`、`wav`、`ogg`、`m4a`、`aac`、`flac`、`opus` |
| PDF / Office / 3D / 压缩包 | 否 | 链接可打开；图片语法会裂图 |
| 原始 HTML `<video>` | 否 | 不解析原始 HTML，也不走文件清单解析 |

### 3.2 独立文件预览

| 类型 | 当前支持 | 说明 |
|---|---|---|
| PDF | 是 | pdf.js，支持 Range 分段加载 |
| Word | 是 | `docx` + 旧版 `doc` |
| Excel | 是 | `xlsx`、`xlsm`、`xls` |
| 表格 | 是 | `csv`、`tsv` |
| PPT | 是 | `ppt`、`pptx`、`pps`、`ppsx` |
| HTML / SVG | 是 | HTML iframe；SVG 图形/源码双模式 |
| 图片 / 音视频 | 是 | 视频 `mp4`、`mov`、`webm`、`m4v`；音频 `mp3`、`wav`、`m4a`、`ogg`、`opus`、`flac`、`weba` |
| 3D | 是 | `glb`、`gltf` |
| 压缩包 / 可执行 / `avi/mkv/wmv` | 否 | 只给下载 |

### 3.3 其他文件里的媒体

- PDF：图片正常；内嵌音视频基本不能播。
- Word / Excel / PPT：文档内图片正常；内嵌音视频没有专门播放分支。
- HTML：原生 `<img>` / `<video>` / `<audio>` 可播，但相对路径按 HTML 自身地址解析。
- 3D gltf：外部资源按 gltf 地址解析，同目录可以，跨目录可能失败。

## 4. 修复设计

### 4.1 统一扩展名清单（P0）

**唯一真相源**：`ui/src/lib/filePreview/kinds.ts` 已经导出 `IMAGE_EXTENSIONS`、
`VIDEO_EXTENSIONS`、`AUDIO_EXTENSIONS`、`SVG_EXTENSIONS`。`markdownArtifacts.ts`
不再自己维护 `MARKDOWN_*_EXTENSIONS`，直接复用这些集合。

具体改动：

1. 在 `kinds.ts` 把 `ogv` 加入 `VIDEO_EXTENSIONS`，让独立预览也能识别 `.ogv`。
2. `markdownArtifacts.ts` 删除三份本地集合：
   - 视频用 `VIDEO_EXTENSIONS`
   - 音频用 `AUDIO_EXTENSIONS`
   - 图片用 `IMAGE_EXTENSIONS` + `SVG_EXTENSIONS`
3. 扩展名策略：

| 扩展名 | 统一后行为 | 理由 |
|---|---|---|
| `.ogv` | Markdown 和独立预览都按视频 | 浏览器可播放 Ogg 视频，不应落到文本兜底 |
| `.weba` | Markdown 和独立预览都按音频 | 与独立预览现状对齐 |
| `.aac` | 独立预览保持二进制/下载；Markdown 不再当音频 | 裸 AAC 浏览器支持差；图片语法会走 4.2 的文件卡降级 |
| `.ico` / `.apng` | 两边都按图片 | 浏览器支持，Markdown 图片语法本来就能显示 |
| `.avi` / `.mkv` / `.wmv` | 两边都按二进制/下载 | 浏览器不能稳定内嵌播放 |

4. 新增表驱动测试，保证同一个扩展名在两个模块里得到一致结论：
   - `ui/src/lib/filePreview/kinds.test.ts`
   - `ui/src/utils/markdownArtifacts.test.ts`

验收点：`resolveMarkdownMediaKind("x.ogv") === "video"`、
`resolveMarkdownMediaKind("x.weba") === "audio"`、
`resolveMarkdownMediaKind("x.aac") === "other"`。

### 4.2 Markdown 非图片语法降级（P0）

当前 `MarkdownImage` 只判断视频/音频，其余全部交给 `MarkdownImagePreview`。
改为先用 `resolveFilePreviewKind({ name: src, url: src })` 判断类型：

| 解析结果 | 渲染 |
|---|---|
| `image` / `svg` / `unknown` / `text`（未知扩展名兜底） | 图片预览（保留无扩展名和未收录扩展名的远程图片） |
| `video` / `audio` | 内嵌播放器 |
| `pdf` / `docx` / `doc` / `xlsx` / `csv` / `pptx` / `model3d` / `html` / `markdown` / `code` / `diff` / `binary` | 文件卡或下载链接 |

文件卡的最小形态：

- 文件类型图标；
- `alt` 文本，缺省时用 URL 的 basename；
- 点击在新标签打开真实 preview URL；
- 不 fetch 内容，不预加载。

实现位置：

- `ui/src/components/ActionPanel/MarkdownRenderer.tsx` 的 `MarkdownImage`；
- 文件卡组件放在 `MarkdownMedia.tsx`，避免再引入一套文件预览状态。

验收点：

- !\[报告\]\(report.pdf\) 输出链接/文件卡，不出现 `<img>`；
- !\[猫\]\(cat.png\) 仍然是 `<img>`；
- !\[视频\]\(demo.mp4\) 仍然是 `<video>`；
- !\[远程\]\(https://cdn.example/no-extension\) 仍然是 `<img>`。

### 4.3 Markdown 媒体失败提示（P1）

`MarkdownMediaPlayer` 增加：

- `error` 状态；
- `<video>` / `<audio>` 的 `onError`；
- `src` 变化时清空错误；
- 错误态显示「无法播放该视频/音频，请下载后用本地播放器打开」+ 打开/下载链接。

不改变：

- 内嵌仍用 `controls` + `preload="metadata"`；
- 放大预览仍可打开；
- 不自动播放内嵌媒体。

测试可以抽一个纯函数 `resolveMediaErrorCopy(kind)` 做断言，避免引入 DOM 测试依赖。

### 4.4 HTML 子资源相对路径（P0）

问题本质：HTML 由 iframe 的 `src` 直接加载，浏览器按 HTML 自身地址解析子资源；
前端没有像 Markdown 那样改写路径的机会。

不选前端重写 HTML 的原因：

- 只能覆盖静态 `src` / `href`，覆盖不了 JS `fetch()`、动态插入的 `<img>`、CSS `@import`；
- 需要额外 fetch 整份 HTML，破坏 iframe 的流式加载和脚本状态。

不选 `<base>` 的原因：

- 把 base 指到工作区根，会修好根路径引用，但弄坏 HTML 同目录引用；
- 指到 HTML 目录就是现状，问题仍在。

采用**后端唯一后缀回退**：

在 `cute-tool/cute_tool/api/file_manage.py` 的 `_get_file_info_by_request_and_name`
现有精确查找之后增加：

1. 当前路径 `reports/assets/x.png` 精确查找失败；
2. 从左侧逐段剥离目录，依次尝试 `assets/x.png`、`x.png`；
3. 每个候选只在**同一 `request_id`** 内查找；
4. 每个候选先按完整 `filename` 精确匹配，命中直接返回（根目录精确路径优先）；
5. 精确未命中再做路径后缀匹配，必须唯一命中；0 个继续下一个，
   多个立即返回 404（避免猜错文件）；
6. 全部失败才返回 404。

约束：

- 仍然复用 `normalize_stored_relative_path`，拒绝绝对路径、盘符、UNC、`..`；
- 查询只按 `request_id` + `filename` 后缀，不拼接用户输入到文件系统路径；
- 回退只发生在精确路径缺失时，现有精确命中的优先级不变；
- 只覆盖 preview/download 的文件查找，不影响文件列表和上传。

覆盖范围：

- HTML 里的 `<img>`、`<video>`、`<audio>`、`<source>`；
- CSS `url()`、`@import`；
- JS `fetch()` / `XMLHttpRequest` 走相对路径的请求。

测试：

- `reports/assets/x.png` 不存在、`assets/x.png` 唯一存在 → 200；
- `assets/x.png` 与 `other/assets/x.png` 同时存在 → 200，命中根目录精确路径；
- 只有 `other/assets/x.png` 与 `third/assets/x.png` 时 → 404（歧义不猜）；
- `../secret`、绝对路径、跨 `request_id` → 404；
- 精确路径存在时仍然只查一次，不触发回退。

### 4.5 文档同步

代码完成后同步更新：

- `docs/reference/frontend-file-preview-contract.md`：Markdown 媒体集合、非图片降级、HTML 回退；
- `docs/reference/artifact-card-contract.md`：如解析顺序有变化，保持与代码一致；
- `docs/product/feature-matrix.md`：Markdown 内嵌媒体能力；
- `docs/reference/test-suite-map.md`：新增测试保护；
- 本计划 `status` 改为 `implemented`，并记录验证提交。

## 5. 实施顺序

### Phase 1：扩展名统一 + 非图片降级

1. 修改 `kinds.ts` / `markdownArtifacts.ts`；
2. 修改 `MarkdownRenderer.tsx` 的图片分支；
3. 跑 `markdownArtifacts.test.ts`、`kinds.test.ts`、新增 `MarkdownRenderer.test.tsx`；
4. 跑 `tsc` 与 ESLint。

verify：`.ogv`、`.weba`、`.aac` 三个样例结论一致；`![pdf]` 不再出现 `<img>`。

### Phase 2：媒体失败提示

1. 修改 `MarkdownMedia.tsx`；
2. 补错误文案纯函数测试；
3. 手工验证一个损坏视频和一个损坏音频。

verify：错误态有文案和下载入口，正常视频/音频不受影响。

### Phase 3：HTML 唯一后缀回退

1. 在 `FileInfoOp` 增加按 request + 后缀的唯一查询；
2. 接入 `_get_file_info_by_request_and_name`；
3. 补 Python 测试；
4. 用一个 `reports/report.html` + 根目录 `assets/x.png` 的样例做真实页面验证。

verify：HTML 里的图片、视频、CSS 背景图都能加载；歧义路径返回 404。

### Phase 4：文档与复审

1. 更新上述文档；
2. 跑 `scripts/check-docs.ps1`；
3. 由修改代码的 Agent 自行复核 diff，直到确认没有新的高价值代码簇需要沉淀。

## 6. 测试矩阵

| 测试文件 | 用例 | 期望 |
|---|---|---|
| `kinds.test.ts` | `.ogv` | `video` |
| `kinds.test.ts` | `.aac` | `binary` |
| `markdownArtifacts.test.ts` | `.ogv` / `.weba` / `.aac` | video / audio / other |
| `MarkdownRenderer.test.tsx` | !\[报告\]\(report.pdf\) | 文件卡，无 `<img>` |
| `MarkdownRenderer.test.tsx` | !\[猫\]\(cat.png\) | `<img>` |
| `MarkdownRenderer.test.tsx` | !\[视频\]\(demo.mp4\) | `<video>` |
| `MarkdownMedia.test.tsx` | 播放失败文案 | 含下载入口 |
| `test_file_manage_api.py` | 根路径唯一回退 | 200 |
| `test_file_manage_api.py` | 多个同名后缀 | 404 |
| `test_file_manage_api.py` | 路径穿越 / 跨会话 | 404 |

## 7. 验收标准

- [x] Markdown 与独立预览共用同一份扩展名集合，无重复常量。
- [x] `.ogv` 在 Markdown 和独立预览里都按视频处理。
- [x] `.weba` 在 Markdown 和独立预览里都按音频处理。
- [x] `.aac` 在独立预览里仍是下载；Markdown 图片语法显示文件卡，不裂图。
- [x] !\[x\]\(a.pdf\)、!\[x\]\(a.docx\)、!\[x\]\(a.zip\) 都降级为文件卡/链接。
- [x] 正常图片、视频、音频、远程无扩展名图片的行为不变。
- [x] Markdown 视频/音频加载失败时显示可理解的提示和下载入口。
- [x] HTML 在子目录引用工作区根资源时能加载；歧义路径不猜。
- [x] 现有前端测试、`tsc`、ESLint、Python 文件服务测试、文档检查全部通过。

## 8. 风险与回滚

| 风险 | 影响 | 缓解 |
|---|---|---|
| 统一下 `.aac` 后，原来能播的裸 AAC 变成文件卡 | 极少数文件不能内嵌播放 | 文件卡仍可打开/下载；后续可单独评估播放器支持 |
| `.ogv` 加入独立预览后，浏览器编码不支持 | 播放器报错 | 已有音视频失败态可复用 |
| HTML 后缀回退命中错误文件 | 显示错误资源 | 只允许唯一命中，多个候选直接 404 |
| 非图片降级覆盖面过大 | 原本可显示的远程图片变成文件卡 | `unknown` 保留图片预览，只降级已知非图片类型 |

回滚方式：

- 前端改动集中在 `kinds.ts`、`markdownArtifacts.ts`、`MarkdownRenderer.tsx`、`MarkdownMedia.tsx`；
- 后端改动集中在 `file_manage.py` 的查找函数和 `FileInfoOp`；
- 出问题时可分别回滚前端与后端，不涉及 schema 或数据迁移。

## 9. 明确不做

- 不开启 `rehype-raw`，不支持 Markdown 内直接写 `<video>`。
- 不让 PDF / Office / PPT 内嵌视频播放。
- 不重写 HTML 的动态脚本请求；后端回退已经覆盖相对路径请求。
- 不为 3D gltf 外部贴图做跨目录解析。
- 不为 `.avi` / `.mkv` / `.wmv` 增加浏览器内播放。

## 10. 实施记录

2026-11-30 已按方案落地：

- `ui/src/lib/filePreview/kinds.ts`：`VIDEO_EXTENSIONS` 加入 `ogv`。
- `ui/src/utils/markdownArtifacts.ts`：删除本地媒体扩展名集合，媒体判定复用
  `resolveFilePreviewKind()`。
- `ui/src/components/ActionPanel/MarkdownRenderer.tsx`：`![]()` 按文件类型分流，
  非图片降级为文件卡。
- `ui/src/components/ActionPanel/MarkdownMedia.tsx`：新增文件卡、播放失败提示与
  打开入口。
- `cute-tool/cute_tool/api/file_manage.py` + `cute_tool/db/file_table_op.py`：
  HTML 子资源精确路径缺失时，按同一 `request_id` 做唯一后缀回退，歧义直接 404。
- 文档已同步：`frontend-file-preview-contract.md`、`artifact-card-contract.md`、
  `feature-matrix.md`、`test-suite-map.md`。

验证结果：

- `npx vitest run src/components/ActionPanel src/components/ActionView src/lib/filePreview src/utils/markdownArtifacts.test.ts`
  → 31 文件 / 231 用例通过。
- `npx vitest run` → 239 文件 / 2172 用例通过。
- `npx tsc --noEmit -p tsconfig.json` → 通过。
- 相关文件 ESLint → 通过。
- `.venv\Scripts\python.exe -m pytest tests/test_file_manage_api.py tests/test_file_info_suffix_query.py -q`
  → 21 用例通过。
