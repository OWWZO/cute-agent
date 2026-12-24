## ADDED Requirements

### Requirement: Users SHALL manage MRAG knowledge bases through create, list, select, and delete operations
系统 MUST 在 MRAG Workspace 中提供知识库的新增、查询、选择和删除能力，确保用户可以围绕工作目标完成知识库级管理闭环。

#### Scenario: Workspace lists available knowledge bases
- **WHEN** 用户打开 MRAG Workspace
- **THEN** 系统 MUST 展示当前可用的知识库列表
- **THEN** 系统 MUST 允许用户选择其中一个知识库作为当前工作对象

#### Scenario: User creates a new knowledge base
- **WHEN** 用户提交新的知识库名称及可选描述
- **THEN** 系统 MUST 创建该知识库
- **THEN** 新知识库 MUST 出现在知识库列表中
- **THEN** 系统 MUST 允许用户立即将该知识库作为当前工作对象

#### Scenario: User deletes an existing knowledge base
- **WHEN** 用户在工作台中确认删除某个知识库
- **THEN** 系统 MUST 删除该知识库及其关联文件管理视图所依赖的数据引用
- **THEN** 被删除的知识库 MUST 从列表中移除

#### Scenario: Workspace recovers selected state after knowledge base deletion
- **WHEN** 当前选中的知识库被删除
- **THEN** 系统 MUST 清理失效的当前选中状态
- **THEN** 系统 MUST 重新选择一个仍然可用的知识库，或在无可用知识库时进入空态

### Requirement: Users SHALL manage MRAG files through add, list, inspect, and delete operations
系统 MUST 在当前知识库范围内提供文件新增、列表查询、状态查看与删除能力，确保用户可以围绕文件完成增删查闭环。

#### Scenario: Workspace lists files for the selected knowledge base
- **WHEN** 用户选择一个知识库
- **THEN** 系统 MUST 查询并展示该知识库下的文件列表
- **THEN** 每个文件项 MUST 展示文件标题、来源类型和当前处理状态

#### Scenario: User adds local files into the selected knowledge base
- **WHEN** 用户为当前知识库选择一个或多个本地文件并提交入库
- **THEN** 系统 MUST 发起文件上传与入库任务
- **THEN** 文件列表 MUST 出现对应文件记录

#### Scenario: User adds a web source into the selected knowledge base
- **WHEN** 用户输入网页链接并提交到当前知识库
- **THEN** 系统 MUST 发起该网页来源的入库任务
- **THEN** 文件列表 MUST 出现对应来源记录

#### Scenario: Workspace refreshes in-progress file states
- **WHEN** 当前知识库存在处理中状态的文件
- **THEN** 系统 MUST 刷新该知识库的文件列表状态
- **THEN** 文件状态 MUST 最终收敛到成功、失败或其他终态

#### Scenario: User deletes a file from the selected knowledge base
- **WHEN** 用户在文件列表中确认删除某个文件
- **THEN** 系统 MUST 删除该文件记录及关联的知识库内容引用
- **THEN** 文件列表 MUST 反映该文件已经被移除

### Requirement: Workspace SHALL preserve clear source semantics for file and URL records
系统 MUST 为工作台中的本地文件来源与网页来源提供稳定、可区分的来源语义，避免前端依赖隐式推断来判断访问方式。

#### Scenario: Uploaded file is represented as a file source
- **WHEN** 用户通过本地上传方式新增资料
- **THEN** 系统 MUST 将该记录标记为文件来源
- **THEN** 工作台 MUST 以文件来源语义展示访问入口

#### Scenario: Web ingestion is represented as a URL source
- **WHEN** 用户通过网页链接方式新增资料
- **THEN** 系统 MUST 将该记录标记为网页来源
- **THEN** 工作台 MUST 以网页来源语义展示访问入口
