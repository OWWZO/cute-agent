---
title: MRAG 多模态知识库工作台契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: cute-tool MRAG document + session + query API and UI service
source_zread:
supersedes:
superseded_by:
---

# MRAG 多模态知识库工作台契约

## 它解决什么问题

说明 MRAG 工作台怎样管理知识库文件、持久化会话、执行流式问答，以及图片索引模式怎样影响多模态召回。

## 适用范围

- `/documents/*` 文档与知识库管理接口。
- `/mrag/sessions/*` 会话历史接口。
- `/v1/mrag` 流式问答出口。
- 前端 `ui/src/services/mragWorkspace.ts`。
- 图片索引模式开关。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `cute-tool/cute_tool/tool/mrag/api/routes/document.py`
  - `cute-tool/cute_tool/tool/mrag/api/routes/history.py`
  - `cute-tool/cute_tool/api/tool.py`
  - `cute-tool/cute_tool/tool/mrag/runtime_mode.py`
  - `ui/src/services/mragWorkspace.ts`
- 保护测试：
  - `cute-tool/tests/test_mrag_api.py`
  - `cute-tool/tests/test_mrag_document_routes.py`
  - `cute-tool/tests/test_mrag_history_routes.py`

## 字段 / 契约来源

文档接口支持 PDF、DOCX、TXT、Markdown、JPEG/PNG/GIF/BMP/WebP/TIFF，单文件最大 50MB。上传优先按 content_type 识别，失败时回退后缀；全文就绪状态分为 `READY`、`PROCESSING`、`FAILED`、`UNAVAILABLE`，全文格式固定为 markdown。

会话接口固化 `kb_scope` 和 `cover_kb_id`：创建会话时一次快照知识库范围，后续 turn 引用快照，避免用户改选知识库后历史漂移。列表只返回摘要，详情才读取 turns；删除会话同时清理 turns。

流式查询把结果包装成 OpenAI-compatible chunk，`model` 为 `mrag-agent`，`finishReason` 在末尾给出。前端 service 统一解析 `{ code, data }` 包装、错误文本和 SSE chunk。

图片索引模式由 `MRAG_IMAGE_INDEX_MODE` 控制，支持 `multimodal` 与 `text_proxy`，默认 `multimodal`。只有 `multimodal` 启用图片/页面向量和多模态 embedding。

## 默认值与不变量

- 不支持的文件类型必须在上传前返回 400，不能上传后才解析失败。
- RUNNING 状态若 worker pid 已失效，要在列表/全文读取时补标 FAILED。
- 会话的 kb_scope 是历史快照，不被后续选择覆盖。
- 删除会话必须同时删除 turns。
- `MRAG_IMAGE_INDEX_MODE` 非法值必须启动期报错，不能静默回退。
- `.pyc` 与缓存目录不是代码簇，不纳入文档维护。

## 修改检查清单

- 是否改变支持的文件类型或大小上限？
- 是否改变会话快照语义？
- 是否改变 SSE chunk 字段？
- 是否新增图片索引模式？
- 是否同步前端类型映射？
