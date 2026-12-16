---
title: Message 复制与 Handoff 字段保真契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: domain message copy and handoff
source_zread:
supersedes:
superseded_by:
---

# Message 复制与 Handoff 字段保真契约

## 适用范围

`Message.copyOf` 与 `mergeHandoffIntoTail` 支撑 working memory compaction、provider state 隔离和后台通知合并；复制或合并时不能泄漏隐藏字段，也不能丢掉必要的模型字段。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/WorkingMemoryCompactor.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LLM.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionContextCompactionServiceImpl.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/MessageCopyOfTest.java`
- 已知漂移：
  - 稳定文档只有无关的 `copyOf` 字样，没有字段级专题。

## 必须保真字段

复制与 handoff 合并必须保留：

- `role`
- `originMessageKey`
- `modelOnly`
- `content`
- `reasoningContent`
- `modelContent`（有序内容块：text / image / file / video / resource_link）
- `toolCallId`
- `toolCalls`

`modelOnly` 表示消息只对模型可见，不能因为合并到可见 tail 而泄漏或丢失；
reasoning、内容块和 toolCalls 也不能在压缩时丢掉。图片、视频、文件和资源链接
不再拆成独立旁挂字段，统一由 `ModelContent` 保真复制。

## 关键不变量

- 复制是字段级复制，不是只复制 content。
- provider state 依赖 `originMessageKey`。
- 隐藏消息标记必须随消息走。
- 多模态内容块和多工具调用字段不能被 handoff 合并吞掉。

## 变更记录

- 2026-11-29：根据第 36 轮只读审计新增。
- 2026-12-16：`base64Image` 旁挂字段改为 `modelContent` 有序内容块。
