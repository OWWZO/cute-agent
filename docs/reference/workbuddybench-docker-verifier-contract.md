---
title: WorkBuddyBench Docker 官方验证器契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: workbuddybench hybrid docker verifier
source_zread:
supersedes:
superseded_by:
---

# WorkBuddyBench Docker 官方验证器契约

## 它解决什么问题

WorkBuddyBench 的 hybrid 模式在宿主机跑 Agent、在 Docker Linux 容器里跑官方 pytest 验证器。本文说明 Docker 环境检查、镜像与 workspace 基线、注入测试、verifier SHA、通过条件、证据字段和容器清理规则。

## 适用范围

- `runnerMode: hybrid-host-agent-docker-verifier`。
- `docker_runner.py` 的验证器执行与证据生成。
- `adapter.py` 的 workspace 准备、基线 SHA 和评分映射。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `evals/agent/src/cute_evals/benchmarks/workbuddybench/docker_runner.py`
  - `evals/agent/src/cute_evals/benchmarks/workbuddybench/adapter.py`
  - `evals/agent/src/cute_evals/benchmarks/workbuddybench/manifest.yaml`
- 保护测试：
  - `evals/agent/tests/test_workbuddybench_docker_runner.py`
  - `evals/agent/tests/test_benchmark_workbuddybench.py`

## 环境与镜像

验证器要求 Docker 可用且后端是 Linux 引擎；缺失或非 Linux 引擎抛 `DockerEnvironmentError`，评测结果记为 `docker_environment` 失败类别，不伪造通过。

结果证据记录 `dockerOs`、`dockerApi`、`dockerImage`、`dockerImageId`、容器名和容器 id。官方 verifier 的 runner 脚本 SHA256 固定为 `OFFICIAL_VERIFIER_SHA256`，进入证据的 `officialVerifierSha256` 字段。

## Workspace 与基线

Agent workspace 必须存在且包含 `.git` 基线；不允许符号链接。Docker runner 复制 workspace 时排除符号链接，并从 baseline 文件生成归档。

adapter 侧：

- `workspace.tar.gz` 必须安全解压，成员不能逃逸目标目录或写入链接逃逸。
- 如果没有 `.git` 基线，会初始化 git baseline，统一 `core.autocrlf=false`、`core.eol=lf`、`core.longpaths=true`。
- 校验 instruction、task.toml、workspace archive、verifier.toml 的 SHA256，与 manifest pin 一致。
- `verifierFamily` 必须为 `pytest_injected`，verifier run 表必须提供 command 和 cwd。

## 注入测试与通过条件

Docker 容器内把 agent patch 注入 `/workspace`，执行官方 pytest 命令，收集：

- `score.json`
- `reward.json`
- `results.xml`
- `test_output.txt`

`passed` 只有同时满足 `status == "verified"`、`reward.overall >= 1.0`、`score.test_status == "full_pass"` 才为 true。`build_error` 会归类为 `verifier_failure`，其他非 full_pass 归类为 `tests_failed`。

## 证据字段

`to_evidence()` 输出：docker OS / API、镜像、镜像 id、容器名 / id、verifier 命令、官方 verifier SHA、exit code、reward、score、输出目录、结果文件、stdout / stderr 尾部和错误分类。stdout / stderr 只保留尾部 4000 字符，避免证据过大。

无论验证成功或失败，容器都必须清理；环境类失败不能泄漏运行中的容器。

## 关键不变量

- 非 Linux Docker 环境不能继续验证。
- workspace 必须有 git 基线且不含符号链接逃逸。
- 所有 pin 文件 SHA256 必须匹配。
- 只有 full_pass 且 overall >= 1.0 才算通过。
- 证据必须包含镜像、容器、命令、SHA、reward、score 和输出文件。
- 容器必须清理。

## 修改检查清单

- 是否改变 Docker Linux 引擎检查？
- 是否改变镜像标签或 workspace 归档结构？
- 是否放宽 SHA / family / redirect / symlink 校验？
- 是否改变 passed 条件？
- 是否遗漏证据字段或容器清理？
- 是否同步两个 WorkBuddyBench 测试文件？

## 相关文档

- `docs/architecture/benchmark-adapters-and-comparison.md`
- `docs/architecture/evaluation-gates-and-benchmarks.md`
- `docs/reference/api-reference.md`
