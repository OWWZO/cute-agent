---
title: 远端工具产物适配与 Browser Viewport
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: remote doc tools + artifact registry + browser viewport event
source_zread:
supersedes:
superseded_by:
---

# 远端工具产物适配与 Browser Viewport

## 它解决什么问题

本文说明文档远端工具怎样注入 workspace_root、放行部分成功、登记产物并裁剪 LLM 观察，以及 browser_viewport 如何通过事件和截图 artifact 双通道表达。

## 适用范围

- 文档生成 / 读取远端工具公共基类。
- 文件登记与文件事件。
- LLM data 裁剪。
- browser_viewport tree 事件与 PNG artifact。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/doc/AbstractDocRemoteTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/docgen/AbstractDocGenTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/docread/AbstractDocReadTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserViewportPublisher.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserCliSupport.java`
  - `ui/src/components/ActionPanel/panelResolver.ts`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/AgentSessionPrinter.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ImageGenerationToolTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/WebFetchStructuredResultTest.java`

## 字段 / 契约来源

`AbstractDocRemoteTool` 统一注入 workspace_root，处理超时和部分成功，登记文件、发文件事件，并在给 LLM 的 data 中裁剪大结果。`AbstractDocGenTool` 与 `AbstractDocReadTool` 复用这套协议。

`BrowserViewportPublisher` 发送 tree 视口事件，上传 PNG 并登记 artifact，然后带 `artifactRefs` 发送截图事件。

## 默认值与不变量

- 远端文档工具必须注入 workspace_root。
- 部分成功结果可放行，但失败信息必须明确。
- 生成文件必须登记 artifact 并发事件。
- LLM 观察裁剪不能破坏 artifact 引用。
- browser_viewport 同时有事件和截图 artifact 两条通道。
- 前端 panelResolver 与后端 printer 必须识别同一事件。

## 修改检查清单

- 是否改变 workspace_root 注入？
- 是否把部分成功伪装成完全成功？
- 是否漏登记 artifact？
- 是否改变 browser_viewport 事件结构？
- 是否同步前后端识别逻辑？
