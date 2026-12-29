---
title: E2B 会话内 Skill 增量同步
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-29
verified_commit: 86e17304
scope: e2b skills sync + disabled skills + size mtime incremental
source_zread:
supersedes:
superseded_by:
---

# E2B 会话内 Skill 增量同步

## 它解决什么问题

本文说明 E2B 会话中的 `skills/` 不是普通 workspace 双向镜像，而是按引用解析、按启用项过滤、按 size + mtime 增量上传的专用同步流程。

## 适用范围

- bash / code execution 请求中的 `skills/` 引用。
- `skillLibraryRoot` 与 `disabledSkillNames`。
- E2B 远端 skills 目录推送。
- 普通业务文件双向镜像与 skills 专用同步的边界。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `cute-tool/cute_tool/tool/e2b_skill_sync.py`
  - `cute-tool/cute_tool/tool/bash_sandbox.py`
  - `cute-tool/cute_tool/tool/direct_code_execution.py`
  - `cute-tool/cute_tool/model/protocal.py`
  - `cute-tool/cute_tool/tool/e2b_session_sync.py`
- 保护测试：
  - `cute-tool/tests/test_e2b_skill_sync.py`
  - `cute-tool/tests/test_e2b_home_callers.py`

## 字段 / 契约来源

`e2b_skill_sync.py` 从源码或命令中解析 literal path `skills/<name>`，只推送启用且真实存在的 Skill。已存在文件默认按 size + mtime 判断是否跳过；可选 SHA-256 复核用于更严格一致性。

`direct_code_execution.py` 在请求中携带 `skillLibraryRoot` 和 `disabledSkillNames`，并解析 `skills=` 结果。`e2b_session_sync.py` 明确区分 `input/**` 只推送、普通业务文件双向同步、`skills/**` 走专用流程。登录用户共享 Home 路径（阶段 4）系统技能本体推 `<E2B_WORKDIR>/.cute-system-skills/<name>`（同步根外，不污染 Home、不进 journal），在 `home/skills/<name>` 与 `home/workspace/skills/<name>` 挂 symlink 保持 `skills/<name>/...` 契约，本地同名用户技能优先不挂；Home 路径不再 `record_uploaded` 登记 manifest，跨调用增量跳过靠进程内 `skill_upload_cache`（进程重启首轮全量重推）；技能回写从 `.cute-system-skills` 读。visitor 回退旧 `<session>/skills` + manifest 登记，阶段 6 删除。

## 默认值与不变量

- 只解析带 `skills/` 的 literal path，不做模糊扫描。
- 禁用名单中的 Skill 不能推送。
- 缺失的 Skill 不能创建空目录或幽灵引用。
- 符号链接和缓存目录跳过。
- 远端路径必须经过安全检查。
- size + mtime 是默认增量判断，SHA-256 复核是可选增强。
- skills 生成物不能混进普通 workspace 双向同步。

## 修改检查清单

- 是否扩大引用解析规则？
- 是否改变禁用名单大小写处理？
- 是否跳过远端路径安全检查？
- 是否把 skills 交给普通双向镜像？
- 是否同步 e2b skill sync 测试？
