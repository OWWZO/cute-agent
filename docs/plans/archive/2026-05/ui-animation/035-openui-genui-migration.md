# 035 · 用 OpenUI 整体替换现有 GenUI（执行版）

> ⚠️ **状态更新（2026-10-17 晚）**：本方案的"直接替换 + 拆除"路线已被否决，改为**并存**路线。
> 当前生效的执行计划见 **[036-openui-integration-execution.md](./036-openui-integration-execution.md)**。
> 本文的拆除清单（§1）保留作为未来清退时的调研底稿，暂不执行。

> 决策（2026-10-17，已拍板）：**直接替换**。拆除现有 GenUI 全链路  
> （emit_ui_tree / emit_ui_patch 工具、GenUiCatalog/Schema/Guide 提示词、GenUiNode 渲染体系），  
> 以 OpenUI Lang 方案重建。不做灰度并存。
>
> 边界澄清：`canvas_publish` / `get_html_canvas_guide`（HTML 画布）是**另一套体系**，本次**保留不动**；  
> 只拆 JSON 节点树这一条链。



---

## 0 · 基线与安全网（0.5d）

- 建分支 `feat/openui-replace-genui`。
- 记录基线：`mvn -q compile`、`ui: pnpm build`、跑一次真实对话截图留档。
- 明确放弃项（直接替换的代价，需知悉）：
  - 历史会话里的旧 `GenUiTreeToolOutput` 不再渲染（账本数据保留在库，代码不读）；
  - `GenUiPdfExporter` / `GenUiDocxExporter` 导出功能随拆随失，后续如需再单独方案；
  - ParametricLab / ConceptDemo / ThreeJsFrame / Model3D 等 Reactor 特色组件暂无替代，后续用 `defineComponent` 包回 OpenUI 库。

---

## 1 · 拆除旧链路（1–1.5d）

### 1.1 Java（域 + 基础设施 + 触发层）

**整包处理** `Reactor-agent-domain/.../runtime/tool/common/canvas/`：

| 文件                                                                                         | 处置                                   |
| ------------------------------------------------------------------------------------------ | ------------------------------------ |
| CanvasToolNames（部分常量）                                                                      | 删 genui 相关常量，保留 canvas/html_canvas 名 |
| EmitUiTreeTool / EmitUiPatchTool / ListUiComponentsTool / GetGenuiGuideTool                | 删                                    |
| GenUiSchema / GenUiCatalog / GenUiGuidePayload                                             | 删                                    |
| GenUiExportService / GenUiPdfExporter / GenUiDocxExporter                                  | 删                                    |
| GetHtmlCanvasGuideTool / HtmlCanvasGuidePayload / HtmlPreviewSanitizer / CanvasPublishTool | **保留**（HTML 画布体系）                    |

**连带删除/修改**（grep 已核实的引用点）：

- `runtime/tool/canvas/EmitUiTreeArgSalvage.java` 删（`CanvasPublishArgSalvage` 保留）。
- `ledger/model/tooloutput/`：`GenUiTreeToolOutput`、`GenUiPatchToolOutput` 删；`ToolOutputNames` 清常量。
- `ledger/replay/projector/impl/`：`GenUiTreeToolInvocationProjector`、`GenUiPatchToolInvocationProjector` 删；  
  `Reactor-agent-app/.../reactor/ReplayProjectorAutoConfiguration.java` 同步摘除注册。
- `infrastructure/tooloutput/ToolOutputWriterImpl / ToolOutputReaderImpl`：清 `EMIT_UI_TREE / EMIT_UI_PATCH` 分派分支。
- DAO/PO：`ToolOutputEmitUiTreePO`、`ToolOutputEmitUiPatchPO`、`IToolOutputEmitUiTreeDao`、`IToolOutputEmitUiPatchDao` 删。
- trigger：`AgentGenUiExportController.java` 删。
- 工具注册：`AgentToolCollectionFactory.java` L287–307 注册块中 genui 4 件套摘除（html_canvas/canvas_publish 保留）。
- 测试：`CanvasPublishToolTest`（genui 部分）、`ToolSchemaNormalizerTest`、`ToolInvocationProjectorRelativePathTest` 相应断言清理。
- 配置：`application-dev.yml:202`、`application-prod.yml:203` 的 `plan-solve-main-tool-list`  
  中移除 `emit_ui_patch,emit_ui_tree,list_ui_components,get_genui_guide`（保留 `canvas_publish`）。
- DB：`Reactor-agent-app/src/main/resources/db/schema.sql` 中 `tool_output_emit_ui_*` 表——  
  **先留表不删**（历史数据只读），代码删干净后另行清理迁移。
- 验证：`mvn -q compile` 零错误。

### 1.2 前端（ui/）

**整目录删除** `src/components/genui/`（32 个文件，含全部 test）。

**修改**（清分支，不整文件删）：

- `types/message.ts`：删 `tree / patches / canvas_id / seq / answers` 字段。
- `utils/chat.ts`：删 `MESSAGE_TYPES.UI_TREE/UI_PATCH` 及 L341/L1750/L1776/L1873/L2038/L2235/L2301 各处分支。
- `utils/chat/genuiState.ts`、`renderTasks.ts`：删 genui 状态机与渲染签名。
- `Dialogue/index.tsx`：删 `findFeaturedGenUi` 渲染分支（L169–378），留占位接 OpenUI Renderer。
- `ChatView/streamState.ts`、`useConversationStream.ts`、`Dialogue/agentProcessModel.ts`、  
  `AgentStepTimeline.tsx`、`Timeline.tsx`、`ActionPanel/{useMsgTypes,panelResolver,FileRenderer,FilePreviewSwitch}`：  
  清 `ui_tree/ui_patch` 消息类型分支。
- `services/genuiExport.ts` 删。
- 验证：`tsc -b` 零错误。

---

## 2 · 移植 OpenUI 组件库（1d）

调研结论：`src/lib/` **95% 原样搬运**（内部全相对路径、无 next import、无 `@/` 别名）。

- `npm i @openuidev/react-ui@^0.18.1 @openuidev/react-lang@^1.0.0 @openuidev/lang-core@^1.0.0 zustand maplibre-gl@^6.13`
  - devDep `@openuidev/cli@0.4.1`。
- 拷贝 `src/lib/{library,actions,prompt-options,demo-data}.ts`、`functions/`、`components/`（含 map/）  
  → `ui/src/lib/openui/`，**import 零修改**。
- 唯一必改：`base-path.ts` 的 `NEXT_PUBLIC_BASE_PATH` → `import.meta.env.BASE_URL`（`withBase` 签名不动）。
- 样式：在 `ui/src/main.tsx` 引 `@openuidev/react-ui/layered/styles/index.css`（Tailwind v4 专用入口）；  
  `theme.css/components.css/map.css` 由 `library.ts` 自动带入，变量前缀 `--iui-*` 与 Tailwind/antd 无冲突。
- 生成脚本（加进 package.json scripts）：  
  `openui generate src/lib/openui/library.ts --spec --out src/generated/spec.json`  
  及 `--prompt-options promptOptions` 产出 `system-prompt.txt`（供 Java 资源加载）。
- 验证：vitest 跑 `functions/__tests__`；临时 demo 页用 `<Renderer>` 渲染一段硬编码 DSL。

---

## 3 · 后端通道（1–1.5d）

架构：**生成式 UI 职责收敛到一个专用子 agent**（Reactor 已有 SubAgentDefinition 机制），  
主 agent 按需派发；子 agent 的 system prompt 即 OpenUI prompt，**正文输出 DSL**  
（工具循环后以 content 收尾，享 Gateway 流式纠错）。

- 资源：把生成的 **cloud 版** system prompt（含 spec config block，Node 一次性脚本产出）放  
  `Reactor-agent-*/src/main/resources/openui/system-prompt.txt`，Java 按缓存加载。
- 子 agent 定义：无 emit 工具，保留取数类工具（web_search / 数据工具等），  
  system prompt = OpenUI prompt + "先调工具取数，最后正文只输出 openui-lang"。
- 主 agent 的工具清单/提示词中不再出现任何 genui 痕迹；派发提示词写明  
  "需要可视化/交互界面时调用该子 agent"。
- SSE：DSL 走普通 text delta（现有消息流），**无需新增事件类型**。
- 辅助接口（前端组件硬编码调用，Java 实现 + 服务端缓存）：
  - `GET /api/wiki?title=` → `{lat,lng,photos[]}`
  - `GET /api/image-search?q=` → `{images[]}`
  - `GET /api/street-route?coords=` → `{points[]}`
  - 首版可返回空数组 stub，地图/搜图组件优雅降级。

---

## 4 · 前端渲染接入（1d）

- `ui/src/components/genui/OpenUiRender.tsx`（新）：  
  `<Renderer response={text} library={library} isStreaming onAction />`。
- Dialogue 渲染分支：assistant 文本判定为 DSL（含 `root =` 且流已结束）→ Renderer；否则走原 Markdown。
- `onAction`：`@ToAssistant` → 现有 send；`@OpenUrl` → 沙箱策略；其余走精简后的 actionBus。
- 状态回传（二期）：`openui_commit` 把最终程序回写账本（新 `OpenUiProgramToolOutput`），支撑刷新与多端。

---

## 5 · 验收

- [ ] "做个 Q3 营收仪表盘" 流式长出 UI；无工具调用时也能出
- [ ] 主 agent 其他能力（写文档、搜索）不受影响——子 agent 隔离的关键验收项
- [ ] 点按钮/表单回灌对话形成新回合
- [ ] 刷新会话，DSL 原文回放仍渲染
- [ ] `mvn compile` + `ui tsc/build` 零错误；旧 `ui_tree` 消息类型全库无引用
- [ ] `THESYS_API_KEY` 仅存在于服务端配置

## 6 · 已知限制与后置项

- Gateway 流式纠错 vs 语句级 patch 互斥：首版只做整段替换 + 本地 mergeStatements；模型 patch 后置。
- PDF/DOCX 导出、3D/参数化教学组件：后置，用 `defineComponent` 重建。
- `tool_output_emit_ui_*` 表：数据保留、代码不读，另起迁移清理。
