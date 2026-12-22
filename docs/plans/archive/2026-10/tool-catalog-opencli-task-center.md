# 工具目录与 OpenCLI 任务中心实施计划

> 2026-12-22 王确认免验收，直接归档。

状态：实现完成；工具目录专项测试、定向 lint 和构建通过；全量测试有 2 项既有失败；浏览器验收待用户

## 1. 已确认的产品决策

- 首版是面向用户的工具任务目录，不展示 Agent 内部编排工具。
- 目录配置和表单配置全部随前端代码发布，不新增管理后台、数据库表或目录 API。
- BaseTool 首版展示以下用户向能力：
  - 搜索与研究：`WebSearch`、`WebFetch`、`deep_search`
  - 数据分析：`data_analysis`、`data_aggregate`、`data_clean`、`data_merge`、`data_transform`、`data_validate`、`sql_query`
  - 文档读取：CSV、Excel、HTML、Markdown、文本、Word、PDF、PDF 结构、引用提取、图片 OCR
  - 文档生成：文档、幻灯片、Excel、清单、模板、主题、图表
  - 工作区浏览：`workspace_read`、`workspace_list`、`workspace_glob`、`workspace_grep`
  - 浏览器能力：`browser`、`kernel_browser`
  - 图片生成：`image_generation_tool`
- 首版暂不展示 `code_execution`、`workspace_write`、`workspace_edit`，也不展示 `Agent`、Task、Plan、ToolSearch、Memory 等内部控制能力。
- OpenCLI 目录包含用户确认的 39 个站点及 `adapter-host/cli-manifest.json` 中对应的全部 314 条命令；重复的 `juejin` 只展示一次。
- 既有小红书、Twitter/X、微博入口继续保留；与新清单重叠的抖音、Reddit、B 站、知乎以 manifest 中的完整命令为准。
- 写操作在卡片上标记“写入操作”；表单依据 manifest 的 `browser` 属性显示本机浏览器提示或站点写入提示；首版不做额外确认弹窗。
- 首版不展示登录状态，也不强制在预设消息中选择 `browser` 或 `kernel_browser`；执行通道由现有 Agent 运行时处理。
- OpenCLI 命令、参数、默认值、选项、读写属性和浏览器属性由 manifest 生成前端静态数据；站点中文名称、简介、分类及既有高频命令字段标签保留人工维护。
- 前端运行时不读取 manifest。更新清单后在 `ui/` 目录运行 `pnpm sync:opencli-catalog` 刷新静态数据。
- 点击功能卡片并提交表单后：创建新会话、返回主页、自动填入预设消息；用户可继续编辑，点击主页原有发送按钮后才真正执行。
- 不新增 Agent 执行接口。消息仍走现有 Home -> ChatView -> SSE -> Execution Ledger 主链路。

## 2. 现有代码事实与接入边界

### BaseTool

- `BaseTool` 契约位于 `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/BaseTool.java`。
- 当前实际注册以 `AgentToolCollectionFactory` 中的 `new ... + addTool(...)` 为准，不能仅按类文件是否存在生成目录。
- 每个 BaseTool 有 `getName()`、`getDescription()`、`toParams()` 和 `execute()`；本期只把名称和领域能力手写映射到前端任务卡片。

### OpenCLI

- 站点适配器位于 `adapter-host/clis/<site>/`。
- 命令元数据构建产物位于 `adapter-host/cli-manifest.json`。
- 预设消息中必须使用真实命令名，不要把不同站点强行映射成不存在的统一命令。
- 已核对的高频命令如下：

| 站点 | 高频命令映射 |
|---|---|
| 抖音 | `search`、`profile`、`user-videos`、`stats`、`hashtag hot`、`publish` |
| 小红书 | `search`、`creator-profile`、`note`、`comments`、`feed`、`publish` |
| Twitter/X | `search`、`profile`、`thread`、`trending`、`tweets`、`post`、`reply` |
| Reddit | `search`、`hot`、`subreddit`、`user`、`read`、`comment`、`reply` |
| B 站 | `search`、`hot`、`ranking`、`video`、`comments`、`user-videos`、`comment` |
| 微博 | `search`、`hot`、`user`、`post`、`comments`、`publish` |
| 知乎 | `search`、`hot`、`user`、`question`、`answer-detail`、`answer-comments`、`answer`、`comment` |

### Home 与输入链路

- 侧边栏导航和 `activeView` 位于 `ui/src/pages/Home/ConversationSidebar.tsx` 与 `ui/src/pages/Home/index.tsx`。
- 新会话由 `Home/index.tsx` 的 `createNewChat()` 创建。
- 当前输入草稿由 `conversationDrafts`、`getConversationDraft()`、`setConversationDraft()` 管理。
- Welcome 状态通过 `WelcomeView` -> `GeneralInput` 展示草稿；ChatView 的 `inputInfo` 变化后才会触发 SSE。
- 当前消息发送入口是 `Home` 的 `changeInputInfo()`，ChatView 在 `useConversationStream` 中执行 `sendMessage()`。
- 文件上传现有链路是 `agentFileApi.uploadConversationFile()` + `useAttachmentUploads()`，不要另造文件上传 API。

## 3. 目标用户流程

### 3.1 工具列表页

1. 用户从首页左侧导航点击“工具”。
2. 页面显示工具卡片，卡片可以是一个 BaseTool 或一个 OpenCLI 站点。
3. 页面提供分类筛选和关键词搜索。
4. 卡片显示：图标、名称、简介、功能数量。
5. 点击卡片进入工具详情。

分类：全部、社交媒体、搜索与研究、数据分析、文档处理、浏览器、内容创作、音视频、新闻资讯、购物与游戏、财经。

### 3.2 工具详情页

1. 顶部显示返回“工具”、工具图标、名称和简介。
2. 下方按网格显示功能卡片。
3. 每个功能卡片显示标题、说明、实际命令或 BaseTool 名称。
4. 写操作显示醒目的“写入操作”标签。
5. 点击功能卡片打开参数表单。

### 3.3 参数表单

表单控件至少支持：单行文本、多行文本、数字、下拉选择、多选、开关、URL、文件上传、图片/视频上传、日期时间、本地文件路径。

表单行为：

- 必填字段在提交时校验，并在字段下方显示错误。
- 选项型字段只能提交配置中声明的值。
- 可选空字段不写入预设消息。
- 文件字段收集 `File`，提交时随任务草稿交给 Home；不能把浏览器 `File` 对象直接序列化到消息文本。
- 写操作表单依据 manifest 的 `browser` 属性显示本机浏览器或站点写入提示，不弹额外确认框。
- 提交按钮命名为“填入主页”或“开始任务”，实际语义是填入主页输入框，不是直接发送。

### 3.4 回到主页

提交成功后：

1. 创建一个新的会话 ID。
2. 将任务消息草稿绑定到新会话。
3. 将任务附件绑定到新会话，并复用现有上传队列。
4. 切换 `activeView` 为 `chat`。
5. 主页输入框显示生成的消息和附件。
6. 用户可以修改文本或移除附件。
7. 用户点击原有发送按钮后，继续走当前 `GeneralInput`、`ChatView`、SSE 和账本链路。

## 4. 前端静态数据模型

建议新增 `ui/src/pages/ToolCatalog/toolCatalog.ts`，由纯数据和纯函数组成，不在组件中散落站点配置。

```ts
type ToolCatalogKind = "base-tool" | "opencli-site";
type ToolAccess = "read" | "write";
type ToolCategory =
  | "social"
  | "research"
  | "data"
  | "document"
  | "browser"
  | "creation"
  | "media"
  | "news"
  | "commerce"
  | "finance";

type ToolField = {
  name: string;
  label: string;
  type:
    | "text"
    | "textarea"
    | "number"
    | "select"
    | "multi-select"
    | "boolean"
    | "url"
    | "file"
    | "files"
    | "datetime"
    | "local-path";
  required?: boolean;
  positional?: boolean;
  placeholder?: string;
  description?: string;
  defaultValue?: string | number | boolean | string[];
  options?: Array<{ label: string; value: string }>;
  accept?: string;
  min?: number;
  max?: number;
  maxLength?: number;
};

type ToolFunction = {
  id: string;
  title: string;
  description: string;
  access: ToolAccess;
  browser?: boolean;
  command?: string;
  fields: ToolField[];
  buildPrompt: (values: Record<string, unknown>) => string;
};

type ToolCatalogItem = {
  id: string;
  kind: ToolCatalogKind;
  title: string;
  description: string;
  category: ToolCategory;
  iconKey: string;
  functions: ToolFunction[];
};

type ToolTaskDraft = {
  message: string;
  files: File[];
};
```

实现要求：

- `id`、`function.id`、`command` 必须唯一且稳定。
- `command` 使用真实命令，例如 `xiaohongshu/search`、`twitter/thread`、`zhihu/answer-detail`。
- `buildPrompt()` 只能读取传入值，不得修改 React 状态或调用 API。
- 所有命令参数用结构化段落输出，不拼接未经处理的整段 shell 命令。
- 对布尔值、数组、空值、文件引用统一由一个 prompt builder 处理。

## 5. 预设消息格式

统一消息格式建议如下：

```text
请使用 OpenCLI 的 xiaohongshu/search 功能。

查询参数：
- 搜索词：AI 编程
- 返回数量：20
- 排序方式：综合

请执行查询并整理结果，返回标题、作者、链接和互动数据；如果执行失败，请说明失败原因。
```

写操作示例：

```text
这是一个写入操作，请执行 OpenCLI 的 weibo/publish 功能。

发布内容：...
图片：使用本轮上传的文件。

请完成操作并返回执行结果。如果需要登录或浏览器人工接管，请直接说明。
```

注意：首版不在消息中强制写 `browser` 或 `kernel_browser`，但必须保留准确的站点和命令名。

## 6. 推荐文件拆分

### 新增

- `ui/src/pages/ToolCatalog/index.tsx`：页面装配、列表/详情状态、表单打开状态。
- `ui/src/pages/ToolCatalog/toolCatalog.ts`：静态目录、字段配置、命令映射。
- `ui/src/pages/ToolCatalog/toolCatalogModel.ts`：搜索、分类过滤、字段校验、prompt 生成等纯函数。
- `ui/src/pages/ToolCatalog/ToolCatalogList.tsx`：列表头部、分类、搜索、卡片网格。
- `ui/src/pages/ToolCatalog/ToolDetail.tsx`：详情头部和功能卡片。
- `ui/src/pages/ToolCatalog/ToolTaskDialog.tsx`：动态参数表单和提交状态。
- `ui/src/pages/ToolCatalog/toolCatalogModel.test.ts`：目录和 prompt builder 单元测试。
- `ui/src/pages/ToolCatalog/ToolCatalog.test.tsx`：列表、详情、表单交互测试。

### 修改

- `ui/src/pages/Home/ConversationSidebar.tsx`：增加“工具”导航项和 `SidebarView` 分支。
- `ui/src/pages/Home/index.tsx`：懒加载 ToolCatalog；接收 `ToolTaskDraft`；创建新会话、写入草稿、切回聊天。
- `ui/src/pages/Home/WelcomeView.tsx`：接收工具任务产生的预填充附件，传入输入组件。
- `ui/src/components/GeneralInput/index.tsx`：支持外部预填充附件，并继续沿用现有上传队列和发送 payload。
- `ui/src/components/ai-elements/prompt-input/index.tsx` 或其附件 hook：如需要，增加一次性 `initialFiles` 注入能力，确保不会在每次渲染重复添加。
- `ui/src/global.css`：只补充工具目录所需的局部布局变量，优先使用现有 Tailwind 和 `workspace-admin-*` 样式。

### 不应修改

- 不新增 Java Controller、API DTO、数据库表或 OpenCLI 执行接口。
- 不修改 `adapter-host` 命令实现。
- 不把 `ai_agent_message*`、transcript 表或其他旧账本接回执行链路。
- 不把 `HostCliTool`、`ToolSearch`、`ToolCall` 等内部桥接能力作为用户卡片直接调用。

## 7. 分阶段实施任务

### T1. 建立目录模型和种子配置

1. 创建上述 TypeScript 类型和 manifest 参数映射。
2. 添加 BaseTool 条目，并从 manifest 生成用户指定的 39 个 OpenCLI 站点及全部命令。
3. 保留既有高频命令的中文标题和字段展示覆盖；其余命令使用 manifest 的描述、参数帮助、选项和默认值。
4. 按 manifest 标记 `access` 与 `browser`，保留准确的 `site/command`。
5. 提供同步脚本，验证站点存在且命令 ID 唯一。

验收：39 个站点和 314 条命令均进入静态配置；字段完整映射 manifest 参数；无重复 ID；每个功能都有可执行 prompt builder。

### T2. 实现纯函数模型层

1. 实现分类过滤和大小写不敏感搜索。
2. 实现功能数量和卡片元数据派生。
3. 实现字段默认值初始化。
4. 实现必填、数字范围、枚举值、URL 和文件数量校验。
5. 实现 prompt 参数序列化：空值省略、数组逐项输出、布尔值输出中文状态、文件输出“本轮上传文件”。

验收：纯函数测试覆盖正常值、空值、非法枚举、缺必填字段和写操作 prompt。

### T3. 实现工具列表和详情页

1. 接入页面标题、分类筛选、搜索框和卡片网格。
2. 卡片显示图标、名称、简介和功能数。
3. 详情页支持返回列表。
4. 功能卡片使用稳定尺寸，避免字段或徽标导致网格抖动。
5. 写操作卡片显示写入标签；不显示登录状态。
6. 使用现有 `lucide-react` 图标；站点图标没有资源时使用稳定的文字/色块，不手写 SVG。
7. 适配窄屏：列表一列、详情功能卡片一列、表单可滚动。

验收：用户可从工具列表进入任一站点详情，再进入任一功能表单；搜索和分类不会丢失当前详情状态。

### T4. 实现动态参数表单

1. 根据 `ToolField.type` 渲染控件。
2. 处理文本、数字、select、多选、boolean、URL、文件、日期时间和本地路径。
3. 字段级错误显示和提交按钮 loading 状态。
4. 写操作表单依据 `browser` 属性显示对应提示。
5. 文件字段保存 `File[]`，不把 File 对象直接写进字符串。
6. 提交成功后返回 `ToolTaskDraft`，失败时保留用户输入。

验收：每种控件至少有一条种子配置；缺少必填字段时不能提交；文件和多选值能进入 prompt builder。

### T5. 接入 Home 新会话和草稿回填

1. `Home` 增加 `onStartToolTask` 回调。
2. 生成新的 session ID，并复用现有 `createNewChat({ sessionId })`。
3. 将消息写入 `conversationDrafts`，不要写入 `inputInfo`，避免自动触发 ChatView SSE。
4. 将待上传 `File[]` 与新 session 关联。
5. 为 `GeneralInput` 增加一次性预填充附件能力；预填充附件必须复用 `agentFileApi.uploadConversationFile` 和 `useAttachmentUploads`。
6. 切换到 `activeView: "chat"`，让 WelcomeView 显示草稿。
7. 用户编辑草稿后点击原有发送按钮，确认 `CHAT.TInputInfo.files` 包含已上传附件。
8. 发送或新建聊天后清理对应草稿和待上传附件状态。

验收：点击“填入主页”不会发起 SSE；主页输入框有消息；用户点击发送后只产生一次正常 Agent run。

### T6. 导航和移动端适配

1. 在 `ConversationSidebar` 增加“工具”入口。
2. 在 `Home` 增加 `SidebarView` 的 `tools` 分支和 lazy import。
3. 工具页进入和返回时保持现有侧栏关闭、移动端滚动锁和工作区容器行为。
4. 不强制新增独立 URL；首版沿用 Home 内部 workspace view。若实现 Agent需要深链接，再单独添加 `ROUTES.WORKSPACE_TOOLS`，不要同时复制一套页面状态。

验收：桌面和移动端均能打开工具页；从工具页返回主页不会改变当前已有历史会话内容。

### T7. 测试和质量门禁

1. 运行工具目录纯函数测试，覆盖站点清单、命令数量、参数映射与读写属性。
2. 运行工具目录组件测试。
3. 增加 Home 回填草稿的测试：新 session、消息内容、不会提前发送。
4. 增加附件回填测试：上传失败时不能发送，重试后可发送。
5. 运行 `pnpm test`。
6. 运行 `pnpm lint`。
7. 运行 `pnpm build`。
8. 使用 Playwright 或现有浏览器工具检查桌面、窄屏、详情页和表单截图，确认没有卡片嵌套卡片、文字溢出和按钮遮挡。

## 8. 验收用例

### 列表与详情

- 点击“工具”进入目录。
- 搜索“小红书”只显示小红书相关卡片。
- 选择“社交媒体”后只显示社交媒体工具。
- 打开小红书，能看到搜索笔记、查看账号、笔记详情、评论、Feed、发布笔记。
- 打开 BaseTool 工具，能看到其拆分后的功能卡片。

### 表单与消息

- 小红书搜索必填搜索词，默认返回数量为 20。
- 小红书搜索可以选择排序、笔记类型、发布时间、范围和位置。
- 详情类功能要求对应的 note URL/ID。
- 写操作显示写入标签和本机浏览器提示，不弹二次确认。
- 提交后消息包含准确的 `site/command`，例如 `xiaohongshu/search`，不包含不存在的命令。
- 用户能在主页修改消息后再发送。

### 会话与执行

- 工具任务始终创建新会话。
- 点击表单提交不会触发 SSE。
- 点击主页发送后进入现有 ChatView 和 SSE 链路。
- 任务结果、工具调用、产物和历史记录与普通主页任务表现一致。
- 浏览器未登录或 OpenCLI 执行失败时，错误由 Agent 任务结果展示，不由工具目录新增登录状态接口处理。

## 9. 给实现 Agent 的执行要求

- 开始前检查当前工作区未提交改动，尤其是 `ui/src/pages/Home`、`GeneralInput` 和 `catalog` 相关文件；保留用户现有改动并在其基础上实现。
- 每完成一个 T 任务先运行对应测试或 TypeScript 检查，再进入下一阶段。
- 不要为了接入目录重构 `Home/index.tsx`、`ChatView` 或 SSE 协议；只增加窄接口。
- 先实现一条完整垂直链路：小红书搜索 -> 表单 -> 新会话草稿 -> 主页发送 -> Agent，再批量补齐其他静态配置。
- 如果附件预填充需要修改共享 PromptInput，先补测试再改共享组件。
- 完成后报告：修改文件、未覆盖的站点命令、测试命令和结果、是否存在浏览器登录态前置条件。
