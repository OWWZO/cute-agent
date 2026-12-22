# 工作区产物路径保留与子会话工作区复用修复计划

> 2026-12-22 王确认免验收，直接归档。

Status: Implemented

## 1. 背景

同一个 `test-page` 交付物在跨轮继续执行后出现两类现象：

- `test-page/index.html` 等文件在下一轮“找不到”；
- `screens/desktop.png` 等文件重新出现，但目录层级丢失，路径退化为 `desktop.png`。

实际磁盘状态表明，旧文件没有消失：

- `cute-tool/skilloutput/session-1794577759640-2006/test-page/` 下仍有完整目录；
- `cute-tool/skilloutput/sub_e34159653e7442a7/` 下出现了同哈希的浅层副本；
- 文件大小和 SHA-256 能对上，说明旧文件是被复制成了 basename 形式，而不是重新生成。

因此本计划修复两个确定性问题：

1. 父会话派生的子 Agent 与用户直接续聊子会话时，工作区根不一致；
2. 产物从工具结果、文件服务到下一轮 workspace 回填的过程中，`relativePath` 没有被保留。

## 2. 成功标准

满足以下条件才算修复完成：

1. 父会话派发子 Agent 后，用户直接进入同一个子会话续聊，两轮使用同一个绝对 workspace root。
2. `test-page/screens/desktop.png` 跨轮后仍然是 `test-page/screens/desktop.png`。
3. `index.html` 与 `cover/index.html` 可以同时存在，不静默覆盖，也不被改名为 `index-1.html` 后继续被旧引用使用。
4. `workspace_write`、`workspace_edit`、`code_execution`、`bash` 产生的产物都携带可用的相对路径。
5. 旧客户端不传 `relativePath` 时仍能工作，但必须使用兼容回退并记录 warning。
6. 新增回归测试先复现问题，再通过修复。

## 3. 根因

### 3.1 子会话直接续聊时切换工作区根

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/support/PrepareAgentContextAssembly.java:114`
目前按 `sessionId` 直接解析工作区，最终调用
`WorkspaceService.resolveAndEnsureRoot(sessionId)`，没有走父子会话血缘上溯。

`WorkspaceService.java:80` 已经提供
`resolveSessionWorkspaceRoot()`，但它只在 workspace root 为空时由
`AgentToolCollectionFactory.java:560` 调用；而上面的装配阶段已经把 root 填好了，因此不会触发。

结果：

- 父会话派发的子 Agent 使用父工作区；
- 用户直接打开子会话续聊时使用子会话自己的新工作区；
- 两个工作区看起来就像“同一个沙箱被重建了”。

### 3.2 跨轮文件模型没有 relativePath

`AgentExecutionFile.java:20` 只有 `fileName`、`originFileName` 等字段，没有 `relativePath`。
`GptQueryRequestVO.FileReferenceVO` 同样没有该字段，导致前端即使知道完整路径，也无法传给后端。

前端 `ui/src/utils/taskArtifacts.ts:248` 会把 `name` 归一化成 basename；
`ui/src/utils/agentRequest.ts:52` 再把 basename 作为 `fileName` 发送。

### 3.3 workspace 回填强制 basename

`WorkspaceSessionFileMaterializer.java:116` 优先使用 `fileName`，随后在 `:120` 调用
`Path.getFileName()`，目录信息被直接丢弃。

即使 `originFileName` 里仍有 `test-page/screens/desktop.png`，也会因为 `fileName` 优先而失效；
如果 `fileName` 为空，回退到 `originFileName` 后同样会再次 basename。

`usedNames` 只记录当前一次 materialize 调用中的名字，不包含 workspace 中已有文件，
因此同名文件还有跨轮覆盖风险。

### 3.4 上传和工具结果再次丢路径

- `CuteToolFileArtifactAdapter.java:311-315` 在 upload 模式下把上传名压成 basename；
- `cute-tool/cute_tool/util/file_util.py:130` 使用 `os.path.basename(file_path)`；
- `cute-tool/cute_tool/db/file_table_op.py:221-238` 按 `file_id` 覆盖更新，而旧 `file_id` 只由 requestId 和 basename 组成；
- `CodeExecutionTool.java:127-133` 只读取 `fileInfo.fileName`，没有登记路径；
- `BashTool.java:181-210` 同样只使用 `fileName`。

### 3.5 E2B 下载层不是根因

`cute-tool/cute_tool/tool/e2b_session_sync.py:455-465` 使用：

```python
local_path = (workspace_root / rel).resolve()
local_path.parent.mkdir(parents=True, exist_ok=True)
```

`cute-tool/cute_tool/tool/python_sandbox_runner.py:106-109` 也已经返回
`relative_path`。因此不需要重写 E2B 同步逻辑，修复点应在业务契约和回填边界。

## 4. 设计决策

### 4.1 工作区根优先级

统一为：

```text
显式 request.workspaceRoot（仅 eval/测试等受控入口）
  > resolveSessionWorkspaceRoot(sessionId)（父子血缘）
  > 当前 session 自己的目录
```

`subagent-isolated-session` 只控制 SSE 投影流，不参与 workspace root 选择。

### 4.2 relativePath 是文件身份

- `relativePath` 使用 POSIX 分隔符；
- 去掉开头的 `./` 和 `/`；
- 拒绝空路径、`.`、`..`、NUL、Windows 盘符和 UNC 路径；
- `fileName` 只用于展示和下载文件名，不再作为 workspace 内的唯一身份；
- materializer 必须以 `relativePath` 为落盘路径。

### 4.3 冲突策略

- 同一批次出现重复 `relativePath`：视为契约错误，保留第一个并记录 warning，不自动改名为 `-1`；
- 跨轮出现同一 `relativePath`：视为同一逻辑文件的新版本，允许覆盖；
- 不同源文件映射到同一路径且内容不同：记录 warning，并在工具结果中体现冲突，不静默吞掉；
- 不通过自动改名解决冲突，因为改名会立即破坏 HTML/CSS/JS 中的相对引用。

### 4.4 物理存储与逻辑路径解耦

文件服务可以继续用扁平物理存储保存内容，但元数据中的 `filename` 必须是逻辑相对路径。
下载和预览仍通过 `file_id` 定位真实文件，不能用物理 basename 反推 workspace 路径。

### 4.5 兼容旧数据

兼容解析顺序：

```text
relativePath
  > originFileName（仅当包含目录）
  > fileName
```

只有最终回退到 basename 时才记录 warning；不要求迁移历史 artifact 行。

## 5. 实施步骤

### Step 0：先写失败测试

修改范围：

- `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceSessionFileMaterializerTest.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/execute/PrepareAgentContextAssemblyTest.java`
- `cute-tool/tests/test_direct_code_execution.py`
- `cute-tool/tests/test_file_manage_api.py`
- `ui/src/utils/agentRequest.test.ts`

至少增加以下用例：

1. `test-page/screens/desktop.png` 两轮后仍保持完整相对路径；
2. `index.html` 与 `cover/index.html` 同时存在；
3. 父会话派生子会话后，直接续聊子会话仍使用父 workspace root；
4. Python `produced_files` 的 `relative_path` 能进入上传结果和下一轮 materialize；
5. 前端请求体包含 `relativePath`。

验证：新增测试在未改代码时失败，且失败原因与上述根因一致。

### Step 1：统一 workspace root 解析

修改：

- `PrepareAgentContextAssembly.java`：未显式指定 `workspaceRoot` 时调用
  `workspaceService.resolveSessionWorkspaceRoot(sessionId)`；
- `WorkspaceService.java`：确保主会话上溯返回自身，子会话上溯返回父根；
- `AgentToolCollectionFactory.java`：保留“已有 root 不重复解析”的逻辑，但不得绕过血缘。

验证：

- 模式 1（父派发）与模式 2（用户直聊子会话）使用相同绝对根；
- `subagent-isolated-session=true/false` 不改变 workspace root；
- 现有 `WorkspaceRootLineageTest` 继续通过，并新增装配层测试。

### Step 2：补齐 relativePath 契约

修改：

- `GptQueryRequestVO.FileReferenceVO` 增加 `relativePath`；
- `AgentExecutionFile` 增加 `relativePath`；
- `GptQueryRequestMapper` 映射该字段；
- `ui/src/utils/agentRequest.ts` 的 `AgentSessionFile` 增加并透传 `relativePath`；
- 确认 `taskArtifacts.ts` 的 `relativePath` 不再被 `name` 覆盖。

验证：

- 前端请求测试断言 `relativePath` 原样到达后端；
- Java mapper 测试断言不会退化成 `fileName`。

### Step 3：materializer 保留目录

修改：

- `WorkspaceSessionFileMaterializer.resolveSafeFileName()` 改为返回安全的相对路径；
- 使用 workspace containment 校验后再 `Files.createDirectories(parent)`；
- 写入目标必须等于 `workspaceRoot.resolve(relativePath)`，不能只取 basename；
- 不要复用会命中 `skills/` 虚拟路径的通用 resolver；会话附件只能落在当前 workspace root；
- 保留现有二进制写入逻辑，不改变 xlsx/pdf/png 的字节内容。

验证：

- 嵌套路径落盘成功；
- `../secret.txt`、绝对路径、盘符路径被拒绝；
- 同名但不同目录的文件不会互相覆盖；
- 同一相对路径的新版本可以更新。

### Step 4：让上传和工具结果携带路径

修改：

- `CuteToolFileArtifactAdapter.uploadLocalFile()` 增加 `relativePath` multipart 字段；
- 沿用 `FileRequest.fileName` 作为逻辑相对路径，不新增重复字段；
- `sanitizeUploadFileName()` 只负责传输文件名，不再决定逻辑身份；
- `WorkspaceFileRegistration` 保持传入完整相对路径，展示名仍用 basename；
- `cute-tool/cute_tool/api/file_manage.py` 的 `upload_file_data()` 接收可选 `relativePath`；
- `FileInfoOp.add_by_file()` 使用安全相对路径作为 `filename` 和 `file_id` 的输入；
- `direct_code_execution.py` 上传时传入 produced file 的 `relative_path`；
- `CodeExecutionTool`、`BashTool` 读取并登记 `relativePath`，不再只登记 `fileName`。

验证：

- 同一次请求中 `a/index.html` 与 `b/index.html` 生成两个不同 `file_id`；
- 上传后重新查询仍能得到原始相对路径；
- 代码执行和 bash 的 artifact metadata 包含 `relativePath`。

### Step 5：可观测性和失败提示

修改：

- materializer 遇到路径回退、重复路径、拒绝写入时记录结构化 warning；
- 文件服务拒绝非法相对路径时返回明确错误；
- 工具结果保留 `relativePath` 和冲突信息，不把失败伪装成空文件列表；
- 不记录真实 signed URL、Cookie 或宿主绝对路径。

验证：

- 构造一个非法路径和一个同名冲突，日志和工具结果都能看出原因；
- 正常请求不增加用户可见噪音。

## 6. 测试矩阵

| 场景 | 预期 |
|---|---|
| 主会话连续两轮写 `test-page/screens/desktop.png` | 两轮路径完全一致 |
| 父会话派发子 Agent 后直接续聊子会话 | 使用同一 workspace root |
| `index.html` + `cover/index.html` | 两个文件都保留，互不覆盖 |
| 旧客户端只传 `fileName` | 兼容运行，并记录 warning |
| 旧 artifact 只有 `originFileName` | 从 `originFileName` 恢复相对目录 |
| 非法 `../` 或绝对路径 | 拒绝写入，不产生文件 |
| E2B 下载嵌套文件 | 保持现有相对路径行为 |
| 静态检查、浏览器检查 | 在原始路径上通过，不依赖重建后的副本 |

建议执行：

```powershell
mvn -pl Cute-agent-app -am -DskipTests=false -Dsurefire.failIfNoSpecifiedTests=false `
  -Dtest=WorkspaceSessionFileMaterializerTest,WorkspaceRootLineageTest,WorkspaceWriteSyncTest test

cd cute-tool
.\.venv\Scripts\python.exe -m pytest -q `
  tests/test_direct_code_execution.py tests/test_file_manage_api.py tests/test_e2b_session_sync_security.py

cd ..\ui
pnpm test -- src/utils/agentRequest.test.ts
```

## 7. 风险与回滚

| 风险 | 处理 |
|---|---|
| 存量子会话原本使用自己的目录 | 先加装配层回归测试，确认血缘根符合预期；不做目录迁移 |
| 旧前端不传 `relativePath` | 保留 `originFileName`/`fileName` 回退，并记录 warning |
| 文件服务旧 `file_id` 与新逻辑不一致 | 新逻辑只用于新上传；旧记录按原 `file_id` 查询，不做批量回填 |
| 同名文件跨轮更新 | 视为同一逻辑文件的新版本；只对同批次重复路径告警 |
| 修复范围蔓延到 E2B | 明确不改 `download_changed_files()`；只修业务契约和回填 |

回滚顺序：

1. 先回滚 materializer/上传契约；
2. 再回滚 workspace root 解析；
3. 保留新增测试作为后续复现资产。

## 8. 非目标

- 不重写 E2B 沙箱同步机制；
- 不改变 `input/`、`output/`、`__last_source__.py` 的运行时语义；
- 不实现通用文件版本管理系统；
- 不迁移或删除现有 `skilloutput` 目录；
- 不改变前端文件预览布局。

## 9. 完成定义

- [x] 失败测试已提交并证明修复前会失败；
- [x] 父/子会话 workspace root 回归测试通过；
- [x] 嵌套路径 materialize 回归测试通过；
- [x] 同名文件不再静默覆盖；
- [x] `workspace_write`、`workspace_edit`、`code_execution`、`bash` 产物均携带相对路径；
- [x] 旧客户端兼容路径有 warning；
- [ ] 实际 `test-page` 场景跨轮复测仍待启动完整服务后执行；当前已用自动化回归覆盖同一路径与同名目录冲突。
