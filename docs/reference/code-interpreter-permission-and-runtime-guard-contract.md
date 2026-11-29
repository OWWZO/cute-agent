---
title: Code Interpreter 权限策略与运行时 I/O 守卫契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: cute-tool code interpreter / code execution
source_zread:
supersedes:
superseded_by:
---

# Code Interpreter 权限策略与运行时 I/O 守卫契约

## 它解决什么问题

本文说明代码解释器如何把模型生成的代码限制在授权文件和目录内：静态 AST 校验负责提前拦住高风险写法，运行时 I/O 守卫负责兜住动态路径逃逸，权限错误会被整理成模型可自修的 observation。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `cute-tool/cute_tool/tool/code_interpreter_policy.py`
  - `cute-tool/cute_tool/tool/code_interpreter_runtime_guard.py`
  - `cute-tool/cute_tool/tool/ci_agent.py`
- 保护测试：
  - `cute-tool/tests/test_ci_agent_permission_recovery.py`
- 已知漂移：
  - 环境变量默认值以当前代码为准，本文只写契约不写部署取值。

## 权限档位

| 档位 | 使用入口 | 工作区权限 | 注入 helper |
|---|---|---|---|
| `analysis` | code interpreter | 可读写工作区，并受输入文件与输出目录约束 | `build_output_path`、`resolve_input_path`、`read_text_file`、`write_text_file` |
| `workspace` | code execution | 可读写工作区，对齐 bash 权限 | `read_text_file`、`write_text_file`、`build_workspace_path` |

不可变策略对象 `CodeInterpreterPermissionPolicy` 保存 `profile`、`workspace_root`、`output_dir`、`input_file_paths`、允许读路径与根、允许写根、授权 import 列表。它同时提供两套视图：`to_prompt_context()` 告诉模型当前档位和可用 helper，`to_runtime_variables()` 把工作区路径、输入文件等注入解释器状态。

三个开关控制防线：

- `CODE_INTERPRETER_ENABLE_PRE_EXECUTION_VALIDATION`：启用执行前静态校验。
- `CODE_INTERPRETER_ENABLE_PATH_SANDBOX`：启用路径白名单校验。
- `CODE_INTERPRETER_ENABLE_RUNTIME_DOUBLE_CHECK`：启用运行时 I/O 二次校验。

## 静态校验

`code_interpreter_policy.py` 用 AST 检查：

- 禁止导入 `ctypes`、`os`、`pickle`、`shutil`、`subprocess`、`xlrd` 等高风险模块，并检查别名绕过。
- 禁止 `compile`、`eval`、`exec`、`__import__`、`getattr`、`globals`、`locals` 等动态调用，禁止 helper 名覆盖。
- 禁止 `unlink`、`rmdir` 等破坏性文件调用。
- 对 `read_csv`、`read_excel`、`read_text`、`build_output_path`、`savefig`、`to_excel` 等读写调用检查 path 参数。
- 受控 helper 构造的路径用 `HelperPathReference` 标记，运行时仍要继续校验。

## 运行时 I/O 守卫

`code_interpreter_runtime_guard.py` 在真正执行用户代码时安装全局一次性 patch，但当前策略放在 `ContextVar` 中，避免并发请求互相串权限。

守卫覆盖：

- `builtins.open`、`io.open`、`os.open`。
- `Path.open`、`read_text`、`read_bytes`、`write_text`、`write_bytes`、`mkdir`、`touch`、`exists`、`is_dir`、`is_file`、`iterdir`、`glob`、`rglob`、`stat`、`rename`、`replace`。
- pandas 的 `read_csv`、`read_excel`、`read_html`、`read_json`、`read_table`。
- `DataFrame.to_csv`、`to_excel`、`to_html`、`to_json`、`to_markdown`、`ExcelWriter.__init__`。
- matplotlib `savefig`。

`open` 的 `w`、`a`、`x`、`+` 都按写权限检查，其余按读权限检查。`os.open` 根据 flags 推导读写。内部路径规范化时用 `_bypass_runtime_guard()` 临时关闭守卫，避免自递归。

权限错误通过 `__CI_PERMISSION__` marker 序列化到执行器异常文本，`extract_runtime_permission_error()` 只解析最后一个标记，JSON 损坏时按普通执行错误交回上层。

## 自修复 observation

`ci_agent.py` 把 `CodeExecutionPermissionError` 整理成模型可执行的反馈：

- 写明 `blocked_reason`、`detail`、`permission_profile` 和允许的 input files。
- 明确建议用 `resolve_input_path('文件名')` 读取输入文件。
- 明确建议用 `build_output_path('中文文件名.xlsx')` 写输出文件。
- 继续使用 `pathlib`、`pandas`、`savefig` 直接路径时，最终路径也必须落在授权目录内。

测试 `test_ci_agent_permission_recovery.py` 锁定两步恢复：第一步动态路径写入被拒，observation 包含 `build_output_path` 和具体错误；第二步模型改用受控输出路径，得到 `permission-fixed`。

## 关键不变量

- 静态校验与运行时守卫是两道防线，不能互相替代。
- 策略对象不可变；每次请求只切换 `ContextVar` 中的当前策略。
- 权限失败不是普通语法错误，必须恢复成 `CodeExecutionPermissionError`。
- 拒绝后要给模型具体修正建议，不能只说“失败”。
- 输入文件只读；工作区读写 root 必须由 policy 约束。

## 变更记录

- 2026-11-29：根据第 30 轮只读审计新增。
