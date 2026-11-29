---
title: HTML 预览同源网页元素拾取协议
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: same-origin iframe element picker for HTML preview
source_zread:
supersedes:
superseded_by:
---

# HTML 预览同源网页元素拾取协议

## 它解决什么问题

HTML 预览支持“在页面里选一个元素加入对话”。这不是普通 UI 状态，而是一套把脚本注入 iframe、通过桥接收回结果、并在超时 / 跨源 / 卸载时清理的协议。本文记录边界，避免未来改成第三方页面时静默泄露内容或卡死。

## 适用范围

- `pickerScript.ts`：自包含注入脚本与覆盖层。
- `frameExecutor.ts`：同源 iframe 执行、桥接与超时。
- `useHtmlElementPicker.ts`：React 侧启动、取消、禁用与卸载。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `ui/src/lib/webElementPicker/pickerScript.ts`
  - `ui/src/lib/webElementPicker/frameExecutor.ts`
  - `ui/src/hooks/useHtmlElementPicker.ts`
- 保护测试：
  - `ui/src/lib/webElementPicker/pickerScript.test.ts`

## 同源前提

本项目是纯浏览器 iframe，只能操作同源文档。文件 URL 由 `normalizeFileUrlForBrowser` 改写为主应用 origin 下的工具代理路径，`srcDoc` 内联 HTML 继承父窗口 origin，因此当前可注入。

若 iframe 是第三方跨源页面，`contentDocument` 会抛 SecurityError；`frameExecutor` 明确抛 `CrossOriginPreviewError`，文案是“预览页面与主应用不同源，无法注入元素选择脚本”，不会静默卡住。

## 注入脚本

`webElementPickerScript` 通过 `Function.prototype.toString()` 序列化后注入，因此必须自包含，不能引用模块作用域变量或函数。

脚本行为：

- 全局状态键 `__cuteWebElementPicker`；重复启动先调用已有实例的 cancel。
- 创建覆盖层，标记 `data-cute-web-element-picker`，鼠标悬停高亮元素，点击或 Esc 结束。
- 密码输入框只返回 `[masked password input]`，不读 value。
- 文本最大 `4000` 字符，HTML 最大 `6000` 字符，属性值最大 `500` 字符。
- 只收集 id、class、href、src、alt、title、name、type、placeholder 和 aria-* 属性，显式排除 value。
- 生成 CSS selector 时最多向上遍历 8 层，id 优先，否则用 tag + 最多两个 class。
- 返回 `{ status: "cancelled" }` 或 `{ status: "selected", element }`。

## 桥接与超时

`executeScriptInIframe(iframe, script, timeoutMs=120000)`：

1. 检查 iframe / contentWindow / document / documentElement 是否就绪。
2. 生成随机 token 与 `_reject` 键，挂到 iframe window 上作为桥接函数。
3. 注入 `<script>`，脚本内用 Promise 包装 picker，resolve 调 token 函数，reject 调 reject 函数。
4. 任一结果先 `settle`，清理定时器、桥接函数和 script 元素，保证只 resolve / reject 一次。

超时返回“网页元素选择超时”；跨源错误单独抛出。

## React 生命周期

`useHtmlElementPicker` 用 `activeRunRef` 防止旧运行覆盖新运行：

- `startPicking` 递增 runId，执行脚本，结果校验通过后再 `dispatchWebElementAddToChat`。
- `cancelPicking` 递增 runId、设置非 picking，并注入 cancel 脚本；跨源 / 卸载导致取消失败时静默忽略。
- `enabled=false` 且正在选择时自动取消。
- 组件卸载时取消。
- 外层窗口捕获阶段监听 Esc；焦点在 iframe 内时由注入脚本自己处理。

## 关键不变量

- 注入脚本必须自包含。
- 只能拾取同源页面。
- 密码和 value 不能进入 payload。
- 文本 / HTML / 属性必须截断。
- 每次运行只能 settle 一次且必须清理桥接。

## 修改检查清单

- 是否改变全局状态键或覆盖层标记？
- 是否新增允许属性？是否可能包含 value / token / 凭证？
- 是否改变截断长度？
- 是否改变桥接 token 或清理顺序？
- 是否同步 `pickerScript.test.ts`？

## 相关文档

- `docs/architecture/frontend-architecture.md`
- `docs/reference/frontend-file-preview-contract.md`
- `docs/product/DESIGN.md`
