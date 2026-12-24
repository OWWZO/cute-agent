## ADDED Requirements

### Requirement: Users SHALL access original source materials from MRAG workspace records
系统 MUST 为 MRAG Workspace 中的文件记录提供原始资料访问入口，使用户能够确认最初上传或引入的资料来源。

#### Scenario: Uploaded document exposes original preview or download access
- **WHEN** 文件记录来源于本地上传文件
- **THEN** 系统 MUST 提供访问原始文件的入口
- **THEN** 如果该文件支持在线预览，系统 MUST 提供预览能力
- **THEN** 系统 MUST 提供下载原始文件的能力

#### Scenario: Web source exposes original link access
- **WHEN** 文件记录来源于网页链接入库
- **THEN** 系统 MUST 提供打开原始网页来源的入口

### Requirement: Users SHALL view the canonical full-text content produced by MRAG ingestion
系统 MUST 支持用户基于文件记录查看入库完成后生成的整篇解析正文，以便核对 MRAG 实际解析与入库的内容。

#### Scenario: User opens the full content view for a completed file
- **WHEN** 用户在已入库成功的文件记录上触发“查看正文”
- **THEN** 系统 MUST 返回该文件对应的整篇解析正文
- **THEN** 工作台 MUST 以整篇视图展示该正文内容

#### Scenario: Full content view is bound to the selected file record
- **WHEN** 用户查看某个文件的正文
- **THEN** 系统 MUST 保证返回内容与该文件记录一一对应
- **THEN** 系统 MUST 不得混入其他文件的正文内容

### Requirement: Canonical full-text replay SHALL be backed by stable persisted content
系统 MUST 以稳定持久化的正文数据作为回显来源，而不是依赖临时工作目录中的中间文件。

#### Scenario: Full content remains available after ingestion has completed
- **WHEN** 文件已经完成入库，且后续用户再次进入工作台查看正文
- **THEN** 系统 MUST 仍然能够返回该文件的整篇解析正文
- **THEN** 系统 MUST 不要求临时解析目录仍然存在作为前提条件

#### Scenario: Full content query does not read runtime temp files as its contract
- **WHEN** 工作台请求文件正文回显
- **THEN** 系统 MUST 通过稳定存储或等价持久化记录提供内容
- **THEN** 系统 MUST 不将临时 `work_dir` 文件路径暴露为外部查询契约

### Requirement: Workspace SHALL clearly communicate unavailable full-text states
系统 MUST 区分“原始资料可访问”与“正文回显可用性”，并在正文尚未生成或生成失败时给出明确反馈。

#### Scenario: Full content is not yet ready while ingestion is still running
- **WHEN** 用户尝试查看仍处于处理中状态文件的正文
- **THEN** 系统 MUST 明确告知正文尚未生成完成
- **THEN** 工作台 MUST 不得把空内容误展示为有效正文

#### Scenario: Full content is unavailable because ingestion failed
- **WHEN** 用户尝试查看入库失败文件的正文
- **THEN** 系统 MUST 明确告知该文件没有可回显的正文结果
- **THEN** 工作台 MUST 保留原始资料访问能力，前提是原始资料本身仍可访问
