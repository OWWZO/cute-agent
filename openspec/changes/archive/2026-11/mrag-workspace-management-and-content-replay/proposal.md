## Why

现有 MRAG 工作台已经具备基础的建库、文件入库、列表查看和检索调试能力，但对于日常使用仍缺少两个关键闭环：其一，工作台没有补齐围绕知识库与文件的增删查管理闭环；其二，用户只能访问原始文件链接，无法稳定查看“入库后解析出的整篇正文”，这让资料核对、问题排查和内容确认成本偏高。

## What Changes

- 在现有 MRAG Workspace 基础上补齐“新增 / 查询 / 删除”管理闭环，覆盖知识库与文件两个层级。
- 为知识库提供删除入口与删除后的前端状态收敛能力，保证工作台能够完整管理目标知识库。
- 为文件列表提供更明确的查询与访问闭环，保留已有原始文件预览/下载能力，并补充整篇正文查看入口。
- 在 `reactor-tool` 中增加面向工作台的正文回显接口，支持按 `file_id` 查询已完成入库文件的整篇解析正文。
- 复用现有 MRAG 文档解析链路与既有存储抽象，为“整篇正文回显”提供稳定持久化来源，而不是依赖临时工作目录。

## Capabilities

### New Capabilities
- `mrag-workspace-management`: 提供 MRAG 工作台中的知识库与文件新增、查询、删除管理闭环。
- `mrag-workspace-content-replay`: 提供 MRAG 文件原始资料访问与入库后整篇正文回显能力。

### Modified Capabilities
- 无

## Impact

- 影响前端 `ui/src/pages/WorkspaceMRag/**` 与 `ui/src/services/mragWorkspace.ts`：新增知识库删除、正文查看与相关状态管理。
- 影响 `reactor-tool/reactor_tool/tool/mrag/api/routes/document.py`：补充知识库删除消费链路的工作台契约，并新增正文查询接口。
- 影响 `reactor-tool/reactor_tool/tool/mrag/document/**` 与 `reactor-tool/reactor_tool/tool/mrag/storage/**`：为整篇正文回显补齐稳定持久化与查询能力。
- 不修改 Java 主链路、不改 `multimodalagent_tool` 运行时行为、不新增数据库类型或 Java 代理层。
