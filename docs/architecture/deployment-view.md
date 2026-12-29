---
title: 部署视图
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: docker + app + cute-tool + ui
source_zread:
supersedes:
superseded_by:
---

Ubuntu server-bundle 的 payload 生成、模板渲染和历史命名兼容边界见 `docs/dev-ops/server-bundle-packaging-contract.md`。

# 部署视图

## 它解决什么问题

本文说明 Compose 部署中的服务拓扑、端口、共享卷和配置边界。部署模板以 `docker-compose.yml` 为准。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `docker-compose.yml`
  - `Cute-agent-app/src/main/resources/application.yml`
  - `Cute-agent-app/src/main/resources/application-prod.yml`
  - `cute-tool/.env_template`
  - `ui/vite.config.ts`
- 关键数据表 / 事件字段：无；本文关注服务发现、端口与文件卷
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/dao/AiClientProtocolMigrationTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SpringRuntimeBoundaryTest.java`
- 已知漂移：本地启动与 Compose 启动的环境变量取值不同；本文只描述 Compose 基线。

## 字段 / 契约来源

- 服务定义：`docker-compose.yml`
- 后端配置：`application.yml`、`application-prod.yml`
- 工具服务配置：`cute-tool/.env_template`
- 前端构建变量：`ui/vite.config.ts`

## 默认值来源

- `WEB_PORT` 默认 `3000`。
- MySQL 数据库默认 `ai-agent-station`，用户默认 `cute`。
- `CUTE_TOOL_BASE_URL` 在 Compose 内为 `http://cute-tool:1601`。
- `CUTE_FILE_ARTIFACT_LOCAL_FILE_MODE` 默认 `register`，依赖 backend 与 cute-tool 共享 `cute-data` 卷。

## 影响范围

部署配置会影响服务发现、文件产物、沙箱会话、协议默认值和前端代理。

## 保护测试

- `Cute-agent-app/src/test/java/org/wwz/ai/test/dao/AiClientProtocolMigrationTest.java`
- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SpringRuntimeBoundaryTest.java`

## 修改检查清单

1. 同步 `docker-compose.yml` 和本文服务表。
2. 同步 `cute-tool/.env_template`。
3. 检查端口、卷和 healthcheck。
4. 检查共享卷模式下 artifact 的 `register` / `upload` 选择。

## 服务拓扑

```text
浏览器
  → frontend（Nginx，${WEB_PORT:-3000}:80）
      → cute-backend（Java Agent Runtime）
          → mysql
          → cute-tool（FastAPI 工具服务，1601）
              → cute-sandbox（沙箱服务，1602）
```

## 服务表

| 服务 | 镜像 / 构建目标 | 内部端口 | 外部端口 | 依赖 | 关键卷 |
|---|---|---|---|---|---|
| `mysql` | `mysql:8.4` | `3306` | 无 | 无 | `mysql-data` |
| `cute-sandbox` | Dockerfile target `cute-tool` | `1602` | 无 | 无 | `cute-data` |
| `cute-tool` | Dockerfile target `cute-tool` | `1601` | 无 | `cute-sandbox` healthy | `cute-data` |
| `cute-backend` | Dockerfile target `backend` | 由 Spring 配置决定 | 无 | `mysql`、`cute-tool` healthy | `cute-data` |
| `frontend` | Dockerfile target `frontend` | `80` | `${WEB_PORT:-3000}` | `cute-backend`、`cute-tool` | 无 |

## 配置边界

| 配置 | 来源 | 说明 |
|---|---|---|
| `MYSQL_PASSWORD` / `MYSQL_ROOT_PASSWORD` | 环境变量，必填 | 不写入文档或 Git |
| `ADAPTER_HOST_SECRET` | 环境变量，必填 | 浏览器 / Host 适配安全边界 |
| `OPENAI_API_KEY` 等模型凭证 | `cute-tool/.env` | 缺凭证时不要猜值 |
| `CUTE_TOOL_BASE_URL` | backend 环境变量 | Compose 内走服务名 |
| `FILE_SERVER_URL` / `FILE_SERVER_INTERNAL_URL` | tool / sandbox 环境变量 | 产物访问的内外网边界 |
| `SERVICE_BASE_URL` | 前端构建参数 | 浏览器访问后端的地址 |

## 文件与沙箱边界

- backend 与 cute-tool / cute-sandbox 共享 `cute-data`。
- Home 父目录为 `/data/home-data`（`CUTE_HOME_ROOT`，双端同值、绝对路径）；旧 `/data/skilloutput` 已删除。部署前逐项核对见 `docs/architecture/home-deployment-checklist.md`（单 worker、rg、0600、协议版本、备份、黑名单）。
- 共享卷模式下 `CUTE_FILE_ARTIFACT_LOCAL_FILE_MODE=register`，走零拷贝登记。
- 非共享卷部署不能盲目沿用 `register`，需要改为 `upload`。

## 健康检查

- MySQL：`mysqladmin ping`
- cute-tool：`GET http://127.0.0.1:1601/docs`
- cute-sandbox：`GET http://127.0.0.1:1602/docs`

## 相关文档

- [`../reference/config-reference.md`](../reference/config-reference.md)
- [`../guides/how-to/local-setup.md`](../guides/how-to/local-setup.md)
- [`../guides/runbooks/service-wont-start.md`](../guides/runbooks/service-wont-start.md)
