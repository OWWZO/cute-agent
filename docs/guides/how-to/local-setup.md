---
title: 如何准备本地开发环境
type: how-to
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
scope: ui + trigger + case + domain + infrastructure + cute-tool + db
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 如何准备本地开发环境

> 本文只总结准备项和验证顺序，不复制 README 的长命令。

## 什么时候用这篇

第一次在本机跑 Cute-agent，或者换机器、换数据库、换 Python 环境后重新准备开发环境。

## 操作步骤

1. 检查工具链：JDK 21、Maven 3.8+、MySQL 8、Python 3.11+、uv、Node.js 18+、pnpm。
2. 检查 Git 工作区，保留已有改动；禁止 reset、checkout 或覆盖未提交文件。
3. 创建或确认 MySQL 数据库，按 `README.md` 的顺序导入 `schema.sql` 与 `data.sql`。
4. 准备 `cute-tool/.env`：只从模板创建新文件，不覆盖已有文件。
5. 初始化 `cute-tool` 的 SQLite，再启动工具运行时。
6. 构建并启动 Java Backend。
7. 安装前端依赖并启动开发服务器。

## 验证方式

- `cute-tool`：按 README 的工具健康检查方式确认。
- Java：`http://127.0.0.1:8100/web/health` 成功。
- 前端：`http://localhost:3000` 成功。
- 端到端：发送一条最小任务，确认 POST accepted、GET SSE 有帧、结论出现。

## 常见失败

- 缺凭证：停止启动，列出变量名、用途和示例格式，不要编造。
- 旧库缺列：按 `docs/architecture/data-model.md` 的迁移清单核对。
- 端口被占：先确认哪个进程占用，再决定是否清理。

## 回滚或清理

- 不删除数据文件。
- 不覆盖已有 `.env`。
- 启动失败时先停掉新起的服务，再按日志定位，不重置工作区。
