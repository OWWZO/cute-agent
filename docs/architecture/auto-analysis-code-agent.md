---
title: auto_analysis 代码型数据分析 Agent 协议
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: cute-tool auto analysis + code agent + analysis ops
source_zread:
supersedes:
superseded_by:
---

# auto_analysis 代码型数据分析 Agent 协议

## 它解决什么问题

通用 data-analysis Skill 文档描述的是 Skill 调用边界。本文描述 Python 侧独立分析内核：外层模型只提交 `python_interpreter(code=...)`，内层用代码编排取数、变换、洞察、保存和 `final_answer`，最终生成 Markdown 报告。

## 适用范围

- `AutoAnalysisAgent` 的 schema 获取、上下文构建、SSE 事件与报告上传。
- `AnalysisFCCodeAgent` 的外层 Function Calling 协议与代码提取降级。
- `AnalysisPythonInterpreterTool` 的受控 Python 执行与内层工具注入。
- `analysis_ops.py` 的纯函数变换与洞察校验。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `cute-tool/cute_tool/tool/auto_analysis.py`
  - `cute-tool/cute_tool/tool/analysis_component/analysis_fc_agent.py`
  - `cute-tool/cute_tool/tool/analysis_component/analysis_ops.py`
  - `cute-tool/cute_tool/tool/analysis_component/analysis_tool.py`
- 保护测试：
  - `cute-tool/tests/test_auto_analysis_report.py`
  - `cute-tool/tests/test_analysis_fc_stream.py`
  - `cute-tool/tests/test_analysis_fc_extract_code.py`
  - `cute-tool/tests/test_analysis_ops.py`

## 总体链路

1. `AutoAnalysisAgent.run` 调用 `get_schema`，得到 `schemaInfo`。
2. 构建 `AnalysisContext`：任务、requestId、队列、模型编码、业务知识、schema。
3. 渲染 `analysis_auto_prompt`，注入 schema、业务知识、当前日期和数据量上限。
4. `create_agent` 注入内层工具并创建 `AnalysisFCCodeAgent`。
5. Agent 在受控阻塞线程中同步运行，步骤事件经 `asyncio.run_coroutine_threadsafe` 回投到外层事件循环。
6. 最终结论渲染为 Markdown 报告并上传，随后推送分析结论与 `isFinal` 事件，最后写入 `[DONE]`。

报告上传失败只记异常，`file_info` 置空，不能覆盖已经得到的分析结论。

## 内外两层协议

外层 FC 工具只有一个：`python_interpreter`。它的 `code` 参数是完整 Python 代码。系统提示强制要求：

- 每一步都通过 `python_interpreter` 提交代码。
- 禁止只输出 Markdown 结论，结论必须在代码里调用 `final_answer(...)`。
- 业务工具只能在代码内调用：`get_data(query: str)`、`data_trans(...)`、`insight_analysis(...)`、`save_insight(...)`、`final_answer(...)`。
- 变量跨步保留；Thought 用中文，code 用 Python。

内层工具被注入 `LocalPythonExecutor`。授权导入为 pandas、numpy、statsmodels、scipy、sklearn 及其允许的子模块。代码异常作为 observation 返回；取数失败由 `context.data_fetch_error` 转成终止事件，避免继续在坏数据上推理。

## 代码提取降级顺序

`extract_code_from_message` 按兼容优先级返回 `(code, source)`：

1. `tool_calls` 中的 `python_interpreter` 或参数含 `code` 的任意函数。
2. Markdown ```python 代码块。
3. `<code>...</code>` 标签。
4. 纯文本且 AST 可解析，并包含 `get_data` / `save_insight` / `final_answer` / `import` / `print(` 等 token。
5. 明显是结论的文本包装成 `final_answer(...)`。

解析不到代码时不直接结束：把原回复和修复提示写回消息历史，要求模型重新按唯一协议提交代码。达到 `max_steps`（缺省 `10`）仍未 `final_answer` 时，返回结构化失败结论，不能让 SSE 调用方无限等待。

## 流式事件

`AnalysisStepEvent` 包含 `step`、`thought`、`code`、`observation`、`is_final`、`output`。`AutoAnalysisAgent` 把它们投影成 Markdown 片段：

- 分析任务标题与分析过程标题。
- 每一步的 Thought、`python` 代码块、最多 `2500` 字符的执行结果预览。
- `final_answer` 触发后写“分析结论”、最终文本、附件信息和 `isFinal: true`。
- 异常路径写 `{"error": "..."}` 的终态事件。

## SSE 聚合与模型配置

`chat_completion_with_tools` 使用 OpenAI 兼容 Chat Completions 流式接口，`tool_choice = auto`、`temperature = 0`、`stream = true`。`_merge_chat_completion_stream` 聚合分片内容、tool_calls 参数、metadata 和 finish_reason，并兼容旧版 `function_call` 增量。

模型来自 `ANALYSIS_MODEL` → `DEFAULT_MODEL` → `gpt-4.1`；API base 来自 `OPENAI_BASE_URL`，key 来自 `OPENAI_API_KEY`，超时来自 `LLM_TIMEOUT`，缺省 `600000` 毫秒。

## 纯分析函数边界

`analysis_ops.py` 不依赖 smolagents、cute_tool 运行时和日志上下文，可原样放进 E2B 沙箱。

- `transform_data` 支持 `rate`、`rank`、`increase`、`sub_avg`；数量型指标用 `sum`，比率型用 `max`。
- `analyze` 校验 DataFrame 非空、breakdown / measure 列存在且不同、measure 为数值列且无 NaN、`measure_type` 为 `quantity` 或 `ratio`、方法存在于 `InsightFactoryDict`。
- `Trend` / `ChangePoint` 会按首值长度推断时间格式，无法解析时给出可读错误。

## 关键不变量

- 外层只有 `python_interpreter` 一个 FC 工具。
- 业务工具只能在代码沙箱内调用。
- `get_data` 必须接受非空 query 字符串。
- 取数失败短路，不继续生成伪结论。
- 报告上传失败不覆盖分析结论。
- 未 `final_answer` 必须有有界终止事件。

## 修改检查清单

- 是否改变外层工具协议或系统提示？
- 是否新增内层工具？是否同步工具注入和提示签名？
- 是否改变代码提取顺序？
- 是否改变流事件字段或截断长度？
- 是否改变变换 / 洞察的输入校验？
- 是否同步四个 Python 测试？

## 相关文档

- `docs/architecture/dataquery-rag.md`
- `docs/architecture/dataquery-and-get-data-landing.md`
- `docs/reference/cute-tool-runtime-contracts.md`
- `docs/reference/skill-script-runtime-contract.md`
