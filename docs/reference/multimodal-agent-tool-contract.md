---
title: multimodal_agent 远端流式检索契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-22
verified_commit: 86e17304
scope: domain multimodal agent tool
source_zread:
supersedes:
superseded_by:
---

# multimodal_agent 远端流式检索契约

## 适用范围

`multimodal_agent`（旧名 `multimodalagent_tool` 仅作为入口 alias）调用远端多模态知识检索服务，把 SSE token 流收口成同步工具结果，并把最终 Markdown 登记为 artifact。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/MultiModalAgent.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/dto/MultiModalAgentRequest.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/dto/MultiModalAgentResponse.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/model/tooloutput/MultimodalAgentToolOutput.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/MultiModalAgentToolTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/CuteConfigMultiModalAgentTest.java`
- 已知漂移：
  - 能力地图只写“多模态 RAG”，不展开工具调用边界。

## 请求与超时

- 远端响应是 SSE；工具用 future 把异步流收口成同步工具契约。
- 连接超时 30 秒。
- 总超时 10 分钟。
- `streamMode` 使用 `mode=token`、`token=10`。

## 流式展示

- 首包和后续间隔分别节流，避免每个 token 都刷前端。
- 过程阶段走 `knowledge` 事件，答案 token 继续累加到 `fullContent`。
- 只有 `stage=final` 才推送最终 Markdown 并登记 artifact，避免把图片 Markdown 等尾部片段漏掉。
- 最终 Markdown 通过 `FileArtifactUploader` 上传，并绑定当前 tool call 的 `ToolArtifactSource`。

## 失败与产物

- 解析 chunk 失败时记录原始 chunk 告警，不把半截结果当终答。
- 失败路径不注册半截 artifact。
- 成功 payload 包含 summary、markdownContent 和 fileInfo。
- fileInfo 从当前 tool call artifact source 构造。

## 关键不变量

- 过程 knowledge 与最终 Markdown 是两类事件，不能混发。
- 只有成功终态才绑定 artifact。
- 远端失败不能留下半截产物。
- 总超时与连接超时必须分开。

## 变更记录

- 2026-11-29：根据第 33 轮只读审计新增。
