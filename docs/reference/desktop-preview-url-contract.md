---
title: 桌面预览 URL 安全契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: ui desktop preview
source_zread:
supersedes:
superseded_by:
---

# 桌面预览 URL 安全契约

## 适用范围

桌面实时预览只接受浏览器可安全加载的地址。本文说明前端 URL 解析边界，服务端中继协议另见 `docs/architecture/browser-relay.md`。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `ui/src/components/ActionView/desktopPreviewUrl.ts`
  - `ui/src/components/ActionView/DesktopPreviewPanel.tsx`
- 保护测试：
  - `ui/src/components/ActionView/DesktopPreviewPanel.test.tsx`
- 已知漂移：
  - `docs/architecture/workspace-and-artifacts.md` 覆盖 Office 预览链接安全，不覆盖桌面实时预览。

## 允许协议

`DESKTOP_PREVIEW_PROTOCOLS` 只包含：

- `http:`
- `https:`
- `blob:`

`resolveDesktopPreviewUrl()` 对空值返回 null；对不在白名单的地址写告警并返回 null。`javascript:`、`data:`、`file:` 都不能进入 iframe 或“新窗口打开”。

## 渲染边界

`DesktopPreviewPanel` 先调用 `resolveDesktopPreviewUrl(streamUrl)`；只有返回非空安全地址时才渲染 iframe 和新窗口按钮。

## 关键不变量

- 协议白名单是前端安全边界，不能依赖后端代为过滤。
- 非法地址不能进入 DOM 的 iframe src。
- 告警文本必须明确说明拒绝原因。
- 空地址不渲染预览。

## 变更记录

- 2026-11-29：根据第 35 轮只读审计新增。
