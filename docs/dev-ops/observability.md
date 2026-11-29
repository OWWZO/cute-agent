---
title: 可观测性与运维监控
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: prometheus + grafana + elk + ci + scripts
source_zread:
supersedes:
superseded_by:
---

# 可观测性与运维监控

## 它解决什么问题

本文说明当前项目的可观测性配置分布：运行指标走 Prometheus + Grafana，日志走 Logstash + Elasticsearch + Kibana，评测与 OCR 有 GitHub Actions，本机启停有 `scripts/` 下的 PowerShell。

## 适用范围

- 本地或服务器部署的监控栈。
- 日志检索与索引排障。
- CI 自动评测与 OCR review。
- Windows 本机启动脚本与文档检查脚本。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `docs/dev-ops/docker-compose-grafana.yml`
  - `docs/dev-ops/docker-compose-elk.yml`
  - `docs/dev-ops/prometheus/prometheus.yml`
  - `docs/dev-ops/logstash/logstash.conf`
  - `docs/dev-ops/generate-metrics-windows.ps1`
  - `.github/workflows/agent-eval-pr.yml`
  - `.github/workflows/ocr-review.yml`

## 字段 / 契约来源

Prometheus 配置来自 `docs/dev-ops/prometheus/prometheus.yml`，Grafana 数据源来自 `docs/dev-ops/grafana/provisioning/datasources/datasource.yml`，ELK 日志管线来自 `docs/dev-ops/logstash/logstash.conf`，Kibana 配置来自 `docs/dev-ops/kibana/config/kibana.yml`。

`docs/dev-ops/java21-virtual-threads.md` 说明 Actuator 指标端点 `/actuator/metrics`、`/actuator/prometheus` 及虚拟线程候选运行需要保留的证据。

## 默认值与不变量

- 监控栈不是主应用 Compose 的必需部分，通常单独启动。
- `docker-compose-grafana.yml` 与 `docker-compose-grafana-aliyun.yml` 是两类镜像源配置，不应混用。
- `docker-compose-elk.yml` 与 `docker-compose-elk-aliyun.yml` 同理。
- Grafana / ELK compose 中曾出现明文 API key 示例，部署时必须改为秘密管理或环境变量，不能把示例当安全默认。
- `generate-metrics-windows.ps1` 生成的是模拟 Prometheus 文本指标，用于测试链路，不代表真实业务指标。
- CI workflow 是评测/OCR 自动化入口，不应把它们视为部署流水线。

## 运维视图

### 指标链路

应用或 node exporter 暴露指标 → Prometheus 抓取 → Grafana 展示。Windows 模拟脚本写入临时 `.prom` 文件，供 textfile collector 采集。

### 日志链路

应用日志 → Logstash pipeline → Elasticsearch 索引 `springboot-logstash-*` → Kibana 查询。

### 自动化链路

- `agent-eval-pr.yml`：PR 上的评测。
- `agent-eval-nightly.yml`：夜间评测。
- `agent-eval-release.yml`：发布相关评测。
- `ocr-review.yml`：OCR review。

### 本机脚本

- `scripts/start-backend.ps1`
- `scripts/start-frontend.ps1`
- `scripts/start-python.ps1`
- `scripts/start-eval.ps1`
- `scripts/start-all.ps1`
- `scripts/check-docs.ps1`
- `scripts/check-docs-extended.ps1`

## 证据

- `docs/dev-ops/ubuntu/README.md` 提供服务器侧背景。
- `docs/dev-ops/java21-virtual-threads.md` 提供虚拟线程压测与指标证据要求。
- 文档检查由 `scripts/check-docs.ps1` 与 `scripts/check-docs-extended.ps1` 完成。

## 变更记录

- 2026-11-29：新增本页，补齐监控、日志、CI 与本机脚本的入口索引。

## 修改检查清单

- 是否区分本地 compose 与阿里云镜像 compose？
- 是否避免把示例 secret 当成生产配置？
- 是否说明模拟指标和真实业务指标的区别？
- 新增 workflow 后是否同步本页？
- 新增运维脚本后是否同步本页？
