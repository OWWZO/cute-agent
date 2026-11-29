---
title: 快速开始：跑通一次本地工作台
type: tutorial
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
scope: ui + trigger + case + domain + infrastructure + cute-tool + db
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 快速开始：跑通一次本地工作台

> 命令以 `README.md` 为准，本文只给出顺序和预期结果。

## 这篇教程会完成什么

在 Windows 本机启动 React 前端、Java Agent 后端、Python 工具运行时和必要数据库，并确认页面、健康和后端链路可用。

## 开始前需要什么

- JDK 21、Maven 3.8+、MySQL 8、Python 3.11+、uv、Node.js 18+、pnpm。
- 已准备的 LLM、搜索、E2B、对象存储等凭证与地址；不要猜凭证。
- 保留用户已有改动，不 reset、不 checkout、不覆盖未提交文件。

## 一步一步操作

1. 先阅读 `README.md` 与 `CLAUDE.md`，确认当前工作区改动状态。
2. 按 `README.md` 的本地开发章节初始化 MySQL，导入 `schema.sql` 和 `data.sql`。
3. 没有 `cute-tool/.env` 时从 `cute-tool/.env_template` 创建；不要覆盖已有 `.env`。
4. 初始化 Python 工具运行时的 SQLite。
5. 启动 `cute-tool`，确认工具服务可访问。
6. 构建并启动 Java Backend，确认 `http://127.0.0.1:8100/web/health`。
7. 启动前端，确认 `http://localhost:3000`。
8. 在页面发送一条简单任务，观察 POST 返回 accepted 与 GET SSE 帧。

## 预期结果

- 前端页面可打开。
- 后端健康检查返回成功。
- 工具服务可访问。
- 一次任务能看到请求 ID、时间线事件和最终结论。

## 如果失败了先看哪里

- 端口冲突：看 `scripts/start-all.ps1` 与端口清理逻辑。
- 数据库失败：看 `docs/architecture/data-model.md`。
- 前端没有流：看 `docs/guides/runbooks/sse-no-events.md`。
- 服务启动失败：看 `docs/guides/runbooks/service-wont-start.md`。

## 下一步读什么

- `docs/product/capability-map.md`
- `docs/architecture/module-map.md`
- `docs/architecture/request-flow.md`
