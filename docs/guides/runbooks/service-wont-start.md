---
title: 排障：服务起不来
type: runbook
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: ui + trigger + case + domain + infrastructure + cute-tool + db
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 排障：服务起不来

## 症状

`cute-tool`、Java Backend 或前端启动失败，健康检查不通过，或端口无法访问。

## 先检查哪里

1. 工具链版本是否符合 `README.md`。
2. 是否缺少必需环境变量或 `.env`。
3. 端口是否被其他进程占用。
4. MySQL 是否可达，数据库和表是否已初始化。
5. `cute-tool` 是否先于 Java Backend 启动。

## 常见原因

- `.env` 缺失或配置值不合法。
- MySQL 未启动，或库表未导入。
- 端口被旧进程占用。
- Java 构建失败。
- 前端依赖未安装或 Node / pnpm 版本不匹配。

## 对应代码入口

- `README.md` 本地开发章节。
- `scripts/start-all.ps1` 与各服务启动脚本。
- `docker-compose.yml`（仅容器部署场景）。

## 验证方式

- Java：`http://127.0.0.1:8100/web/health`。
- 前端：`http://localhost:3000`。
- 工具服务：README 中的工具健康检查方式。

## 回滚或降级方式

- 停掉本次新起的服务，保留已有数据和 `.env`。
- 不要 reset、checkout 或覆盖未提交文件。
- 只启动最小链路：数据库 + `cute-tool` + Java Backend + 前端。

## 相关文档

- `docs/guides/how-to/local-setup.md`
- `docs/architecture/module-map.md`
