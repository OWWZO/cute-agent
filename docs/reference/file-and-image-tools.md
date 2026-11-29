---
title: 文件与图片工具链
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: ocr + pdf + word + excel + csv + html + docgen + image generation
source_zread:
supersedes:
superseded_by:
---

# 文件与图片工具链

## 它解决什么问题

本文汇总 Agent 处理文件、图片、文档生成和图片生成的工具边界，避免每个工具都散落在计划里。

## 适用范围

- 文档读取：`image_ocr`、`pdf_reader`、`word_reader`、`excel_reader`、`csv_processor`、`html_processor`。
- 文档生成：Document、Excel、Slides、Template、ThemeDesigner。
- 图片生成：工具、执行内核、工作区服务、前端页面。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/docread/`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/docgen/`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/image/service/impl/ImageGenerationExecutionKernelImpl.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/WorkspaceImageGenerationServiceTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ImageGenerationToolTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/image/ImageGenerationExecutionKernelImplTest.java`
  - `ui/src/pages/WorkspaceImageGeneration/utils.test.ts`

## 字段 / 契约来源

工具名和参数来自各 Tool 类；图片生成配置来自 `ImageGenerationProperties` 和 `application*.yml`；产物落点与 workspace 规则来自 `WorkspacePaths` 和 artifact 体系。

图片生成上游由 `ImageGenerationClient` 选择：模型名识别为 Grok 时走 Grok 路由；否则 `images` 模式走文生图，带一张源图走单图编辑，带多张源图走多图参考。Grok 路由会把尺寸映射成 `resolution` 和 `aspect_ratio`；单图编辑时如果给了 `maskFileNames`，只记录“Grok 不支持 mask，已忽略”，不能悄悄把 mask 发给上游。

## 默认值与不变量

- 文档读取工具应输出结构化结果和可读文本，不应把原始二进制塞给模型。
- 文档生成工具产生的文件必须进入 workspace / artifact 体系。
- 图片生成默认配置可能为空，工具不可用时应明确降级。
- Grok 明确不支持 mask；非 Grok 的 2k / 4k 档可能强制 `n=1`，并在 notes 中说明。
- OCR / 文档读取要受文件大小、格式和工作区路径约束。
- 前端预览失败不能导致产物丢失。

## 修改检查清单

- 是否改变工具输出结构？
- 是否影响 artifact 登记或工作区预览？
- 是否新增 provider 配置？
- 是否补文件大小/格式边界测试？
