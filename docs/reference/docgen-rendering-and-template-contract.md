---
title: DocGen 渲染、模板与远程资源安全契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: cute-tool docgen renderers + templates + filler security
source_zread:
supersedes:
superseded_by:
---

# DocGen 渲染、模板与远程资源安全契约

## 它解决什么问题

`file-and-image-tools.md` 只列 DocGen 工具名和粗粒度边界。本文补齐渲染格式注册表、未知格式 fail-closed、可复用模板、Jinja2 沙箱、远程模板地址校验、主题路径防护和 Excel 字体 / 图表输出契约。

## 适用范围

- `document_generate`、`slides_generate`、`excel_generator`、`template_filler`。
- `document_template`、`theme_designer` 元数据工具。
- 模板与主题的安全存储和实例化。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `cute-tool/cute_tool/tool/docgen/service.py`
  - `cute-tool/cute_tool/docgen/renderers/registry.py`
  - `cute-tool/cute_tool/docgen/templates.py`
  - `cute-tool/cute_tool/api/tool.py`
- 保护测试：
  - `cute-tool/tests/test_docgen_service_security.py`
  - `cute-tool/tests/test_docgen_template_security.py`
  - `cute-tool/tests/test_docgen_renderer_registry.py`
  - `cute-tool/tests/test_docgen_charts.py`
  - `cute-tool/tests/test_docgen_inline.py`

## 渲染格式

renderer 注册表集中声明格式到模块 / 函数的映射，并按需 import，避免可选依赖缺失拖垮所有格式。

- `DocumentSpec` 支持：`pdf`、`docx`、`html`、`markdown`，`md` 是 `markdown` 别名。
- `pptx` 使用 `DeckSpec`，不参与普通 `DocumentSpec` 分派。
- 未知格式抛 `ValueError`，不再回退 markdown，避免写错格式静默产出错误产物。

## 模板契约

DocTemplate 是 YAML 中的命名参数化骨架：

- `kind` 为 `document` 或 `deck`。
- document 存 markdown body，deck 存 SlideSpec-shaped slides。
- `variables` 声明 name、description、default、required。
- `defaults` 保存 toc、cover、header、footer、aspect 等生成参数。

渲染使用 Jinja2 `SandboxedEnvironment` + `StrictUndefined`：

- 缺必填变量直接失败。
- 拼写错误尽早失败。
- 模板不能访问任意 Python 对象。
- 额外变量允许存在，兼容模板渐进演进。
- deck 的 Jinja 在字符串字段中递归渲染，保持结构形状；document 渲染内容字符串。

保存模板前必须用默认 / 占位变量试渲染，并按真实 Document / Deck IR 校验；空内容或非法 deck 直接拒绝。模板名通过 `safe_path_segment` 校验，路径读取通过 `resolve_within_root` 限制在模板目录内。

## 远程模板与主题边界

`template_filler` 的 `template_source` 支持 `string`、`file`、`url`：

- `file` 使用模板文件所在父目录作为 FileSystemLoader，并保留文件名。
- `url` 只允许 http(s)，必须有 host。
- 私有 / 内网模板地址被拒绝。
- 远程请求不跟随重定向，超时 30 秒。
- 模板变量未定义时返回明确错误。

主题设计器支持内置主题和自定义主题；保存前按 theme schema 校验并跑 lint。自定义主题通过安全名称与根目录约束，不能借主题名逃逸路径。

## Excel 输出

Excel 生成器支持样式、条件格式和图表。默认字体按 preset 选择：`financial` 用 Arial，其他用 Calibri；公式单元格用蓝色字体，普通单元格用黑色。图表类型白名单包括 area / bar / line / pie，column 会映射为 openpyxl `col`。未知图表类型跳过，不构造异常对象。

中文字体可通过主题或显式 `font_name` / `east_asia_font` 指定；未指定时遵循 preset 默认，不承诺所有平台字体一致。

## 关键不变量

- 未知文档格式 fail-closed。
- 模板渲染使用沙箱和 StrictUndefined。
- 模板保存前必须通过真实 IR 试渲染。
- 模板名和路径不能逃逸存储目录。
- 远程模板只允许公网 http(s)，不跟随重定向。
- 主题必须 schema 校验 + lint。
- 产物 upload 失败只记录 warning，不影响生成结果本身。

## 修改检查清单

- 是否新增 renderer？是否同步 `SUPPORTED_FORMATS` 和错误提示？
- 是否让未知格式回退 markdown？
- 是否改变 Jinja 环境或变量必填规则？
- 是否放宽远程模板 host / redirect / timeout 限制？
- 是否改变主题路径或 schema 校验？
- 是否同步 docgen 安全测试与图表测试？

## 相关文档

- `docs/reference/file-and-image-tools.md`
- `docs/reference/file-service-artifact-publishing-contract.md`
- `docs/reference/tool-catalog.md`
