---
title: OpenUI 与 GenUI 协议
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-09
verified_commit: 86e17304
scope: openui + genui + autofix + repair api
source_zread:
supersedes:
superseded_by:
---

# OpenUI 与 GenUI 协议

## 它解决什么问题

本文说明 OpenUI/GenUI 不是普通前端组件，而是一套“模型生成 UI 程序 → 前端解析渲染 → 失败诊断 → 后端修复”的协议。

## 当前系统怎么做

前端在 `ui/src/lib/openui/` 解析 segments、组件、functions 和资源；`ui/src/components/openui/OpenUiMarkdown.tsx` 负责把 OpenUI 混排到 Markdown 渲染中；`genUiActionBus.ts` 负责 GenUI 动作事件总线。

后端通过 `get_ui_components` 工具提供组件目录，通过 `OpenUiAutofixService` 做修复。Autofix 有两条链路：整段修复（Thesys，默认作为回退）和意图修复（SEARCH/REPLACE 块，灰度开关，前端执行与验收）。校验在前端，因为只有浏览器端有真实 parser；密钥和修复模型调用在服务端。

## 模块边界

- `ui/src/lib/openui/`：协议解析、组件、函数、map、资源。
- `ui/src/components/openui/`：OpenUI 渲染。
- `ui/src/components/genui/`：GenUI 组件与动作总线。
- `domain/.../runtime/openui/OpenUiAutofixService.java`：后端修复。
- `runtime/tool/common/openui/GetUiComponentsTool.java`：组件目录工具。
- `OpenUiRepairController.java`：修复接口。

## 主调用链

1. 模型输出包含 OpenUI 程序的内容。
2. 前端解析 segments 并决定混排渲染。
3. 如果 parser 判定不可渲染，前端收集诊断。
4. 如果 intent fix 开启，走意图修复；否则可回退整段 Thesys 修复。
5. 后端 `OpenUiAutofixService` 检查程序长度、上下文轮数和字符数上限。
6. 后端返回修复结果或 SEARCH/REPLACE 块，前端执行并再次验收。

### 单一正文入口

`assistantText` 行只有一个渲染入口：`OpenUiMarkdown`。`phase` 只决定它落在过程区还是结论区、
是否带结论卡外框，不能决定用不用 OpenUI 渲染器。否则带工具调用的轮次
（`moreRounds=true` → `INTERMEDIATE`）在流式期间会退回普通 Markdown，
OpenUI 永远等不到挂载时机，表现为“以前能流式、现在不流式”。

### 安全帧与失败显示

`OpenUiMarkdown` 将安全帧按 `sessionId + messageId` 隔离，并在 Renderer 的成功解析回调中记录最近一次可用程序：

1. 流式阶段继续把当前程序交给 Renderer 渐进解析；前向引用和未闭合语句是正常状态，不能因此拦截首屏。
2. 只要 parser 产出 root 且没有结构性错误，就记录为安全帧；`orphaned`（游离语句）
   不影响这棵树的渲染，不能作为记录门槛。
3. 只有最终帧校验失败时，才冻结最近一次安全帧，并在后台执行修复；不展示错误 DSL，也不把错误最终帧交给 Renderer。
4. 修复后的程序必须再次通过完整 parser 校验，验收成功后才切换到修复版界面。
5. 校验分两级：`error` 才阻止渲染（截断、无 root、悬空引用、组件参数错误、字面量系列无法成图）；
   `warning` 只记录（稀疏系列、运行时才求值的系列、游离语句）。
6. 修复链有界：单次请求 30s，整条链路 45s；超时/失败后保留安全帧并给出「查看原始内容」，
   不能永久停在等待态。

## 关键不变量

- 程序长度上限 100000 字符。
- 上下文最多 20 轮、8000 字符。
- 只接受 user/assistant/system/developer 角色上下文。
- 工具轮和非文本 part 文档明确丢弃。
- 前端负责可渲染性判断，后端负责修复模型调用。
- intent fix 默认关闭，不能假设所有部署都启用。
- 流式阶段按 Renderer 渐进解析；错误或未验收的最终 OpenUI 程序不能覆盖安全帧。
- 正文渲染器不按 `phase` 分叉；`warning` 级诊断不阻止渲染。

## 已知偏差

- `docs/zcode-tool-ui/`、`docs/plans/` 中有大量历史设计，当前行为以代码和测试为准。
- `OpenUiDemo` 路由只在开发环境注册，不应出现在生产路由假设中。

## 相关决策

- 校验放前端，修复放后端。
- 整段修复作为回退，意图修复是灰度方向。
- 复用主 Agent 模型目录进行意图修复，减少额外模型配置。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `ui/src/lib/openui/segments.ts`
  - `ui/src/components/openui/OpenUiMarkdown.tsx`
  - `ui/src/components/openui/openUiDisplay.ts`
  - `ui/src/components/genui/genUiActionBus.ts`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/openui/OpenUiAutofixService.java`
- 保护测试：
  - `ui/src/services/openUiRepair.test.ts`
  - `ui/src/components/genui/genUiActionBus.test.ts`
  - `ui/src/lib/markdownBlocks.test.ts`
  - `ui/src/components/openui/openUiDisplay.test.ts`
- 修改检查清单：
  - 是否改变 segments 解析或混排边界？
  - 是否改变 autofix 长度/上下文上限？
  - 是否影响 intent fix 灰度开关？
  - 是否保持前端验收、后端修复的职责边界？
