# 子会话产物按主会话作用域统一修复计划

> 2026-12-22 代码已完成，归档。P3 旧数据迁移经王确认不做，旧数据不要了。

日期：2026-11-27  
范围：`D:\Java Code\ai-agent\Cute-agent`  
状态：P0-P2 已实施；P3 待执行  
关联现象：Markdown 文档打不开、前端提示“Markdown 不可读取 / 引用资源不存在或已失效”，后端预览 URL 返回 404。

## 背景

最近一轮 DFly2 调研会话树里，多个 Markdown 文件无法打开：

```text
GET /v1/file_tool/preview/sub_06902b34c517418c/DFly2-research/03-media.md 404
GET /v1/file_tool/preview/sub_233d29647aec4c80/DFly2-research/01-official.md 404
GET /v1/file_tool/preview/session-1795705914653-9804/DFly2_research/素材包_草稿.md 404
```

同一个 `02-tech.md` 在不同会话 ID 下有不同结果：

```text
GET /v1/file_tool/preview/sub_954961f7f5f94287/DFly2-research/02-tech.md 200
GET /v1/file_tool/preview/session-1795705914653-9804/DFly2-research/02-tech.md 404
```

检查本地文件服务和 `cute-tool/autobots.db` 后确认：

- 文件实体写到父会话工作区：`cute-tool/skilloutput/session-1795705914653-9804/...`
- 文件元数据却登记在子会话 ID 下：`sub_233d29647aec4c80`、`sub_06902b34c517418c` 等。
- `01-official.md`、`03-media.md`、raw 文件等在数据库里还有记录，但磁盘文件已经不存在。
- `02-tech.md` 的磁盘文件仍在，因此按对应子会话 ID 仍能打开。

这不是 Markdown 渲染器问题。前端只是在 `fetch` 收到 404 后显示统一错误文案。

## 目标

把“文件产物作用域”统一到最终主会话，也就是根会话：

```text
fileScopeId = rootSessionId || sessionId || requestId
```

子会话仍然保留自己的会话身份、run、账本和日志；但共享工作区里的文件产物统一使用根会话 ID 进行：

- 文件登记；
- 预览 URL；
- 下载 URL；
- E2B 会话目录；
- workspace sync manifest。

修完后，子会话生成的文件应该以如下形式出现：

```text
/v1/file_tool/preview/session-1795705914653-9804/DFly2-research/01-official.md
```

而不是：

```text
/v1/file_tool/preview/sub_233d29647aec4c80/DFly2-research/01-official.md
```

## 非目标

- 不把前端 `sub_*` URL 简单字符串替换成主会话 URL。只改 URL 会因为 `file_id = md5(requestId + fileName)` 不匹配而继续 404。
- 不恢复“子会话独立工作区”旧行为。父子共享工作区是当前设计，会话树点进子会话也需要看到父工作区文件。
- 不整提交回滚 `65fa741e`。该提交还包含 E2B context、并发与 skill 同步修复，全量回滚风险过高。
- 本计划不能自动恢复已经被同步删除的旧文件实体。

## 当前流程模拟

假设：

```text
主会话：session-1795705914653-9804
子会话：sub_233d29647aec4c80
文件：DFly2-research/01-official.md
```

### 1. 子会话继承父工作区

子 Agent 派发时，`SubAgentContextFactory` 继承父 `workspaceRoot`；从会话树进入子会话时，`WorkspaceService.resolveSessionWorkspaceRoot` 按 `parent_session_id/root_session_id` 上溯到根。

相关代码：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentContextFactory.java:131`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceService.java:80`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory.java:565`

因此子会话实际写文件的位置是：

```text
cute-tool/skilloutput/session-1795705914653-9804/DFly2-research/01-official.md
```

### 2. 文件登记却使用子会话 ID

工具请求 Java 侧把 `context.getSessionId()` 作为文件服务 `requestId` 传给 Python：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/shell/BashTool.java:125`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/CodeExecutionTool.java:109`

Python 侧再用这个 `requestId` 登记产物、生成预览 URL：

- `cute-tool/cute_tool/tool/bash_sandbox.py:191`
- `cute-tool/cute_tool/db/file_table_op.py:298`

于是产生：

```text
requestId = sub_233d29647aec4c80
file_id   = md5(sub_233d29647aec4c80 + DFly2-research/01-official.md)
URL       = /preview/sub_233d29647aec4c80/DFly2-research/01-official.md
```

但 `file_path` 指向父会话目录。

### 3. E2B 同步作用域不一致

Python 同时把 `sessionId/requestId` 用作 E2B 远端目录：

```text
sessions/sub_233d29647aec4c80/
```

相关代码：

- `cute-tool/cute_tool/tool/e2b_session_sync.py:155`
- `cute-tool/cute_tool/tool/bash_sandbox.py:107`
- `cute-tool/cute_tool/tool/e2b_sandbox_backend.py:78`

最近 `65fa741e` 增加了“会话最后一个调用结束时再做一次删除同步”的收尾逻辑：

- `cute-tool/cute_tool/tool/user_sandbox_manager.py:405`
- `cute-tool/cute_tool/tool/bash_sandbox.py:654`
- `cute-tool/cute_tool/tool/e2b_sandbox_backend.py:312`

于是子会话 ID 对应的远端目录和父会话本地工作区被当成同一个同步作用域比较，导致父工作区里的文件被误判为过期并删除。

最终表现：

```text
数据库有元数据
磁盘没有实体
预览请求 404
前端显示 Markdown 不可读取
```

## 改后流程模拟

仍然使用上面的例子。

### 1. 子会话保留身份

```text
sessionId     = sub_233d29647aec4c80
requestId     = sub:233d29647aec4c80:xxx
rootSessionId = session-1795705914653-9804
fileScopeId   = session-1795705914653-9804
```

账本、时间线、日志仍能区分父子。

### 2. 子会话写文件到父工作区

```text
workspaceRoot = .../cute-tool/skilloutput/session-1795705914653-9804
```

这一步不变。

### 3. 文件服务登记按主会话

Java 传给 Python：

```text
requestId   = session-1795705914653-9804
sessionId   = session-1795705914653-9804
workspaceRoot = .../skilloutput/session-1795705914653-9804
```

Python 登记：

```text
file_id = md5(session-1795705914653-9804 + DFly2-research/01-official.md)
URL     = /preview/session-1795705914653-9804/DFly2-research/01-official.md
```

### 4. E2B 同步按主会话

远端目录统一为：

```text
sessions/session-1795705914653-9804/
```

本地目录是：

```text
skilloutput/session-1795705914653-9804/
```

同 scope 对比，不再由子会话删除父工作区文件。

### 5. 前端打开文档

前端拿到主会话前缀 URL，文件服务按同一 `fileScopeId` 查到元数据，`file_path` 存在，返回 200。

## 实施方案

### P0：止血，先避免继续误删

优先级：最高。  
目标：在完整修复前，阻止子会话收尾删除父工作区文件。

两种可选方式：

1. 临时运行配置：

```text
E2B_WORKSPACE_DELETE_SYNC_ENABLED=false
```

重启 `cute-tool` 后生效。

2. 代码保护：

在 `_settle_workspace_sync` 与 `SessionWorkspaceMirror` 删除同步前判断当前 `sid` 是否等于工作区 scope。若不等，则跳过删除传播，只做上传/下载。

验收：

- 子会话继续运行；
- 父工作区已有文件不再进入 `deleted_local`；
- 服务器日志不再出现共享目录文件被 settle 删除的记录。

### P1：Java 侧统一 `fileScopeId`

#### 1. 增加统一解析入口

在 `AgentContext` 增加方法：

```java
public String fileScopeId() {
    return StringUtils.defaultIfBlank(
            rootSessionId,
            StringUtils.defaultIfBlank(sessionId, requestId));
}
```

相关文件：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/AgentContext.java:315`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentContextFactory.java:206`

若从会话树进入子会话时 `rootSessionId` 可能为空，需要在上下文装配阶段从 `DialogueSession.rootSessionId/parentSessionId` 补齐，保证 `fileScopeId` 稳定等于根会话。

#### 2. 替换所有产物登记的 ID

把这些位置中的 `sessionId/requestId` 改为 `fileScopeId()`：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/shell/BashTool.java:125`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/CodeExecutionTool.java:109`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceFileRegistration.java:99`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceFileRegistration.java:153`

`CuteToolFileArtifactAdapter` 内部继续按传入的 `FileRequest.requestId` 上传，不需要单独改协议；但所有调用方必须传 `fileScopeId()`：

- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/adapter/port/CuteToolFileArtifactAdapter.java:151`

同时把这些工具事件里的 `requestId/sessionId` 与产物 URL 作用域对齐，避免前端用事件元数据重新拼出 `sub_*` URL：

- `BashTool.java:265`
- `CodeExecutionTool.java:166`
- `WorkspaceFileRegistration.java:153`

注意：账本 run 的 `requestId` 不改成根会话；子会话 run 仍需保持独立。这里只改“文件产物作用域”。

验收：

- 子会话调用 `bash`、`code_execution`、`workspace_write` 产生的 `previewUrl/domainUrl` 前缀是根会话 ID；
- 主会话行为不变；
- 子会话 run 和日志仍然使用子会话 ID。

### P2：Python 侧明确 scope 语义

目标：避免以后再次把子会话 ID 用于共享工作区的同步 scope。

相关文件：

- `cute-tool/cute_tool/tool/bash_sandbox.py:107`
- `cute-tool/cute_tool/tool/bash_sandbox.py:191`
- `cute-tool/cute_tool/tool/e2b_sandbox_backend.py:78`
- `cute-tool/cute_tool/tool/e2b_session_sync.py:785`

改动原则：

- `requestId`、`sessionId`、`workspaceRoot` 在共享工作区场景下必须由 Java 统一传入 `fileScopeId`；
- E2B `session_remote_root(...)` 使用同一 scope；
- `.cute/e2b-sync.json` 记录 `workspaceScopeId`；
- reconcile/apply 时发现当前 scope 与 manifest scope 不一致，跳过删除同步并记录 warning。

验收：

- 同一个父工作区只对应一个 E2B 远端目录；
- 两个子会话先后操作同一工作区，不会把对方文件判为删除；
- manifest scope 不匹配时只 warning，不删除文件。

### P3：旧数据迁移

只处理物理文件仍存在的元数据；文件已不存在的记录不伪造 URL。

建议写一个一次性脚本：

1. 备份 `cute-tool/autobots.db`。
2. 扫描 `fileinfo` 中 `request_id LIKE 'sub_%'` 且 `file_path` 位于 `skilloutput/<root-session>/...` 的记录。
3. 从 `file_path` 提取 root session。
4. 计算新的 `file_id = md5(rootSession + filename)`。
5. 若物理文件存在：
   - 插入或更新 root-scope 元数据；
   - 保留旧 `sub_*` 记录，避免历史链接立即失效；
   - 记录迁移结果。
6. 若物理文件不存在：
   - 标记为 `missing`，不生成 root-scope 记录。

验收：

- `02-tech.md` 这类仍存在的文件可通过主会话 URL 打开；
- 旧 `sub_*` URL 不因迁移立即失效；
- `01-official.md`、`03-media.md` 等已丢失文件被明确标记为需要恢复/重新生成。

## 测试计划

### Java 单测

- 子 Agent context 的 `fileScopeId()` 等于父根会话。
- `BashTool` 构造请求时 `requestId/sessionId` 为 `fileScopeId`。
- `CodeExecutionTool` 构造请求时 `requestId/sessionId` 为 `fileScopeId`。
- `WorkspaceFileRegistration` 登记产物时 `requestId` 为 `fileScopeId`。
- 主会话的 `fileScopeId()` 仍等于自身 session/request，不改变旧行为。

### Python 单测

- `bash_sandbox` 收到 root-scope `requestId/sessionId` 时，产物上传 URL 前缀为 root session。
- `SessionWorkspaceMirror` 对 scope 不一致的 manifest 不执行删除。
- 同一父工作区被两个子 scope 先后使用时，文件不进入 `deleted_local`。
- 原预览接口已有行为不变：相对路径、basename、legacy file_id 回退仍通过。

### 端到端验证

用一轮真实子 Agent 调研验证：

- 子会话生成 Markdown；
- 前端文件卡展示主会话前缀 URL；
- 直接 GET preview URL 返回 200；
- 刷新页面后文件仍可打开；
- 服务器日志中无共享文件被 `deleted_local` 的记录。

## 回滚策略

- P0 可通过恢复 `E2B_WORKSPACE_DELETE_SYNC_ENABLED` 与代码保护快速回滚。
- P1/P2 按提交逐步回滚；不要整提交回滚 `65fa741e`。
- P3 迁移脚本必须带 dry-run 与备份；回滚时使用备份恢复 `fileinfo` 表。

## 当前结论

短期先做 P0 止血，防止继续删文件。  
根治按 P1 → P2 → P3 推进：先让 Java 产物登记使用主会话作用域，再让 Python/E2B 同步使用同一作用域，最后迁移仍然有效的旧文件元数据。

已经丢失的本地文件实体无法靠 URL 修改恢复，只能从 E2B/历史恢复或重新生成。
