# Cute AI Agent 对话平台前端

> Cute AI Agent 对话平台前端项目，基于 React + TypeScript + Vite + Ant Design + Tailwind CSS 构建。

---

## 设计规范（唯一来源）

**所有 UI 改动前先读 [`../docs/product/DESIGN.md`](../docs/product/DESIGN.md)。** 它是本项目设计规范的唯一来源，
包含排版、色彩、分层、阴影、圆角、间距、动效、无障碍的完整规则，以及
「适配决策记录」——明确列出哪些 Apple 做法采纳、哪些弃用及理由。

其中 §22 是 Vibe Design Tips 沉淀层（37 条 tip + 2 条笔记逐条裁决）：组件行为、状态处理、动效补充、效果准入与审查清单都在那里。做 UI 审查或优化时先按 §22.1 的三种工作方式与 §22.8 清单走，效果类先查 §22.7 准入表；与 §0–21、token、motion.ts 冲突时地基赢。

改设计前必须核对的三条硬约束：

1. **颜色/圆角/阴影只来自语义 token** —— 禁 Tailwind 调色板（`slate/sky/rose/emerald`…）与裸 hex；
   由 `pnpm check:tokens` 自动拦截。
2. **动效参数只来自 `src/lib/motion.ts`** —— 禁 `duration-[160ms]`、`ease-[cubic-bezier(...)]`、
   内联 `transition={{ duration: 0.18 }}`；同样由 `check:tokens` 拦截。
3. **结构面不加半透明** —— 侧栏、主内容区、卡片用实色；毛玻璃只给真浮层（抽屉、sticky 栏、下拉）。
4. **className 合并只走 `@/lib/utils` 的 `cn`** —— 禁止从 npm 包 `cn` 导入；
   它使用另一套预编译合并表，不认识 `text-ui-*` / `text-display-*`，会让覆盖顺序不一致。
   由 `pnpm check:tokens` 拦截。
5. **交互色与中性 hover 分开命名** —— 产品交互蓝是 `--color-action*`（`--chat-accent` 是它的别名）；
   Tailwind 的 `accent` 只表示 shadcn 的中性 hover 面。不要再用 `--color-accent` 表达品牌色：
   它由 `@theme` 映射到 `--accent`，两者混用会让主色依赖声明顺序、随时可能变灰。
6. **应用自有 CSS 必须落在 cascade layer** —— 第三方皮肤用 `@import ... layer(components)`；
   不要直接 `import "./x.css"` 引入未分层样式。未分层规则会无条件压过 Tailwind utilities，
   这正是历史上“改样式没反应”的根源。OpenUI 是智能体独立的渲染面，保持自己的样式作用域，
   不并入本应用的层级体系。
   组件皮肤按簇共置在各组件目录的 CSS 里（Dialogue 的 markdown/thinking-detail/
   attention-cards/tool-rows、ChatView 的 workspace-composer、styles/motion-utilities），
   统一落在最后声明的 `@layer skin`（等价于原来的未分层优先级），
   main.tsx 按原相对顺序 import，不要再回填到 `global.css`，也不要新建 global 皮肤文件。

进度以 [`APPLE-GRADE-CHECKLIST.md`](./APPLE-GRADE-CHECKLIST.md) 为准：每轮只推进一个界面，
改完即更新状态（待办 / 进行中 / 已验收）。

> 用户已认可的配色不要单独"优化"。除非能说清解决了什么具体问题，否则不动。

---

## 项目愿景

打造一个支持多 Agent 协作、深度研究、数据分析对话的 AI Agent 交互界面，通过 SSE（Server-Sent Events）流式协议与后端 Agent 服务实时通信，提供流畅的对话体验和丰富的可视化展示。

---

## 架构总览
整体结构

ui/
├── src/                    # 源代码主目录
│   ├── main.tsx            # 入口文件，挂载 React 应用到 DOM
│   ├── App.tsx             # 根组件，装配路由
│   ├── global.css          # 全局样式
│   ├── vite-env.d.ts       # Vite 环境变量类型声明
│   │
│   ├── router/             # 路由配置
│   │   └── index.tsx       # 定义 "/" 主页和 404 页面，懒加载组件
│   │
│   ├── layout/             # 布局层
│   │   └── index.tsx       # 最外层布局，挂载 Toaster / ConfirmDialogHost，包裹 <Outlet>
│   │
│   ├── pages/              # 页面
│   │   └── Home/index.tsx  # 主页面：未输入时显示欢迎页+案例展示，输入后切换到对话视图
│   │
│   ├── components/         # 组件库
│   │   ├── GeneralInput/   # 通用输入框（带文件上传、深度思考开关、发送按钮）
│   │   ├── ChatView/       # 核心对话视图，管理 SSE 流式通信和聊天状态
│   │   ├── Dialogue/       # 单条对话渲染（用户问题 + AI 回答）
│   │   │   └── DataDialogue.tsx  # 数据 Agent 专用对话展示（图表、表格）
│   │   ├── ActionView/     # 右侧"任务面板"，展示 Agent 执行过程、文件、浏览行为
│   │   │   ├── FileList.tsx      # 文件列表
│   │   │   ├── FilePreview.tsx   # 文件预览
│   │   │   └── WorkspaceTabOverview.tsx  # 工作区标签总览（替代旧的 BrowserList/Title）
│   │   ├── ActionPanel/    # 内容渲染面板（根据消息类型选择渲染器）
│   │   │   ├── MarkdownRenderer.tsx   # Markdown 渲染
│   │   │   ├── HTMLRenderer.tsx       # HTML 渲染
│   │   │   ├── TableRenderer.tsx      # 表格渲染
│   │   │   ├── SearchListRenderer.tsx # 搜索结果渲染
│   │   │   └── FileRenderer.tsx       # 文件渲染
│   │   ├── PlanView/       # 任务计划展示（Agent 执行计划步骤可视化）
│   │   ├── DataChat/       # 数据分析对话组件（图表 + 卡片 + 表格）
│   │   ├── genui/          # GenUI 渲染树（画布、图表、表单等）
│   │   ├── ai-elements/    # shadcn 风格 AI 组件（message / reasoning / prompt-input 等）
│   │   ├── ui/             # shadcn/ui 原语（Nova 风格）
│   │   ├── AttachmentList/ # 附件列表（显示上传的文件）
│   │   ├── LoadingSpinner/ # 加载旋转动画
│   │   └── NotFound.tsx    # 404 页面
│   │
│   ├── hooks/              # 自定义 Hook
│   │   ├── useTypeWriter.ts    # 打字机效果 Hook
│   │   ├── TypeWriterCore.ts   # 打字机核心逻辑
│   │   └── useConstants.ts     # 全局常量 Context Hook
│   │
│   ├── services/           # API 接口
│   │   ├── index.ts        # axios 封装（统一请求拦截）
│   │   └── agent.ts        # 业务 API（登录、白名单、数据模型查询等）
│   │
│   ├── utils/              # 工具函数
│   │   ├── querySSE.ts     # SSE 流式请求核心（fetch-event-source 封装）
│   │   ├── chat.ts         # 聊天数据处理（解析 Agent 返回的事件数据）
│   │   ├── constants.ts    # 全局常量（产品列表、示例问题、demo 案例）
│   │   ├── enums.ts        # 枚举定义
│   │   ├── request.ts      # HTTP 请求工具
│   │   └── utils.ts        # 通用工具（生成 ID、滚动等）
│   │
│   ├── types/              # TypeScript 类型定义
│   │   ├── chat.ts         # 对话相关类型（ChatItem、TInputInfo、Task 等）
│   │   ├── message.ts      # 消息协议类型（SSE 返回的数据结构）
│   │   └── global.ts       # 全局类型（CuteType 命名空间）
│   │
│   └── assets/             # 静态资源
│       ├── icon/           # 文件类型图标（pdf、docx、excel 等）
│       └── styles/         # 样式文件
│           ├── common.css          # 公共样式
│           └── github-markdown.css # Markdown 渲染样式（GitHub 风格）
│
├── .env                    # 环境变量（后端接口地址等）
├── index.html              # HTML 模板入口
├── eslint.config.js        # ESLint 代码规范配置
└── dist/                   # 构建输出目录
```
┌─────────────────────────────────────────────────────────────┐
│                        用户界面层                            │
│  ┌─────────────┐  ┌─────────────┐  ┌─────────────────────┐  │
│  │  欢迎页面    │  │  对话视图    │  │     404 页面        │  │
│  │  (Home)     │  │  (ChatView) │  │   (NotFound)        │  │
│  └─────────────┘  └─────────────┘  └─────────────────────┘  │
└─────────────────────────────────────────────────────────────┘
                              │
┌─────────────────────────────────────────────────────────────┐
│                        组件层                               │
│  ┌─────────────┐  ┌─────────────┐  ┌─────────────────────┐  │
│  │  通用输入框  │  │  对话组件    │  │    动作视图         │  │
│  │(GeneralInp) │  │ (Dialogue)  │  │   (ActionView)      │  │
│  └─────────────┘  └─────────────┘  └─────────────────────┘  │
│  ┌─────────────┐  ┌─────────────┐  ┌─────────────────────┐  │
│  │  动作面板    │  │  计划视图    │  │    数据对话         │  │
│  │(ActionPanel)│  │  (PlanView) │  │   (DataChat)        │  │
│  └─────────────┘  └─────────────┘  └─────────────────────┘  │
└─────────────────────────────────────────────────────────────┘
                              │
┌─────────────────────────────────────────────────────────────┐
│                        服务层                               │
│  ┌─────────────┐  ┌─────────────┐  ┌─────────────────────┐  │
│  │  API 封装    │  │  SSE 请求    │  │    数据处理         │  │
│  │  (agentApi) │  │  (querySSE) │  │    (chat.ts)        │  │
│  └─────────────┘  └─────────────┘  └─────────────────────┘  │
└─────────────────────────────────────────────────────────────┘
```

---

## 模块索引

| 模块路径 | 职责描述 | 关键文件 |
|---------|---------|---------|
| `src/pages/Home` | 主页面，欢迎页与对话视图切换 | `index.tsx` |
| `src/components/ChatView` | 对话视图核心，管理消息状态与 SSE 通信 | `index.tsx` |
| `src/components/GeneralInput` | 通用输入框组件，支持多模式输入 | `index.tsx` |
| `src/components/Dialogue` | 对话消息渲染，支持多种消息类型 | `index.tsx` |
| `src/components/ActionView` | 动作视图，展示工具执行详情 | `index.tsx` |
| `src/components/ActionPanel` | 动作面板，渲染各种内容类型 | `ActionPanel.tsx` |
| `src/components/PlanView` | 计划视图，展示任务计划与进度 | `PlanView.tsx` |
| `src/components/DataChat` | 数据对话组件，图表与表格展示 | `index.tsx` |
| `src/services` | API 接口封装 | `agent.ts`, `index.ts` |
| `src/utils` | 工具函数与常量 | `querySSE.ts`, `chat.ts`, `constants.ts` |
| `src/types` | TypeScript 类型定义 | `chat.ts`, `message.ts`, `global.ts` |
| `src/hooks` | 自定义 React Hooks | `useTypeWriter.ts`, `useConstants.ts` |
| `src/router` | 路由配置 | `index.tsx` |
| `src/layout` | 布局组件 | `index.tsx` |

---

## 运行与开发

### 环境要求

- Node.js >= 18
- pnpm (推荐)

### 安装依赖

```bash
pnpm install
```

### 开发模式

```bash
pnpm dev
# 或
npm run dev
```

服务默认运行在 `http://localhost:3000`

### 构建生产版本

```bash
pnpm build
# 或
npm run build
```

### 代码检查

```bash
pnpm lint      # 检查代码
pnpm fix       # 自动修复
```

---

## 三种对话模式

### 1. 聊天模式 (chat)

- 单一大模型对话
- 流式文本输出
- 简洁的问答交互

### 2. 多 Agent / 深度研究模式 (multiAgent / deepThink)

- 多智能体协作
- 任务计划展示
- 工具调用追踪
- 实时动作面板

### 3. 数据分析模式 (dataAgent)

- 智能问数
- 图表可视化 (ECharts)
- 表格数据展示
- 知识库集成

---

## 技术栈

| 类别 | 技术 |
|-----|------|
| 框架 | React 19 + TypeScript 5.7 |
| 构建工具 | Vite 6 |
| UI 组件库 | shadcn/ui（Nova 风格）+ Tailwind CSS 4.1 |
| 图标 | Lucide |
| 动画 | Motion |
| 布局 | react-resizable-panels |
| 状态管理 | Zustand |
| 路由 | React Router 7 |
| HTTP 客户端 | Axios |
| SSE 通信 | @microsoft/fetch-event-source |
| 图表 | ECharts 6 |
| Markdown 渲染 | react-markdown + remark-gfm |
| 代码高亮 | Shiki |

---

## 测试策略

项目已配置 Vitest（`pnpm test`），测试与源文件同目录放置（`*.test.ts` / `*.test.tsx`）：

- **单元测试**: Vitest + React Testing Library
- **E2E 测试**: Playwright
- **组件测试**: Storybook

---

## 编码规范

- ESLint 配置：`eslint.config.js`
- 使用 TypeScript 严格模式
- 组件使用函数式组件 + React Hooks
- 路径别名：`@/` 指向 `src/`
- 代码风格：严格借鉴项目的其他代码来写 要求写出来的代码风格符合其他已有代码

## Frontend Maintenance Notes

- `Home/index.tsx` 只保留入口装配；会话 bootstrap 和近期会话逻辑进入 `pages/Home` 子模块。
- `GeneralInput/index.tsx` 只保留输入编排；模式推导与上传状态机进入 `components/GeneralInput` 子模块。
- `WorkspaceMRag/index.tsx` 只保留 view 装配；知识库目录、文件管理、问答流分别进入独立 hook。
- `DataChat` 不再新增 JS 配置工具；图表配置一律走 TypeScript 纯函数。
- `ActionPanel` 和 `FilePreview` 的 renderer / title / navigation 派生统一走 resolver/model 纯函数。

---

## AI 使用指引

### 修改对话逻辑

对话核心逻辑位于 `src/components/ChatView/index.tsx`，包括：
- SSE 连接管理
- 消息状态更新
- 三种模式的切换逻辑

### 添加新的消息类型

1. 在 `src/types/message.ts` 中添加类型定义
2. 在 `src/utils/chat.ts` 中添加数据处理逻辑
3. 在 `src/components/Dialogue/index.tsx` 中添加渲染逻辑
4. 在 `src/components/ActionPanel/` 中添加对应渲染器

### 修改样式

- 全局样式：`src/global.css`
- 组件样式：使用 Tailwind CSS 类名
- 主题：Tailwind v4 `@theme inline` token（见 `src/global.css`），无 ConfigProvider

### 添加 API 接口

在 `src/services/agent.ts` 中添加新的 API 方法：

```typescript
export const agentApi = {
  newApi: (data: SomeType) => api.post('/path/to/api', data),
};
```

---

## 变更记录 (Changelog)

| 时间 | 变更内容 |
|-----|---------|
| 2026-03-22 | 初始化 CLAUDE.md 文档，完成项目架构梳理 |

