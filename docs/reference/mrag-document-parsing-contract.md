---
title: MRAG 文档解析外部服务契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: MRAG PDF parsing + MinerU + PaddleOCR-VL
source_zread:
supersedes:
superseded_by:
---

# MRAG 文档解析外部服务契约

## 它解决什么问题

`mrag-workspace-contract.md` 覆盖上传 API、会话快照和图片索引模式，但不覆盖 PDF 解析的外部服务选择、分页阈值、轮询超时、OCR provider 和失败边界。本文补齐知识库入库最易失败的这一段。

## 适用范围

- `DocumentParser` 的统一产物结构。
- `PdfDocumentParser` 的 MinerU 主路径和本地提取兜底。
- MinerU 托管上传 / 历史 external_url 两种模式。
- PaddleOCR-VL、DeepSeek OCR、VLM OCR 的统一 OCR 接口。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `cute-tool/cute_tool/tool/mrag/document/parser.py`
  - `cute-tool/cute_tool/tool/mrag/document/mineru_client.py`
  - `cute-tool/cute_tool/tool/mrag/utils/paddle_ocr_client.py`
  - `cute-tool/cute_tool/tool/mrag/utils/ocr_utils.py`
- 保护测试：
  - `cute-tool/tests/test_mineru_client.py`
  - `cute-tool/tests/test_pdf_parser_mineru_flow.py`
  - `cute-tool/tests/test_paddle_ocr.py`

## 统一产物结构

所有解析器输出同一组稳定路径：

```text
work_dir/
  <file_name>.md
  images/
  pages/
```

`parsed_text()` 读取 markdown，`parsed_images()` 和 `parsed_pages()` 递归列出资产文件并排序。MinerU 裁出但 markdown 未引用的图片会被丢弃，只保留正文引用过的图片，避免无关碎片入库。

## MinerU 主路径

PDF 解析优先走 MinerU，失败后回退本地直接提取。两种路径产出同样的 md/images/pages 结构，调用方不感知引擎。

上传模式：

- `MINERU_UPLOAD_MODE=mineru_managed`（默认）：调用 `/file-urls/batch` 申请签名地址，PUT 上传，轮询 `/extract-results/batch/{batch_id}`。
- `external_url`：兼容历史模式，先上传对象存储，再提交外部 URL。

base URL 兼容历史 `MINERU_BASE_URL=/extract/task` 配置，会归一到 `/api/v4` 根路径。鉴权使用 `MINERU_API_KEY`，请求超时 `API_TIMEOUT` 默认 300 秒。

轮询结果时按 `data_id` 或文件名匹配当前文件；`done` / `success` / `completed` 返回 `full_zip_url`，`failed` / `error` 抛错，超时抛 `TimeoutError`。

## 分页与超时

- `SMALL_PDF_PAGE_THRESHOLD` 默认 25：页数小于等于阈值时整份提交。
- `PDF_CHUNK_SIZE` 默认 25：超过阈值时按页切块，逐块提交并合并 markdown。
- 大文件切块避免 PyMuPDF 复杂 PDF 的 `clean=True` 原生崩溃。
- `MINERU_WAIT_SECONDS_PER_PAGE` 默认 25。
- 轮询超时按页数放大：`max(300, min(page_count * per_page, 3600))`，避免 150 页 VLM 任务卡在默认 300 秒。
- 分块临时 PDF 在解析结束时统一清理。

## OCR provider

`OCR_TYPE` 决定图片 OCR 实现：

- `deepseek-ocr`：使用 `DEEPSEEK_OCR_API_KEY`、`DEEPSEEK_OCR_BASE_URL`、`DEEPSEEK_OCR_MODEL_NAME`。
- `vlm-ocr`：使用默认 `VLLMClient`，`max_tokens=1024`、`temperature=0`、非流式。
- `paddleocr-vl`：使用 `PaddleOCRClient`。
- 其他值直接报错，不静默回退。

PaddleOCR-VL 默认 job URL 为 `https://paddleocr.aistudio-app.com/api/v2/ocr/jobs`，模型默认 `PaddleOCR-VL-1.6`，轮询间隔默认 5 秒，超时默认 300 秒。支持本地文件或 http(s) URL 提交；完成后下载 jsonl，从 `layoutParsingResults[].markdown.text` 提取 markdown。可选开关包括方向分类、去扭曲和图表识别。

各 OCR 实现失败时记录日志并返回空字符串，不把 provider 异常直接抛给知识库上层。

## 图片索引模式边界

`text_proxy` 模式跳过 PDF 页面预览图片生成；`multimodal` 模式生成 pages 图像供多模态 embedding 使用。解析阶段不改变会话里已固化的 `kb_scope`。

## 关键不变量

- 所有解析器产出 md/images/pages 统一结构。
- 未引用图片不入库。
- MinerU 是 PDF 主路径，本地提取只作兜底。
- 大 PDF 必须按页切块，超时按页数放大。
- OCR provider 通过 `OCR_TYPE` 显式选择，未知值 fail-closed。
- OCR 失败返回空文本，不阻断整体解析。
- `text_proxy` 不生成页面预览图。

## 修改检查清单

- 是否改变产物目录结构或引用图片过滤规则？
- 是否改变 MinerU 上传模式或 base URL 归一化？
- 是否改变分页阈值、块大小或超时公式？
- 是否新增 OCR provider？是否同步 `OCR_TYPE` 白名单？
- 是否让 provider 异常直接打断入库？
- 是否同步三个 MRAG 解析测试？

## 相关文档

- `docs/reference/mrag-workspace-contract.md`
- `docs/reference/file-and-image-tools.md`
- `docs/reference/configuration-catalog.md`
