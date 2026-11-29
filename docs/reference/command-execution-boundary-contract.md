---
title: 命令执行边界契约：远端 Bash 与宿主 CLI
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: remote sandbox shell + host CLI allowlist + artifact capture
source_zread:
supersedes:
superseded_by:
---

# 命令执行边界契约：远端 Bash 与宿主 CLI

## 它解决什么问题

项目里有两类命令执行：远端 `bash` 在沙箱里跑整段 shell，`host_cli` 在宿主机 workspace 中调用白名单 CLI。两者的工作目录、权限、产物捕获和失败语义完全不同，混用会带来越权或误判。本文固化边界。

## 适用范围

- `BashTool`：调用 cute-tool 的 bash 工具路径，在 local / e2b 远端沙箱执行。
- `HostCliTool`：调用宿主机已安装 CLI，不经过 shell。
- `HostCliPolicy`：两类宿主入口共用的白名单、只读约束、超时和代理环境策略。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/shell/BashTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/cli/HostCliTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/cli/HostCliPolicy.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/HostCliPolicyTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ShellAndWebSearchToolTest.java`

## 远端 Bash

`BashTool` 不在 Java 本机执行命令。它把 `command`、`timeoutSeconds`、`workspaceRoot`、`ownerKey`、`disabledSkillNames`、`skillLibraryRoot` 和 `maxOutputChars` 发给 cute-tool 的远端 bash 路径；沙箱 cwd 是当前会话工作区，命令路径应使用相对路径，不能使用宿主绝对路径。

身份来自 `SandboxOwnerResolver.resolve(context)`，缺少用户身份直接失败。workspace root 由 `WorkspacePaths.resolveSandboxRoot` 计算。若启用虚拟 skill 路径，还会带上 skill library root，并让脚本可调用 `skills/<name>/scripts/...`。

默认超时和配置上限来自 `SkillRuntimeOptions`：描述里显示缺省 `120s`、上限 `600s`。HTTP 读 / call timeout 为 `660s`，连接 / 写超时 `60s`。

结果判定：

- 有 FastAPI 风格 `message` 且没有 exitCode 字段时，视为通道错误。
- `ok = !timedOut && exitCode == 0`；非零退出和超时是命令业务结果，但绝不能标记成功。
- 返回字段包含 `exit_code`、`stdout`、`stderr`、`truncated`、`timed_out`、`duration_ms`、`cwd` 和可选的 `workspace_sync`。

## 宿主 CLI

`host_cli` 的 cwd 固定为会话 workspace，`args` 必须是字符串数组，禁止整段 shell。工具名必须是配置列出的二进制，且运行时 `CliExecutionPort.isResolvable(tool)` 为真；否则分别返回 `host_cli_denied` 或 `host_cli_unavailable`。

`twitter` 和 `rdt` 只允许只读命令。`HostCliPolicy` 维护写命令集合：

- twitter 禁止 bookmark、delete、favorite、follow、like、post、quote、reply、retweet、unbookmark、unfavorite、unfollow、unlike、unretweet。
- rdt 禁止 comment、login、logout、save、subscribe、upvote。

参数检查只把第一个非连字符参数当子命令；非 twitter / rdt 工具不受这套只读集合约束。

超时缺省 `120_000ms`、上限 `300_000ms`，也可由 properties 覆盖。子进程固定 `PYTHONUTF8=1`、`PYTHONIOENCODING=utf-8`；代理存在时设置大小写两套 HTTP/HTTPS/ALL_PROXY，代理为空时显式清除继承变量。

## 产物捕获

`host_cli` 使用 `CliArtifactCaptureCoordinator.acquireWorkspaceDiffLease(cwd, captureId)` 防止并发调用互相捕获文件；调用前后做 workspace 快照，再通过 `CliArtifactMaterializer` 物化报告产物。异常路径也会尝试物化部分产物。

返回字段包括 `ok`、`tool`、`exit_code`、`stdout`、`stderr`、`duration_ms`、`timed_out`、`truncated`，以及可选 `artifacts` / `artifact_failures`。非零退出通过 `ToolResultPayload.fromData` 保留失败数据，不伪装成成功。

## 关键不变量

- `bash` 只走远端沙箱，不在 Java 宿主机执行。
- `host_cli` 不经 shell，只允许白名单二进制。
- 社交 CLI 写操作必须拒绝。
- 超时 / 非零退出不能标记为成功。
- 宿主 CLI 产物捕获必须持有 workspace lease。

## 修改检查清单

- 是否改变沙箱 endpoint、workspace root 或 owner 解析？
- 是否改变 CLI 白名单或社交写命令集合？
- 是否改变超时、代理或 UTF-8 环境？
- 是否改变产物 lease / 快照？
- 是否同步 `HostCliPolicyTest` 与 `ShellAndWebSearchToolTest`？

## 相关文档

- `docs/code-mode.md`
- `docs/reference/cli-artifact-capture-contract.md`
- `docs/reference/tool-call-intent-contract.md`
