---
title: 文件与图片工具链
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-22
verified_commit: working-tree
scope: ocr + image generation
source_zread:
supersedes:
superseded_by:
---

# 文件与图片工具链

## 它解决什么问题

本文汇总 Agent 处理文件、图片、文档生成和图片生成的工具边界，避免每个工具都散落在计划里。

## 适用范围

- 图片文字识别：`image_ocr`。
- 工作区文本与图片读取：`workspace_read` 支持文本（UTF-8/UTF-16LE/GB2312/GBK/GB18030）和 PNG/JPEG/GIF/WebP 图片基础能力；PDF、视频、notebook 解析仍后置，调用时明确失败。Word/Excel/CSV/HTML 的结构化解析不在 `workspace_read` 内，由 `code_execution` 或 Skill 脚本在工作区内完成。
- 文档生成：已退役，统一由 `code_execution` 或 Skill 脚本生成可交付文件。
- 图片生成：工具、执行内核、工作区服务、前端页面。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceReadTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceTextCodec.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/docread/`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/CodeExecutionTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/ImageGenerationTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/image/service/impl/ImageGenerationExecutionKernelImpl.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/imagegeneration/CuteImageGenerationGateway.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/WorkspaceImageGenerationServiceTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ImageGenerationToolTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/image/ImageGenerationExecutionKernelImplTest.java`
  - `ui/src/pages/WorkspaceImageGeneration/utils.test.ts`

## 字段 / 契约来源

工具名和参数来自各 Tool 类；图片生成配置来自 `ImageGenerationProperties` 和 `application*.yml`；产物落点与 workspace 规则来自 `WorkspacePaths` 和 artifact 体系。

图片生成上游由 `ImageGenerationClient` 选择：模型名识别为 Grok 时走 Grok 路由；否则 `images` 模式走文生图，带一张源图走单图编辑，带多张源图走多图参考。Grok 路由会把尺寸映射成 `resolution` 和 `aspect_ratio`；单图编辑时如果给了 `maskFileNames`，只记录“Grok 不支持 mask，已忽略”，不能悄悄把 mask 发给上游。

## Agent 生图工具契约

`image_generation`（旧名 `image_generation_tool` 仅作为入口 alias）与工作台 `WorkspaceImageGenerationServiceImpl` 共用执行内核，但入口约束不同：

- 模型可见参数为 `prompt`（必填）、`fileName`（必填）、`fileNames`、`maskFileNames`、`size`；不再暴露 `mode`，也不再暴露 `n`，每次调用固定生成 1 张。
- 模式由参考图唯一推导：`fileNames` 非空即图生图（`edits`），`fileNames` 为空即文生图（`images`）；不再要求模型选择模式，旧调用即使携带 `mode` 也不参与决策。
- `maskFileNames` 只能配合 `fileNames` 使用：过滤空白后 `maskFileNames` 非空但 `fileNames` 为空时，在调用网关前直接失败并提示需要同时提供 `fileNames`。
- 下游网关请求、执行结果、图片历史持久化和回放仍保留推导出的 `mode` 字段，不改表和回放协议。
- `fileName` 是必填的工作区相对路径（如 `output/cat.png` 或 `output/cat`）：
  - 生成前先校验路径：拒绝绝对路径、盘符、`..`、NUL、Windows 非法文件名字符、以路径分隔符结尾，以及 `skills/` 虚拟技能目录。
  - 传给上游的文件名只取 basename，避免上传网关把目录分隔符替换成下划线；生成结果返回实际扩展名后，再拼回请求目录（例如 `output/cat` → `output/cat.png`）。
  - 工具通过 `FileArtifactPort.readBytes` 下载生成图片（上限 32 MB），自动创建父目录并二进制写入工作区；下载或写入失败时 fail closed，不登记成功产物。
  - 写入成功后 `WorkspaceImageFile.relativePath`、`ToolFileRef.relativePath`、artifact `File.relativePath` 与 `produced_files[].relative_path` 都携带最终工作区相对路径；模型观察的 `files:` 优先展示该相对路径，历史回放从 artifact 元数据还原。
- 缺少 `fileName`、路径非法或当前会话没有工作区时直接失败，不再回退到固定默认名或“只登记 URL”的旧链路。
- 生图工具只在工作区开启且上游地址/密钥已配置时注册，避免暴露必然失败的能力入口。
- 工作台入口仍保留批量 `n`（1–10）与历史分页；本次变更只收口 Agent 工具。

## 默认值与不变量

- `image_ocr` 应输出结构化结果和可读文本，不应把原始二进制塞给模型。
- `code_execution` / Skill 脚本产生的文件必须进入 workspace / artifact 体系。
- 图片生成默认配置可能为空，工具不可用时应明确降级。
- Agent 生图工具每次固定 1 张，不接受 `n`；需要多张时由模型多次调用并传不同 `fileName`。
- 模型不传 `mode`；`fileNames` 非空 → 图生图，为空 → 文生图；`maskFileNames` 必须同时提供 `fileNames`。
- Agent 生图工具落盘路径必须可证明位于当前会话工作区内，且不能占用 `skills/` 虚拟目录。
- 浏览器视口截图按 `toolCallId` 生成唯一文件名（`browser-viewport-<toolCallId>.png`），避免同会话多次截图重名。
- `code_execution` 提示词要求按任务取唯一产物名，不要反复使用 `chart.png`、`结果.xlsx` 这类通用名。
- Grok 明确不支持 mask；非 Grok 的 2k / 4k 档可能强制 `n=1`，并在 notes 中说明。
- OCR 要受文件大小、格式和工作区路径约束。
- 前端预览失败不能导致产物丢失。

## 修改检查清单

- 是否改变工具输出结构？
- 是否影响 artifact 登记或工作区预览？
- 是否新增 provider 配置？
- 是否补文件大小/格式边界测试？
