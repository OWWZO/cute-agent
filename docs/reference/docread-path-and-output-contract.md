---
title: 文档读取工具族路径与输出契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: domain docread tools + cute-tool docread service
source_zread:
supersedes:
superseded_by:
---

# 文档读取工具族路径与输出契约

## 适用范围

本文覆盖 `image_ocr`、`pdf_reader`、`word_reader`、`excel_reader`、`csv_processor`、`html_processor` 的读取侧公共契约：远端调用、workspace_root 注入、路径解析、上传 allowed roots、输出截断和失败归一化。`docs/reference/docgen-rendering-and-template-contract.md` 负责生成侧。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/docread/AbstractDocReadTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/docread/CsvProcessorTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/docread/ExcelReaderTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/docread/HtmlProcessorTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/docread/ImageOcrTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/docread/PdfReaderTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/docread/WordReaderTool.java`
  - `cute-tool/cute_tool/tool/docread/service.py`
  - `cute-tool/cute_tool/tool/docread/paths.py`
  - `cute-tool/cute_tool/api/tool.py`
- 保护测试：
  - `cute-tool/tests/test_docread_path_security.py`
  - `cute-tool/tests/test_docread_write_operations.py`
  - `cute-tool/tests/test_docread_csv_pdf.py`
  - `cute-tool/tests/test_docread_smoke.py`
- 已知漂移：
  - `docs/reference/file-and-image-tools.md` 只列工具能力，不展开路径安全与输出边界。

## Java 侧公共适配

`AbstractDocReadTool` 继承 `AbstractDocRemoteTool`：

- 默认超时 180 秒。
- 注入 `workspace_root`。
- 文件事件命令统一为“文档处理”。
- 读取结果 `data` 字段上限 12000 字符，超出时截断并追加 `...[truncated]`。
- 字符串 payload 直接截断；结构化 payload 未超限保留原对象，超限才序列化成截断字符串，避免下游读侧看到错误类型。
- `message` 字段单独保留，不放进 `data`。

## Python 侧路径解析

`paths.py` 以 request id 组织候选根目录：

- 注入的 `workspace_root` 优先级最高。
- 其他候选包括 `skilloutput/{requestId}`、`skilloutput/{requestId}/output`、docgen `OUTPUT_DIR` / `UPLOAD_DIR`、`FILE_SAVE_PATH/{requestId}` 及当前工作目录。
- request id 必须经 `safe_path_segment()` 规范化，防止目录穿越。
- 所有候选路径去重后按序检查。

输入路径：

- 相对路径在每个 root 下尝试“完整相对路径”和“文件名”两种候选。
- 返回前 `resolve()`，并检查目标是否真的位于某个允许 root 内。
- `must_exist=true` 时必须存在。

输出路径：

- 绝对路径直接拒绝。
- 相对路径经 `resolve_within_root()` 限制在 `workspace_root` 或默认 `skilloutput/{requestId}` 下。
- 输出父目录允许创建，但不能越界。

## 上传与远端服务

上传 allowed roots 与输入 roots 使用同一安全基线，但上传只允许进入输出 root。远端服务返回失败时统一归一化为工具失败结果，不能把原始异常文本直接暴露给模型。

## 关键不变量

- 输入与输出路径策略分开，不能因为“能读”就允许写。
- 所有路径都必须基于 resolve 后的真实路径判断。
- 结构化 payload 和字符串 payload 的类型语义不能混淆。
- 结果截断必须显式标记。
- 同步工具执行的失败必须归一化。

## 变更记录

- 2026-11-29：根据第 33 轮只读审计新增。
