---
title: 本地一键启动脚本编排
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: start-all.ps1 and service startup scripts
source_zread:
supersedes:
superseded_by:
---

# 本地一键启动脚本编排

## 它解决什么问题

说明本地四个服务的启动顺序、端口、清理策略和环境变量，避免手动启动时端口冲突或评测后端连错 Java 服务。

## 适用范围

- `scripts/start-all.ps1`
- `scripts/start-python.ps1`
- `scripts/start-backend.ps1`
- `scripts/start-eval.ps1`
- `scripts/start-frontend.ps1`

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `scripts/start-all.ps1`
  - `scripts/start-backend.ps1`
  - `scripts/start-frontend.ps1`
  - `scripts/start-python.ps1`
  - `scripts/start-eval.ps1`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/WorkspacePathsTest.java`

## 字段 / 契约来源

`start-all.ps1` 依次打开四个独立窗口：`cute-python`、`cute-backend`、`cute-eval`、`cute-frontend`，每个窗口间隔 2 秒。前端最后启动，因为它要连接已运行的 Java 后端。

端口分配：Java 后端 8100，前端 3000，Python API 1601，Python sandbox 1602，评测后端 8765。

各子脚本启动前都会停止占用自身端口的旧进程；Python 脚本会清理进程树，评测脚本会在退出时再次清理。

`start-eval.ps1` 把 Java 后端地址环境变量设为 `http://127.0.0.1:8100`，把 task-review 配置指向仓库内的 `evals/agent/config/task-review.yaml`，并把 `PYTHONPATH` 设为 `src`。

## 默认值与不变量

- 重复执行 `start-all.ps1` 等价于重启全部服务。
- 关闭某个服务窗口只停止该服务。
- Java 脚本使用 `mvn -am compile`，不先打完整 jar。
- classpath 缓存在 `scripts/.classpath.txt`，文件缺失、POM 更新或缓存依赖失效时，只执行 `dependency:build-classpath` 重新解析，不执行工程模块安装。
- 前端没有预构建步骤，dev server 直接热更新。
- Python 依赖变化时需要手动 `uv sync`，启动脚本不负责安装。
- 评测虚拟环境缺失时直接报错，并提示安装 service/judge extra。

## 修改检查清单

- 是否改变端口？
- 是否改变启动顺序导致前端或评测连不上后端？
- 是否遗漏端口清理导致孤儿进程？
- 是否同步 downstream 配置中的 base URL？
