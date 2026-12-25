# Cute Tool

`python >= 3.11`

## 项目结构

```
.
├── cute_tool
│   ├── api                             # api 服务
│   ├── model                           # 协议和 DataClass
│   ├── prompt                          # Prompt 仓库
│   ├── tool                            # 工具执行逻辑
│   └── util                            # 工具类
├── .env_template                       # 环境变量
├── server.py                           # FastAPI 服务启动
└── start.sh                            # 启动脚本

```

## 项目启动

python 环境和依赖安装  
```bash
pip install uv
cd cute-tool
uv sync
source .venv/bin/activate
```

首次启动，需要初始化数据库（后续不再需要）
```bash

cd cute-tool

python -m cute_tool.db.db_engine
```

启动服务
```bash

cd cute-tool

cp .env_template .env
# 填写环境变量

./start.sh
```

Windows 推荐启动方式
```powershell
cd cute-tool
.\\start.ps1
```

说明：

- 如果你这个环境是从其他项目复制过来的，或者此前在别的项目里激活过虚拟环境，直接用 `uv run python server.py` 可能出现 `VIRTUAL_ENV does not match the project environment path .venv` 的 warning。
- 这类 warning 一般不是业务失败的根因，但它说明当前 shell 上下文被别的项目污染了。
- `start.ps1` / `start.sh` 会主动清理外部 `VIRTUAL_ENV`，并强制使用当前项目自己的 `.venv`、单进程模式启动。
- 启动脚本会把本地文件落盘目录设置为 `FILE_SAVE_PATH=skilloutput`，同时保留 `FILE_SERVER_URL=http://127.0.0.1:1601/v1/file_tool` 作为前端可访问的 HTTP 文件服务地址。
- 不要把 `FILE_SERVER_URL` 配置成本地磁盘目录，否则前端拿到的 `domainUrl/downloadUrl` 会变成不可访问路径，文件组件点击后将无法预览。
- `xai` provider 当前已打通文生图与无 mask 的图生图；mask 编辑仍建议继续使用 `openai` provider。

## 登录态只读平台

登录态平台不再由 `cute-tool` 读取 Cookie 或 token。认证由 Java 侧的 CLI 工具负责：

```powershell
uv tool install twitter-cli
uv tool install rdt-cli
```

Agent 使用 `host_cli(tool="twitter", ...)` 或 `host_cli(tool="rdt", ...)`，不会把凭据放入工具参数。
雪球通过浏览器扩展连接后的 `opencli` 调用，例如：

```json
{"args":["xueqiu","stock","SH600519"]}
```

启动 OpenCLI 前先让浏览器扩展在线，并在浏览器中完成对应站点登录。

Java Agent 默认通过 `cute.host-cli.allow` 暴露 Twitter 和 Reddit CLI；不要再把这些站点写入 `autobots.autoagent.tool_list`：

```yaml
cute:
  host-cli:
    allow: [twitter, rdt]
```

只支持读取：搜索/详情/时间线、Reddit 帖子评论，以及雪球行情和社区榜单；不支持发帖、评论、点赞、投票、收藏、交易或账户修改。

## DeepSearch 说明

- Query 分解与 `extend/search/report` 三阶段 SSE 协议保持不变。
- DeepSearch 的 LLM 调用支持独立配置 `DEEPSEARCH_BASE_URL`、`DEEPSEARCH_API_KEY`；留空时自动回退到 `OPENAI_BASE_URL`、`OPENAI_API_KEY`。
- 搜索由 `search_component/core/SearchRouter` 统一调度，auto 顺序与 Java WebSearch 一致：Exa → Tavily → Firecrawl → AnySearch → LangSearch → Diffbot → Tavily keyless → DDG → Exa MCP → Parallel MCP → Brave → Grok → GPT。`USE_SEARCH_ENGINE=auto` 时 DeepSearch 走同序回退；显式逗号列表才使用并发 fanout。`/web_search` 默认 `mode=auto`，`mode=ddgs` 保留本地 DDGS 单独调用。
- 搜索结果正文解析默认直连 HTTP 抓取（显式开启 Jina 时先走 Jina Reader，失败或空正文再回退直连）；显式 URL 抓取通过 `UrlFetchCache → WebFetcher`，与 Java WebFetch 共用文档路由和 Reader 回退链。
- 每次 DeepSearch 运行共享一个 `UrlFetchCache`：按规范化 URL 缓存成功和失败结果，并发章节访问同一 URL 时只抓取一次；缓存只在单次运行内有效，不跨运行、也不与 Java 侧页面缓存共享。
- 可通过 `DDG_REGION`、`DDG_SAFESEARCH`、`JINA_API_KEY`、`JINA_READER_TIMEOUT` 调整抓取行为。
- Java 侧 `deep_search` 调用、数据库持久化与前端历史回放展示无需额外改造。

## Web Fetch 说明

- `POST /v1/tool/web_fetch` 用于抓取单个 `http://` 或 `https://` URL，不负责搜索、批量抓取或浏览器渲染。
- HTML 页面优先使用 `trafilatura` 输出 Markdown，提取失败时自动回退到 `BeautifulSoup.get_text()`。
- 第三方抓取链中，支持按 URL 抓取正文的搜索后端按搜索 auto 优先级排序：`Exa Contents → Tavily Extract → Firecrawl Scrape → AnySearch Extract → Diffbot Article → Tavily keyless → Exa MCP web_fetch_exa → Parallel MCP web_fetch`；Jina Reader 不属于 auto 搜索链，作为最后的独立兜底（有 Key → 无 Key）。
- HTML 直连优先；直连下载失败（包括 403/404/5xx、超时、连接失败等，图片与 XML/RSS 的 415 除外）或正文提取为空时，继续依次尝试上述搜索侧抓取链，最后尝试 `Jina Reader（有 Key）→ Jina Reader（无 Key）`。全部失败时保留原始下载错误或 `422 CONTENT_EXTRACTION_FAILED`，并在 `details` 记录尝试过的 Reader。
- `application/json`、`text/json` 和 `application/*+json` 按纯文本返回；`raw.githubusercontent.com`、`r.jina.ai` 这类返回 Markdown/纯文本的地址也直接按文本处理。
- 200 响应也可能只是 JS 应用空壳、登录页、Cookie 墙或导航内容；WebFetch 工具描述会提醒模型在内容明显缺失或无关时用 Bash 沙箱浏览器复核。
- 成功结果只返回正文和 metadata，不生成文件产物；由 Java 侧负责页面缓存、prompt 抽取和最终展示。
- PDF 抓取优先级：`Exa Contents → Tavily Extract → Firecrawl Scrape → AnySearch Extract → Diffbot Article → Tavily keyless → Exa MCP → Parallel MCP → Jina Reader（有 Key）→ Jina Reader（无 Key）`。任一 provider 失败或返回空正文时自动尝试下一个，最终错误带 `providersTried` 和 `attempts`。
- Office 文档（`.doc/.docx/.docm`、`.xls/.xlsx/.xlsm`、`.ppt/.pptx/.pptm`）抓取优先级：`Exa Contents → Firecrawl Scrape → Exa MCP → Jina Reader（有 Key）→ Jina Reader（无 Key）`。
- CSV/TSV 抓取优先级：`Exa Contents → Tavily Extract → Firecrawl Scrape → AnySearch Extract → Tavily keyless → Exa MCP → Parallel MCP → Jina Reader（有 Key）→ Jina Reader（无 Key）`。支持 `format`/`type`/`file` 等查询参数提示。
- Exa Contents 使用 `EXA_API_KEY`（可选 `EXA_CONTENTS_URL`）；Exa MCP 可用 `EXA_MCP_URL` 覆盖地址；Tavily 使用 `TAVILY_API_KEY`（可选 `TAVILY_EXTRACT_URL`）；Firecrawl 使用 `FIRECRAWL_API_KEY`（可选 `FIRECRAWL_SCRAPE_URL`）；AnySearch 使用 `ANYSEARCH_API_KEY`（可选 `ANYSEARCH_EXTRACT_URL`）；Diffbot 使用 `DIFFBOT_API_KEY`（可选 `DIFFBOT_EXTRACT_URL`）；Keenable 使用 `KEENABLE_API_KEY`（可选 `KEENABLE_SEARCH_URL` / `KEENABLE_FETCH_URL`）；Parallel MCP 可用 `PARALLEL_MCP_URL` 覆盖地址；Jina 的 `JINA_API_KEY` 可选，可用 `JINA_READER_URL` 覆盖地址。
- Jina 的“有 Key”和“无 Key”是两个独立尝试：有 Key 时先带鉴权请求，未配置或失败后再走无 Key Reader。
- 没有 URL 提示的二进制文档会先由直连返回 `415 CONTENT_TYPE_UNSUPPORTED`；`image` 与 `xml_rss`（Atom/RSS/XML）立即终止，其他二进制仍会尝试兜底链，全部失败时保留原 415 和 `contentType/detectedType/finalUrl`。`detectedType` 用于提示上层改用图片工具、脚本解析或 Bash 下载后阅读，不要重复 WebFetch。
- 带 `url_validator` 的 DeepSearch 调用同样启用文档路由和 Reader 回退；初始 URL 在交给第三方 provider 前先经过 `UrlSafetyValidator` 校验，直连下载仍逐跳校验重定向目标。
