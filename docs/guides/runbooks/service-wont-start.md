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
6. `scripts/start-all.ps1` 是否停在“等待 Python/后端/前端就绪”的某一步。
7. 首次启动或更新 POM 后，`cute-backend` 窗口是否正在重新解析 classpath；该步骤只解析依赖，不应出现工程模块安装或全量打包。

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

- Python：`http://127.0.0.1:1601/health`（默认轻量；`?warmup=true` 才加载 embedding 模型）。
- Java：`http://127.0.0.1:8100/actuator/health`；`dataAgentCapability` 组件显示 `qdrant` / `es` / `embedding` 状态。
- 前端：`http://localhost:3000`。

## 能力降级怎么看

- `DEGRADED`：依赖暂时不可用，已安排重试；查询链路会走非向量/非 ES 兜底。
- `DISABLED`：配置关闭或永久错误（如 DNS 解析失败、配置非法），不会自动重试。
- `AVAILABLE`：初始化成功，查询链路可以使用。
- 运行中依赖恢复后，重试成功会自动回到 `AVAILABLE`，不需要重启 Java。

## 回滚或降级方式

- 停掉本次新起的服务，保留已有数据和 `.env`。
- 不要 reset、checkout 或覆盖未提交文件。
- 只启动最小链路：数据库 + `cute-tool` + Java Backend + 前端。

## 相关文档

- `docs/guides/how-to/local-setup.md`
- `docs/architecture/module-map.md`
