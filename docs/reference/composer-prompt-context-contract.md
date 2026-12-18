---
title: Composer Prompt 上下文尾块协议
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-18
verified_commit: 86e17304
scope: code comment + conversation selection + web element prompt contexts
source_zread:
supersedes:
superseded_by:
---

# Composer Prompt 上下文尾块协议

## 它解决什么问题

说明三类“加入聊天”的上下文（代码评论、会话选段、网页元素）如何通过 window 事件进入输入框、怎样序列化成 prompt 尾块，以及预算和会话切换规则。

## 适用范围

- `ui/src/lib/promptContexts/*`
- `ui/src/hooks/useComposerPromptContexts.ts`
- `ui/src/lib/webElementPicker/*`
- `ui/src/hooks/useHtmlElementPicker.ts`

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `ui/src/lib/promptContexts/serialize.ts`
  - `ui/src/lib/promptContexts/types.ts`
  - `ui/src/hooks/useComposerPromptContexts.ts`
  - `ui/src/lib/webElementPicker/pickerScript.ts`
  - `ui/src/hooks/useHtmlElementPicker.ts`
- 保护测试：
  - `ui/src/lib/promptContexts/serialize.test.ts`

## 字段 / 契约来源

三类上下文都只识别 prompt 尾块。序列化顺序是正文 → 选段 → 代码评论 → 网页元素；解析顺序严格相反：网页元素 → 代码评论 → 选段 → 正文。

事件名由 `promptContexts` 统一导出，包括 add/remove 两类：code comment、conversation selection、web element。hook 将事件汇聚为三组 chip 数组，并按内容键去重。

上下文尾块不参与正文的 `MAX_QUERY_CHARS` 截断，而是独立预算：最多 24 条、24,000 字符。超过预算时拒绝继续追加，不静默截断尾块。

附件不走尾块：图片/文件在正文光标位置留下 `[Image #N]` / `[File #N]` 占位符，
由后端展开成工作区 asset token；尾块只服务代码评论、会话选段和网页元素。两者不能互相
替代，也不能把附件路径重复塞进尾块。

网页元素拾取脚本通过 `Function.prototype.toString()` 注入 iframe，因此必须自包含，不能引用模块作用域变量。密码输入框的文本被替换为 `[masked password input]`。

## 默认值与不变量

- 调用方必须先把正文截到上限，再序列化上下文。
- 会话切换时清空所有上下文，避免带进新会话。
- 去重键覆盖来源路径、行号、评论/文本或网页 selector。
- 新增上下文超过 24 条或 24,000 字符时保持原状态。
- 删除事件只按 id 删除，不重建其它上下文。
- 网页元素选择器必须自包含；跨源 iframe 无法注入。

## 修改检查清单

- 是否改变序列化/解析顺序？
- 是否改变事件名或 payload 字段？
- 是否改变独立预算？
- 是否让上下文参与正文截断？
- 是否破坏注入脚本的自包含性？
