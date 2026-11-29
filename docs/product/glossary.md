---
title: 产品术语表
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: product + architecture
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 产品术语表

## 适用范围

本文统一 Cute-agent 文档里反复出现的术语，避免同一个词在不同文档中含义漂移。

## 核心术语

| 术语 | 含义 | 不要误解为 |
|---|---|---|
| Cute-agent | Java Agent Runtime + Python Tool Runtime + React 工作台组成的集成系统 | 单个 Spring Boot 应用 |
| Agent Runtime | Java 侧负责会话、编排、HITL、Ledger 和工具调度的运行时 | Python 工具服务 |
| Tool Runtime | `cute-tool` 中负责 DeepSearch、RAG、沙箱、文档生成等能力的 Python 运行时 | Java 后端的一个包 |
| Session | 用户会话，是跨 run 的稳定身份 | 单次 LLM 对话消息 |
| Run | 一次请求对应的 Agent 执行，拥有独立状态和 requestId | 一次工具调用 |
| `requestId` | 单次请求身份，连接 POST、SSE 和 Ledger | SSE 游标 |
| `itemId` | 时间线卡片的稳定身份 | 数组下标或消息时间戳 |
| `eventSeq` | 会话级 SSE 传输游标 | 业务终态 |
| Execution Ledger | 执行事实真相源，覆盖 Session、Run、LLM、Tool、Artifact、Timeline | 日志表集合 |
| Working Memory | 下一轮 prompt 的上下文投影 | 历史回放本体 |
| Long-term Memory | 跨会话的稳定事实和偏好 | 完整聊天记录 |
| HITL | Agent 让出控制权，等用户决策后续跑 | 普通追问 |
| Session Inbox | 后台任务跨 run、跨重启回传结果的事实源 | 内存队列 |
| SubAgent | 独立会话中的子 Agent，不是父会话里的临时片段 | UI 卡片 |
| Skill | 可被检索、加载和在沙箱中执行的程序性记忆包 | 普通 Markdown 说明 |
| MCP Tool | 通过 MCP 协议发现并调用的外部工具 | Java 内置工具 |
| Artifact | Agent 产出并登记的文件或交付物 | 任意临时文件 |
| Timeline Item | 前端时间线中的稳定事实单元 | SSE 传输帧 |

## 证据

- `docs/product/capability-map.md`
- `docs/architecture/data-model.md`
- `docs/architecture/timeline-render-contract.md`
