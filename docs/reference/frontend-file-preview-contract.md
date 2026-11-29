---
title: 前端统一文件预览类型与面板分派契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: frontend file preview kind + action panel dispatch
source_zread:
supersedes:
superseded_by:
---

# 前端统一文件预览类型与面板分派契约

## 它解决什么问题

历史上“这个文件该用哪个 renderer”分散在 `useMsgTypes`、`panelResolver`、`FileRenderer`、`FileList.renderContent` 和 `taskArtifacts` 五处，各自维护扩展名表，出现过 `.xlsm` 漏判。现在类型判定收敛到 `FilePreviewKind`，面板选择收敛到 `resolvePanelView`。

## 适用范围

- 文件卡、DeepSearch 报告、桌面预览、工具预览面板。
- 扩展名 / MIME 到预览类型的映射。
- 大文件、源码高亮、patch 渲染的有界降级。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `ui/src/lib/filePreview/kinds.ts`
  - `ui/src/components/ActionPanel/panelResolver.ts`
  - `ui/src/components/ActionPanel/useMsgTypes.ts`
  - `ui/src/components/ActionPanel/FileRenderer.tsx`
  - `ui/src/components/ActionPanel/MarkdownFileRenderer.tsx`
  - `ui/src/components/ActionPanel/tableFileSize.ts`
  - `ui/src/components/ActionPanel/SourceCodeView.tsx`
- 保护测试：
  - `ui/src/components/ActionPanel/fileContentRender.test.ts`
  - `ui/src/components/ActionPanel/tableFileSize.test.ts`

## 类型全集

`FilePreviewKind` 是唯一真相：

- 文档类：`markdown`、`html`、`pdf`、`docx`、`doc`、`xlsx`、`csv`、`pptx`、`diff`。
- 媒体类：`svg`、`image`、`video`、`audio`、`model3d`。

`model3d` 的 Three.js 懒加载、资源 URL 白名单与 GPU 资源释放见 `docs/reference/genui-3d-preview-contract.md`。
- 代码与文本：`code`、`text`。
- 兜底：`binary`、`unknown`。

扩展名集合由常量集中定义，再由 `KIND_BY_EXTENSION` 反推查找表。重要例子：`.md/.markdown/.mdx` → `markdown`，`.svg` 单独成类，`.xlsx/.xlsm/.xls` → `xlsx`，`.ppt/.pptx/.pps/.ppsx` → `pptx`，`.glb/.gltf` → `model3d`，`.diff/.patch` → `diff`。

压缩包、可执行文件、字体、数据库和部分媒体容器进入 `binary`，不给在线预览，只引导下载。图片 / 音视频 / Office 不属于 `binary`，它们有专门 renderer。

## 判定顺序

`resolveFilePreviewKind(source)` 接受文件名、URL 或 `{ name, mimeType, url }`：

1. 先从 `name` 取扩展名，缺失时从 `url` 取。
2. 扩展名命中映射表时直接返回；扩展名比 MIME 可靠，因为后端常把 `.md` 标成 `application/octet-stream`。
3. 已知代码扩展名 → `code`。
4. 未知扩展名再用 MIME 前缀兜底，精确项排在 `image/`、`text/` 等前缀项之前。
5. 明确的不透明 MIME（`application/octet-stream` 等）→ `binary`；其余未知扩展名 → `text`。
6. 完全没有扩展名和 MIME → `unknown`。

`isTextBackedKind` 覆盖 markdown、svg、html、code、text、csv、diff，渲染前需要取成字符串。`isBinaryBackedKind` 覆盖图片、音视频、PDF、Office、model3d、binary，交给专门引擎或直接下载。

## 面板分派优先级

`resolvePanelView` 的返回顺序就是展示优先级：

1. `ask_user_question` / `desktop_control` 工具面板。
2. DeepSearch 章节工作区或搜索面板；报告阶段若有主文件则走统一文件预览，无文件时走 Markdown。
3. 显式 `searchList` 与 WebSearch 结果。
4. PPTX、HTML、内联 HTML。
5. Excel、browser viewport、图片、SVG、媒体、PDF、Word、老式 Word。
6. 通用文件面板。
7. 纯 JSON / 空工具结果不进入工作区；最终兜底为 Markdown。

HTML 流式期间隐藏工具栏，只有最终产物才显示工具栏。PPTX 没有文件时降级为下载引导。

## 预览头部分隔线

`shouldShowPreviewHeaderDivider` 只在头部下方会切换成独立 viewer 时返回 `true`：PDF、PPTX、视频、音频、DOCX、DOC、XLSX。代码、文本、Markdown、SVG、图片的头部和内容同属一个平面，不画分隔线。

## 有界渲染

- 通用文本与 Markdown 预览上限：`2 * 1024 * 1024` 字节，超过后引导下载。
- 表格文件上限：`TABLE_MAX_FILE_SIZE_BYTES = 25 * 1024 * 1024`。
- 源码高亮上限：`FILE_VIEWER_MAX_TEXT_BYTES = 256 * 1024`，超限截断并提示下载。
- patch 安全阈值：`1200` 行或 `180000` 字符，超过后不进入高风险渲染路径。

这些阈值属于渲染保护，不参与文件类型判定；修改时要同步相应测试。

## 关键不变量

- 扩展名 / MIME 判定只有一处真相。
- SVG 不能被普通位图 renderer 吞掉。
- 已知二进制不能被当成文本整块读取。
- DeepSearch 最终报告有产物时走统一文件预览。
- 同一事件不能被多个 renderer 抢占。

## 修改检查清单

- 是否新增扩展名或 MIME？是否同步 `KIND_BY_EXTENSION` / `KIND_BY_MIME`？
- 是否改变判定优先级？
- 是否改变面板优先级？
- 是否引入新的大文件渲染路径？
- 是否同步 `fileContentRender.test.ts` 和 `tableFileSize.test.ts`？

## 相关文档

- `docs/architecture/frontend-architecture.md`
- `docs/architecture/workspace-and-artifacts.md`
- `docs/reference/artifact-card-contract.md`
- `docs/reference/remote-tool-artifact-adapter-contract.md`
