---
title: Skill 脚本执行运行时契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: cute-tool script runner + isolated skill workspace
source_zread:
supersedes:
superseded_by:
---

# Skill 脚本执行运行时契约

## 它解决什么问题

Skill 文档此前只覆盖 frontmatter、`scripts.yaml` 发现与安全写回，不覆盖真正执行态。本文说明脚本执行时的临时工作区隔离、五种 runtime、路径逃逸拒绝、超时杀进程、产物 diff 和上传失败语义。

## 适用范围

- `POST /script_runner`。
- `skill_base_path` / `script_path` 的路径边界。
- Python、Node、shell、PowerShell、bat 五种 runtime。
- 脚本生成文件的收集与上传。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `cute-tool/cute_tool/tool/script_runtime.py`
  - `cute-tool/cute_tool/tool/script_runner.py`
  - `cute-tool/cute_tool/model/protocal.py`
  - `cute-tool/cute_tool/api/tool.py`
- 保护测试：
  - `cute-tool/tests/test_script_runner.py`
- 已知漂移：
  - `docs/reference/skill-package-frontmatter-and-script-contract.md` 只覆盖包发现与写回，不覆盖执行态。

## 执行流程

1. `resolve_script_path` 校验脚本在已注册 skill 根目录内，且是普通文件。
2. `prepare_workspace` 把 skill 目录复制到新的 `skill-runner-*` 临时目录。
3. 参数写入隔离工作区的 `.skill/arguments.json`，并记录执行前文件快照。
4. `resolve_workspace_script` 再次把脚本路径映射到隔离工作区并校验不逃逸。
5. `execute_script` 用固定 cwd 和注入环境变量启动子进程。
6. 执行后按快照 diff 收集新增或变化文件，排除 `.skill/` 运行元数据。
7. 产物逐文件上传；无论成功失败，finally 都清理临时工作区。

原始 skill 注册目录不会被脚本修改，避免一次执行污染下一次运行。

## Runtime 与环境变量

`SUPPORTED_RUNTIMES` 固定为 `python`、`node`、`shell`、`powershell`、`bat`。未知 runtime 直接拒绝。

可执行文件解析顺序是先读专用环境变量，再按候选命令查找；Python 优先用 cute-tool 本地 `.venv`。PowerShell 固定使用 `-NoProfile -ExecutionPolicy Bypass -File`，bat 使用 `cmd /c`。

子进程注入：

- `SKILL_ARGUMENTS_JSON`
- `SKILL_ARGUMENTS_FILE`
- `SKILL_WORKSPACE`
- `SKILL_OUTPUT_DIR`

参数同时提供 JSON 内容和文件路径，兼容不同 runtime 的读取方式。

## 超时与失败语义

- `timeout_seconds` 至少按 1 秒处理。
- 超时时先 `process.kill()`，再 `communicate()` drain 管道，防止子进程继续占用临时工作区。
- 超时结果固定 `exit_code=-1`、`summary=脚本执行超时`。
- stdout / stderr 优先 UTF-8 解码，失败时 replace。
- 路径逃逸、未知 runtime、找不到可执行文件等拒绝场景统一返回 `success=false`，异常消息可读，不返回空 rejected。

## 产物上传语义

- 只有相对基线发生变化的业务文件会上传；`.skill/` 元数据不上传。
- 单个文件上传失败记录 warning 和 `upload_errors`，不覆盖脚本本身 stdout。
- 只要存在上传错误，`success=false`，summary 改为“产物上传失败”，stderr 追加错误说明。
- 成功上传的文件进入 `file_info`，供调用方继续引用。

## 关键不变量

- 脚本必须在 skill 根目录和隔离工作区双重校验内。
- 每次执行使用独立临时目录，原始 skill 目录只读。
- 未知 runtime fail-closed。
- 超时必须杀进程并 drain。
- 产物 diff 排除运行元数据。
- 上传失败不能伪装成完全成功。

## 修改检查清单

- 是否新增 runtime？是否同步 `SUPPORTED_RUNTIMES` 和命令构造？
- 是否改变路径包含关系校验？
- 是否继续排除 `.skill/` 产物？
- 超时是否先 kill 再 drain？
- 上传失败是否仍反映到 `success`？
- 是否同步 `test_script_runner.py`？

## 相关文档

- `docs/reference/skill-package-frontmatter-and-script-contract.md`
- `docs/reference/e2b-skill-sync-contract.md`
- `docs/reference/file-service-artifact-publishing-contract.md`
