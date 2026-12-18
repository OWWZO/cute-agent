---
title: 配置参考
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: app + cute-tool + ui + docker
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 配置参考

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-app/src/main/resources/application.yml`
  - `Cute-agent-app/src/main/resources/application-prod.yml`
  - `cute-tool/.env_template`
  - `docker-compose.yml`
  - `ui/vite.config.ts`
- 关键数据表 / 事件字段：`MYSQL_*`、`OPENAI_API_KEY`、`CUTE_TOOL_BASE_URL`、`llm.default.api_mode`
- 保护测试：
  - `Cute-agent-app/src/main/resources/application.yml`
  - `Cute-agent-app/src/main/resources/application-prod.yml`
- 已知漂移：`application-dev.yml`、`.env` 等本地真实配置不纳入文档或 Git。

## 字段 / 契约来源

| 配置组 | 来源 | 说明 |
|---|---|---|
| Java Boot | `application.yml`、`application-prod.yml` | 后端、数据库、LLM、工具地址 |
| Python 工具服务 | `cute-tool/.env_template` | DeepSearch、RAG、E2B、搜索 |
| 前端 | `ui/.env`、`vite.config.ts` | 服务地址、构建与代理 |
| Compose | `docker-compose.yml` | 服务发现、端口、环境变量注入 |

## 默认值来源

- 模板文件给出非敏感默认值；真实密钥只存在本地环境。
- `application-prod.yml` 是不含真实凭证的生产模板。
- Compose 中 `CUTE_TOOL_BASE_URL` 使用服务名解析，不是本机地址。

## 影响范围

配置改动会影响启动、协议选择、工具服务连通性、文件产物路径和前端代理。

## 保护测试

- 启动检查：缺凭证时停止启动并列出变量名。
- 部署检查：Compose 启动后验证服务发现与端口。

## 修改检查清单

1. 只改模板，不提交真实密钥。
2. 同步 `README.md` 的启动说明。
3. 检查协议默认值与 [`protocol-contracts.md`](protocol-contracts.md) 是否一致。
4. 检查 `known-drift.md` 是否需要记录本地配置漂移。

## 适用范围

本文只列配置来源、关键变量和边界，不复制密钥或真实地址。

## 配置来源

| 来源 | 典型文件 | 负责范围 |
|---|---|---|
| Java Boot 配置 | `Cute-agent-app/src/main/resources/application.yml`、`application-prod.yml` | 后端运行参数、数据库、LLM、工具地址 |
| Python `.env` | `cute-tool/.env_template`、`cute-tool/.env` | 工具运行时、LLM、搜索、E2B、RAG |
| 前端环境变量 | `ui/.env`、`vite.config.ts` | `SERVICE_BASE_URL`、构建与代理 |
| Compose 注入 | `docker-compose.yml` | MySQL、Backend、Tool、Nginx 服务间配置 |

## 关键变量

| 变量 | 作用 | 注意 |
|---|---|---|
| `MYSQL_HOST` / `MYSQL_PORT` / `MYSQL_DATABASE` | 数据库连接 | 容器与本机启动时值不同 |
| `MYSQL_PASSWORD` / `MYSQL_ROOT_PASSWORD` | 数据库凭证 | 不写入文档或 Git |
| `OPENAI_API_KEY` / `OPENAI_BASE_URL` | 模型调用 | 缺凭证时停止启动，不猜值 |
| `CUTE_TOOL_BASE_URL` | Java 访问 Python 工具服务 | Compose 内为 `http://cute-tool:1601` |
| `WEB_FETCH_SMART_EXTRACT` | 生产环境 WebFetch 是否启用二次模型提炼 | 默认 `false`；WebFetch 默认只返回抓取正文且入参只需要 `url`，设为 `true` 才启用模型提炼 |
| `WEB_PORT` | 前端 / Nginx 暴露端口 | Compose 默认 `3000` |
| `llm.default.api_mode` | 默认协议模式 | 与 `specs/031` 的 fail-closed 规则一起看 |

## 默认值与不变量

1. `application-prod.yml` 是无真实凭证的生产配置模板。
2. 不要把 `application-dev.yml` 的真实密钥复制到生产配置。
3. 没有 `.env` 时从模板创建，不覆盖已有文件。
4. 缺失必需凭证时停止启动，列出变量名、用途和格式。

## 证据

- `README.md` 本地部署与 Compose 部署章节。
- `docker-compose.yml`
- `cute-tool/.env_template`
- `Cute-agent-app/src/main/resources/application-prod.yml`
