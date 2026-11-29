---
title: 文档生成与产物交付
type: explanation
status: archived
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
scope: zread-import
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---
当前位置：[文档生成与产物交付](./24-wen-dang-sheng-cheng-yu-chan-wu-jiao-fu.md)（You are currently here）。本页聚焦一个可验证的工程问题：Agent 生成的文件如何从模型参数变成可预览、可下载、可回放的产物。全链路可以归纳为三条架构假设：生成输入先归一化为中间表示，再由格式渲染器落盘；落盘文件通过统一 `fileInfo` 协议上传到文件服务；Java 运行时把 `fileInfo` 登记为 artifact，并向前端发送文件事件。Sources: [model.py](cute-tool/cute_tool/docgen/model.py), [registry.py](cute-tool/cute_tool/docgen/renderers/registry.py), [service.py](cute-tool/cute_tool/tool/docgen/service.py), [AbstractDocRemoteTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/doc/AbstractDocRemoteTool.java)

## 1. 能力边界与核心对象

文档生成能力由 Java 侧的六个工具适配器和 Python 侧的 `cute-tool` 工具族共同组成：`document_generate`、`slides_generate`、`excel_generator`、`template_filler`、`document_template`、`theme_designer`。Java 负责工具 schema、运行时上下文注入、远端调用与产物登记；具体渲染、模板处理、文件落盘与文件服务交互由 `cute-tool` 完成。Sources: [api/tool.py](cute-tool/cute_tool/api/tool.py), [AbstractDocRemoteTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/doc/AbstractDocRemoteTool.java)

文档类产物以 `DocumentSpec` 为中间表示，幻灯片以 `DeckSpec` 为中间表示。Markdown 输入和结构化 `blocks` 输入最终都会归一到 Pydantic 模型，再交给 renderer；模型配置 tolerant（`extra="ignore"`），用于吸收 Agent 生成的 JSON 中常见的多余字段。Sources: [model.py](cute-tool/cute_tool/docgen/model.py), [service.py](cute-tool/cute_tool/tool/docgen/service.py), [service.py](cute-tool/cute_tool/tool/docgen/service.py)

产物交付的核心不是“把文件写到磁盘”，而是把本地文件转换为稳定的访问引用。这里的关键协议字段是 `outputPath` 与 `fileInfo`：前者用于服务端定位真实文件，后者携带 `fileName`、`ossUrl`、`domainUrl`、`downloadUrl`、`fileSize`，供 Java 登记 artifact 和前端展示。Sources: [service.py](cute-tool/cute_tool/tool/docgen/service.py), [api/tool.py](cute-tool/cute_tool/api/tool.py)

## 2. 架构总览

阅读下图时，先抓住三个层次：Java 工具层只做协议适配与产物登记，Python 工具层负责生成和上传，文件服务层负责存储、预览和下载。`fileInfo` 是跨层契约，artifact 是 Java 运行时的归属记录，file 事件是面向前端的实时展示通道。Sources: [AbstractDocRemoteTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/doc/AbstractDocRemoteTool.java), [api/tool.py](cute-tool/cute_tool/api/tool.py)

```mermaid
flowchart LR
    A[Agent / LLM tool call] --> B[Java docgen tool\nAbstractDocGenTool]
    B --> C[POST /v1/tool/*\nrequestId + params]
    C --> D[_DOCGEN_TOOLS\nrunner lookup]
    D --> E[Python docgen service\nresolve_output_path + runner]
    E --> F[IR model\nDocumentSpec / DeckSpec]
    F --> G[Renderer registry\npdf / docx / html / markdown / pptx]
    G --> H[Local output file\nrequest_id isolated directory]
    H --> I[upload_file_by_path\nregister or multipart upload]
    I --> J[File service\nupload_file_data / register_file]
    J --> K[fileInfo\nfileName + urls + size]
    K --> L[Java ArtifactRegistry\nregisterGeneratedArtifact]
    L --> M[file SSE event\n实时展示]
    L --> N[summary context / replay\n历史引用]
```

这张图也解释了为什么本页不把“流式渲染组件”作为主体：文档生成链路在发出 file 事件和 artifact 引用后已经完成交付，前端如何把事件渲染成卡片属于 [React 工作台与流式渲染](./25-react-gong-zuo-tai-yu-liu-shi-xuan-ran.md)，而预览器内部行为属于 [文件预览与历史回放前端](./27-wen-jian-yu-lan-yu-li-shi-hui-fang-qian-duan.md)。Sources: [AbstractDocRemoteTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/doc/AbstractDocRemoteTool.java), [file_manage.py](cute-tool/cute_tool/api/file_manage.py)

## 3. 从输入到中间表示

`generate_document` 的输入有两路：`content` 作为 Markdown 文本，支持 YAML front matter 与代码块；`blocks` 作为结构化块数组，追加在 Markdown 解析结果之后。若两者都为空则直接报错；front matter 中的标题、主题、页眉页脚、页码、水印等字段会在显式参数缺失时回填到工作参数中。Sources: [service.py](cute-tool/cute_tool/tool/docgen/service.py)

格式解析遵循明确规则：`format` 优先；未提供时从 `output_path` 后缀推断；仍无法推断则默认 `pdf`。如果格式与后缀不一致，服务会按目标格式重写后缀；未知格式抛错，而不是静默降级。Sources: [service.py](cute-tool/cute_tool/tool/docgen/service.py), [renderers/registry.py](cute-tool/cute_tool/docgen/renderers/registry.py)

内容块模型覆盖了报告类产物的常见表达需求，包括标题、段落、列表、表格、图片、代码、引用、提示框、图表、指标卡和分隔线。表格模型还包含千分位、合计行、斑马纹、列宽等企业级排版选项；图表模型支持 `bar`、`line`、`pie`、`scatter`、`area`、`barh`。Sources: [model.py](cute-tool/cute_tool/docgen/model.py)

| 输入形态 | 入口参数 | 归一化对象 | 典型用途 |
|---|---|---|---|
| Markdown 正文 | `content` | `DocumentSpec.blocks` | 报告、说明文档、论文式正文 |
| 结构化块 | `blocks` | 具体 Block 模型 | 精确控制表格、图表、指标卡、提示框 |
| YAML front matter | `content` 顶部元数据 | `DocumentSpec` 顶层字段 | 标题、作者、主题、目录、页眉页脚 |
| 幻灯片数组 | `slides` | `DeckSpec` | PPTX 演示文稿 |
| 工作簿配置 | `sheets` | openpyxl `Workbook` | Excel 多表、图表、公式、条件格式 |
Sources: [service.py](cute-tool/cute_tool/tool/docgen/service.py), [service.py](cute-tool/cute_tool/tool/docgen/service.py), [service.py](cute-tool/cute_tool/tool/docgen/service.py)

工具 schema 对模型给出了更具体的约束：文档生成支持 GFM 表格、任务列表、图片、引文、LaTeX、脚注、定义列表、YAML front matter、`chart` / `metrics` / `checklist` 代码块，以及目录、封面、页眉页脚、水印、加密、合并 PDF 和主题。图表必须使用文档自身的 chart JSON，而不是 ECharts 的 `xAxis` / `series.data` / `title.text` 结构。Sources: [DocumentGenerateTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/docgen/DocumentGenerateTool.java), [DocumentGenerateTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/docgen/DocumentGenerateTool.java)

## 4. 渲染器注册表与产物类型

渲染器采用注册表而非分散的 `if/else`：`_RENDERER_SPECS` 把格式名映射到模块路径和函数名，`get_renderer` 在调用时按名导入。这样新增格式只需要登记一行，并且某个可选渲染依赖缺失时不会阻塞其他格式。Sources: [renderers/registry.py](cute-tool/cute_tool/docgen/renderers/registry.py), [renderers/registry.py](cute-tool/cute_tool/docgen/renderers/registry.py)

| 工具 | Python runner | 主要产物 | 备注 |
|---|---|---|---|
| `document_generate` | `run_document_generate` | PDF / DOCX / HTML / Markdown | 数据输入为 `content` 与 `blocks` |
| `slides_generate` | `run_slides_generate` | PPTX | 使用 `DeckSpec`，强制后缀为 `.pptx` |
| `excel_generator` | `run_excel_generator` | XLSX / XLSM | 支持公式、图表、条件格式、数据验证 |
| `template_filler` | `run_template_filler` | 文本类输出 | 返回 `rendered`，同时可写文件 |
| `document_template` | `run_document_template` | 模板元数据或基于模板生成的文件 | `save/list/get/delete/preview/generate` |
| `theme_designer` | `run_theme_designer` | 主题元数据 | `create/save/list/get/delete`，无文件上传 |
Sources: [api/tool.py](cute-tool/cute_tool/api/tool.py), [service.py](cute-tool/cute_tool/tool/docgen/service.py), [service.py](cute-tool/cute_tool/tool/docgen/service.py), [service.py](cute-tool/cute_tool/tool/docgen/service.py)

文档 renderer 的公共签名是 `(spec, output_path) -> dict`。注册表把 `md` 作为 `markdown` 别名，但 `pptx` 虽签名形状一致，入参类型不同，因此只在按名取用时登记，不参与 `DocumentSpec` 分派。Sources: [renderers/registry.py](cute-tool/cute_tool/docgen/renderers/registry.py), [tests/test_docgen_renderer_registry.py](cute-tool/tests/test_docgen_renderer_registry.py)

Excel 生成是同步路径，不依赖 LibreOffice 重算。它围绕 openpyxl 构建工作簿，支持多 sheet、列宽行高、冻结窗格、自动筛选、公式、合并单元格、数据验证、样式、图表和条件格式，并统计生成的 sheet、行、单元格、图表、公式和验证数量。Sources: [service.py](cute-tool/cute_tool/tool/docgen/service.py), [service.py](cute-tool/cute_tool/tool/docgen/service.py)

模板填充使用 Jinja2，支持 `string`、`file`、`url` 三类模板来源，变量可来自 `variables` 或 JSON / YAML 数据文件。`template_filler` 特殊之处在于同时保留 `rendered` 文本与文件引用：前者服务于 Agent 立即读取，后者服务于下载和预览。Sources: [service.py](cute-tool/cute_tool/tool/docgen/service.py), [service.py](cute-tool/cute_tool/tool/docgen/service.py), [service.py](cute-tool/cute_tool/tool/docgen/service.py)

## 5. 输出路径、隔离与上传降级

生成产物按 `request_id` 隔离。`resolve_output_path` 会对 request id 做路径段清洗，在 `OUTPUT_DIR` 下创建请求子目录，再对文件名取 basename、替换 Windows 保留字符并校验扩展名，避免用户传入的 `output_path` 穿越目录。Sources: [service.py](cute-tool/cute_tool/tool/docgen/service.py), [tests/test_docgen_service_security.py](cute-tool/tests/test_docgen_service_security.py)

输出根目录来自 `CUTE_DOCGEN_OUTPUT_DIR`，未配置时落到当前工作目录下的 `skilloutput/docgen`。字体、上传、知识库、模板样式目录则围绕 `CUTE_DOCGEN_HOME` 或旧环境变量展开，启动期以 best-effort 方式创建目录，权限不足时保留配置并让具体工具返回可诊断错误。Sources: [paths.py](cute-tool/cute_tool/docgen/paths.py)

渲染成功与上传成功是两个独立结果。`_upload_result` 在上传异常时记录 warning，仍返回 `outputPath`、渲染统计、warnings 和 message；因此本地开发或离线任务可以继续消费本地文件，但 `fileInfo` 会为空。Java 侧只有解析到 `fileInfo` 才会登记 artifact 和发送 file 事件。Sources: [service.py](cute-tool/cute_tool/tool/docgen/service.py), [AbstractDocRemoteTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/doc/AbstractDocRemoteTool.java)

## 6. 产物交付时序

阅读下面时序图时，把 `fileInfo` 看作分界线：分界线左侧解决“文件在哪里、如何上传”，右侧解决“谁拥有这个文件、前端如何看到它”。Java 不直接依赖渲染器，Python 也不直接决定 artifact 归属，两端通过 camelCase 的 `fileInfo` 协议解耦。Sources: [service.py](cute-tool/cute_tool/tool/docgen/service.py), [api/tool.py](cute-tool/cute_tool/api/tool.py), [AbstractDocRemoteTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/doc/AbstractDocRemoteTool.java)

```mermaid
sequenceDiagram
    participant Agent as LLM / Agent
    participant JTool as Java docgen tool
    participant Route as FastAPI /v1/tool
    participant Runner as docgen runner
    participant Render as Renderer + local file
    participant Upload as upload_file_by_path
    participant FStore as File service
    participant Artifact as Java ArtifactRegistry
    participant UI as Frontend

    Agent->>JTool: tool call with params
    JTool->>Route: POST endpoint + requestId
    Route->>Runner: _DOCGEN_TOOLS lookup
    Runner->>Render: resolve path + generate
    Render-->>Runner: output_path + stats
    Runner->>Upload: upload local file
    alt shared storage
        Upload->>FStore: register_file
    else remote upload
        Upload->>FStore: upload_file_data
    end
    FStore-->>Upload: preview/download URLs
    Upload-->>Runner: fileInfo
    Runner-->>Route: outputPath + fileInfo
    Route-->>JTool: camelCase JSON
    JTool->>Artifact: registerGeneratedArtifact(source, file)
    JTool->>UI: file event with fileInfo
    JTool-->>Agent: short data with produced_files
```

文件服务有三种关键入口：二进制上传 `/upload_file_data`、已有本地文件登记 `/register_file`、按 request 聚合列表 `/get_file_list`。上传和登记都会返回预览地址与下载地址；列表接口用于按会话聚合文件或按 `file_id` 精确过滤。Sources: [file_manage.py](cute-tool/cute_tool/api/file_manage.py), [file_manage.py](cute-tool/cute_tool/api/file_manage.py)

`upload_file_by_path` 会根据存储目标选择路径：HTTP 文件服务且本地文件与服务共享存储根时，只调用登记接口写入元数据；否则走 multipart `/upload_file_data`；非 HTTP 存储则把文件复制到本地存储根。成功后会回读预览和下载链接，HTTP 非 2xx 直接视为验证失败。Sources: [file_util.py](cute-tool/cute_tool/util/file_util.py), [file_util.py](cute-tool/cute_tool/util/file_util.py), [tests/test_artifact_url_verification.py](cute-tool/tests/test_artifact_url_verification.py)

Java 侧在 `AbstractDocRemoteTool` 中统一兼容 camelCase 与 snake_case 的 `fileInfo` 字段，构造 `File` 对象并调用 `registerGeneratedArtifact`。随后发送 `file` 事件，事件里包含 `command`、`fileInfo`、`toolCallId` 和 `toolName`；返回给 LLM 的 `data` 只保留短引用 `produced_files`，避免长 URL 和大段文本污染下一轮上下文。Sources: [AbstractDocRemoteTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/doc/AbstractDocRemoteTool.java), [AbstractDocRemoteTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/doc/AbstractDocRemoteTool.java)

`ToolArtifactRegistry` 是运行期产物登记簿，绑定关系由 `ToolArtifactSource` 和 `File` 组成，去重键包含工具调用 ID、工具名、文件名、相对路径、URL 和内部文件标记。它对外提供按工具调用查询和可见绑定列表，作为后续总结上下文与历史回放引用的来源。Sources: [ToolArtifactRegistry.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/artifact/ToolArtifactRegistry.java), [ToolArtifactSource.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/artifact/ToolArtifactSource.java)

产物格式化器负责把 artifact 转成两类文本：给用户看的“关联文件”摘要，以及给总结 Agent 使用的结构化上下文。后者包含 `filePath`、`toolName`、`fileName`、`fileDesc`、`fileUrl`，并对换行和控制字符做单行化处理，避免伪造出新的字段行。Sources: [ToolArtifactFormatter.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/artifact/ToolArtifactFormatter.java), [ToolArtifactFormatter.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/artifact/ToolArtifactFormatter.java)

## 7. 预览与下载语义

下载接口 `/download/{file_id}/{file_name:path}` 先按 request 和文件名解析元数据，再用 `FileResponse` 返回文件。当前协议里路径参数 `file_id` 实际承载的是 `request_id`，查询层会优先命中相对路径 file id，再回退 basename 和历史算法，这是历史兼容而不是新的身份设计。Sources: [file_manage.py](cute-tool/cute_tool/api/file_manage.py), [file_manage.py](cute-tool/cute_tool/api/file_manage.py), [file_manage.py](cute-tool/cute_tool/api/file_manage.py)

预览接口 `/preview/{file_id}/{file_name:path}` 根据扩展名设置 content type：HTML 为 `text/html`，Markdown 为 `text/markdown`，GLB / GLTF 有专门 MIME，未知类型走附件下载。HTML 预览注入 CSP sandbox，允许脚本、表单、弹窗和同源访问，但不把生成页面提升为完全可信的宿主页面。Sources: [file_manage.py](cute-tool/cute_tool/api/file_manage.py)

预览响应带 ETag 与 `Cache-Control: private, no-cache`，内容未变时返回 304；带 `Range` 的请求不会走 304 分支，以保证 pdf.js 分段拉取可用。Agent 生成的 HTML 若使用了 Three.js 但没有显式引入脚本，预览层还会在 `head` 中注入旧版全局 Three.js runtime。Sources: [file_manage.py](cute-tool/cute_tool/api/file_manage.py), [file_manage.py](cute-tool/cute_tool/api/file_manage.py), [file_manage.py](cute-tool/cute_tool/api/file_manage.py)

## 8. 安全边界与失败处理

路径安全是本页最重要的硬约束：request id 和文件名都被清洗到输出根目录内，扩展名只允许字母数字。回归测试明确验证 `request_id=".."` 和恶意扩展名不能逃出输出根目录；渲染注册表测试则验证未知格式会抛错，不会静默回退到 Markdown。Sources: [service.py](cute-tool/cute_tool/tool/docgen/service.py), [tests/test_docgen_service_security.py](cute-tool/tests/test_docgen_service_security.py), [tests/test_docgen_renderer_registry.py](cute-tool/tests/test_docgen_renderer_registry.py)

远程模板 URL 有独立的 SSRF 防护：仅允许 http/https，仅允许 80/443 端口，域名必须解析到公网地址，连接会 pin 到已校验 IP，禁止重定向，并且不信任环境代理。模板执行本身使用 Jinja2 `SandboxedEnvironment`，`strict_mode`、`autoescape`、`trim_blocks` 等由参数控制。Sources: [service.py](cute-tool/cute_tool/tool/docgen/service.py), [service.py](cute-tool/cute_tool/tool/docgen/service.py), [service.py](cute-tool/cute_tool/tool/docgen/service.py)

生成侧把“带 `fileInfo` 的部分成功”视为可交付成功。原因是 cute-tool 可能因 lint warnings 等非致命问题返回 `success=false`，但文件已经产出；Java 侧因此不会丢弃 artifact。返回给 LLM 的 observation 会对长字段和 `rendered` 做截断，完整交付物仍通过 artifact 引用消费。Sources: [AbstractDocGenTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/docgen/AbstractDocGenTool.java), [AbstractDocRemoteTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/doc/AbstractDocRemoteTool.java)

| 现象 | 直接原因 | 处理建议 |
|---|---|---|
| `Unsupported document format` | `format` 不在注册表，或后缀与格式不匹配 | 使用 `pdf/docx/html/markdown`，`pptx` 走 `slides_generate`，`xlsx` 走 `excel_generator` |
| 有 `outputPath` 但没有 `fileInfo` | 上传不可用、文件不存在或验证失败 | 检查文件服务地址、文件是否存在、预览/下载 URL 是否可达 |
| Java 侧没有文件事件 | `fileInfo` 为空或 `fileName` 缺失 | 检查 Python 返回的 `fileInfo` 与 camelCase 归一化结果 |
| 预览 404 | request 与文件名未命中元数据，或真实文件不存在 | 按 request 查 `/get_file_list`，确认 `file_id` 实际传的是 request id |
| Markdown 图表变成代码块 | 使用了 ECharts option 结构 | 改为文档 chart JSON，并使用 ```chart 代码块 |
Sources: [renderers/registry.py](cute-tool/cute_tool/docgen/renderers/registry.py), [service.py](cute-tool/cute_tool/tool/docgen/service.py), [AbstractDocRemoteTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/doc/AbstractDocRemoteTool.java), [file_manage.py](cute-tool/cute_tool/api/file_manage.py), [DocumentGenerateTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/docgen/DocumentGenerateTool.java)

## 9. 调试时关注的关键配置

输出目录由 `CUTE_DOCGEN_OUTPUT_DIR` 决定，默认值为当前工作目录下的 `skilloutput/docgen`；字体、上传、知识库和样式目录由 `CUTE_DOCGEN_HOME` 及其兼容变量决定。Java 调用远端 docgen 工具时依赖 `autobots.autoagent.code_interpreter_url`，未配置会直接返回工具执行失败。Sources: [paths.py](cute-tool/cute_tool/docgen/paths.py), [AbstractDocRemoteTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/doc/AbstractDocRemoteTool.java)

文件服务地址由 `file_util` 的存储目标抽象消费：HTTP 端点走 `/upload_file_data` 或 `/register_file`，本地模式则复制或写入本地存储根。URL 回读验证对 HTTP 地址生效，测试使用 `FILE_SERVER_URL` 模拟文件服务的预览和下载链接。Sources: [file_util.py](cute-tool/cute_tool/util/file_util.py), [file_util.py](cute-tool/cute_tool/util/file_util.py), [tests/test_artifact_url_verification.py](cute-tool/tests/test_artifact_url_verification.py)

## 10. 与相邻主题的衔接

如果需要理解工具调用如何进入 Java 运行时、SSE 事件如何进入统一流，请继续阅读 [请求流与 SSE 事件流](./8-qing-qiu-liu-yu-sse-shi-jian-liu.md)。如果关注 artifact 如何进入历史记录与回放，请阅读 [执行账本与历史回放](./11-zhi-xing-zhang-ben-yu-li-shi-hui-fang.md)；如果要看前端如何消费 file 事件和预览 URL，请阅读 [React 工作台与流式渲染](./25-react-gong-zuo-tai-yu-liu-shi-xuan-ran.md) 与 [文件预览与历史回放前端](./27-wen-jian-yu-lan-yu-li-shi-hui-fang-qian-duan.md)。Sources: [AbstractDocRemoteTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/doc/AbstractDocRemoteTool.java), [ToolArtifactRegistry.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/artifact/ToolArtifactRegistry.java)