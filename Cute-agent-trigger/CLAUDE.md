[根目录](../CLAUDE.md) > **ai-agent-station-study-trigger**

# ai-agent-station-study-trigger 模块

## 模块职责

触发器层，负责接收外部请求（HTTP 接口）、定时任务调度、消息监听。是系统对外的入口层。

当前收敛边界下，Trigger 入口优先依赖 `ai-agent-station-study-case` 暴露的应用服务；像 `SseEmitter` 这样的协议对象只允许停留在 trigger 适配器中，不再直接穿透到应用编排接口之外。
`AiAgentController`、`DataAgentController` 和 RAG 管理入口都必须通过 `case` seam 进入主链路，不允许重新依赖已删除的 GPT query / dataagent bridge。

---

## 入口与启动

本模块为触发器模块，无独立启动类，由 app 模块启动时扫描加载。

---

## 对外接口

### HTTP 接口

#### Agent 核心接口
| 接口 | 方法 | 说明 |
|-----|------|------|
| `POST /web/api/v1/gpt/queryAgentStreamIncr` | `AiAgentController.queryAgentStreamIncr` | 主对话提交；经 `AgentIngressApplicationService` 统一入站 |
| `POST /armory_agent` | `AiAgentController.armoryAgent` | 装配 Agent |
| `POST /armory_api` | `AiAgentController.armoryApi` | 装配 API |
| `GET /query_available_agents` | `AiAgentController.queryAvailableAgents` | 查询可用 Agent |
| `GET /web/health` | `AiAgentController.health` | 健康检查 |

#### 会话管理接口
| 接口 | 方法 | 说明 |
|-----|------|------|
| `GET /api/agent/conversation/list` | `AgentConversationController.list` | 会话列表 |
| `GET /api/agent/conversation/detail` | `AgentConversationController.detail` | 会话详情 |
| `POST /api/agent/conversation/create` | `AgentConversationController.create` | 创建会话 |
| `PUT /api/agent/conversation/rename` | `AgentConversationController.rename` | 重命名会话 |
| `DELETE /api/agent/conversation/{sessionId}` | `AgentConversationController.delete` | 删除会话 |
| `PUT /api/agent/conversation/pin` | `AgentConversationController.pin` | 置顶/取消置顶 |
| `POST /api/agent/conversation/migrate` | `AgentConversationController.migrate` | 迁移匿名会话 |

#### 消息接口
| 接口 | 方法 | 说明 |
|-----|------|------|
| `POST /api/agent/message/send-stream` | `AgentMessageController.sendStream` | 发送消息（SSE 流式） |
| `POST /api/agent/message/stop` | `AgentMessageController.stop` | 强制停止 |
| `POST /api/agent/session/{sessionId}/query` | `AgentSessionQueryController.query` | 已有会话/子会话新 run；新客户端带 `requestId` 与 ingress 协议头 |
| `POST /api/agent/run/inject` | `AgentRunController.inject` | 用户中途指导；经统一入站路由写入 Session Inbox |

#### Admin 管理接口
| 接口 | 说明 |
|-----|------|
| `AdminUserAdminController` | 管理员用户管理 |
| `AiClientAdminController` | AI 客户端管理 |
| `AiClientApiAdminController` | API 配置管理 |
| `AiClientAdvisorAdminController` | Advisor 管理 |
| `AiClientModelAdminController` | 模型管理 |
| `AiClientRagOrderAdminController` | RAG 订单管理 |
| `AiClientSystemPromptAdminController` | 系统提示词管理 |
| `AiClientToolMcpAdminController` | MCP 工具管理 |
| `AiAgentDrawAdminController` | 绘图配置管理 |
| `AiAgentDataStatisticsAdminController` | 数据统计 |

#### IM 渠道接口（`http/channel/`）
| 接口 | 方法 | 说明 |
|-----|------|------|
| `GET /api/channel/binding/mine` | `ChannelBindingController.mine` | 当前用户的绑定 + 全局绑定数 + 上限 |
| `POST /api/channel/binding/qr` | `ChannelBindingController.createQr` | 创建扫码任务（同用户幂等） |
| `GET /api/channel/binding/qr/{taskId}` | `ChannelBindingController.pollQr` | 轮询扫码状态 |
| `POST /api/channel/binding/{bindingId}/retry` | `ChannelBindingController.retry` | ERROR 状态重连 |
| `DELETE /api/channel/binding/{bindingId}` | `ChannelBindingController.unbind` | 解绑并停连接 |
| `GET /api/channel/binding/{bindingId}/sessions` | `ChannelBindingController.sessions` | owner 查自己 bot 下的会话（不暴露 QQ 身份） |

`ChannelBindingController` 同时带 `@RestController` 与
`@ConditionalOnProperty(prefix = "cute.channel", name = "enabled")`——两个条件缺一不可：
`@RestController` 会被组件扫描无条件注册，只靠 `@Bean` 挡不住，开关关闭时启动会因缺依赖失败。

WS 长连接与连接生命周期**不在本模块**：`DddArchitectureGuardTest.triggerMustNotImportInfrastructure`
禁止 trigger 依赖 infrastructure，所以 `QqBotConnectionManager` 等放在
`infrastructure/channel/`（与 `browserrelay/` 同一模式）。

### 定时任务
本模块当前**没有**定时任务：`AgentTaskJob` 已删除，`xfg-wrench-starter-task-job` 依赖也已注释。
项目内没有任何调度器（`@Scheduled` / quartz / xxl-job 均无命中）。

---

## 关键依赖与配置

### 依赖
- `spring-boot-starter-web`: Web 支持
- `spring-tx`: 事务支持
- `ai-agent-station-study-api`: API 层
- `ai-agent-station-study-case`: 应用编排层
- `ai-agent-station-study-types`: 基础类型
- `ai-agent-station-study-infrastructure`: 基础设施层

---

## 数据模型 (VO)

### Agent 会话 VO
- `ConversationCreateReqVO`: 创建会话请求
- `ConversationListRespVO`: 会话列表响应
- `ConversationDetailRespVO`: 会话详情响应
- `ConversationRenameReqVO`: 重命名请求
- `MessageSendReqVO`: 发送消息请求
- `MessageRespVO`: 消息响应
- `PageRespVO`: 分页响应

---

## 测试与质量

### 测试类
- `CatalogTriggerBoundaryTest`（2 用例）: catalog 触发层边界守卫
- `SkillAdminControllerMultipartTest`（3 用例）: skill 管理端 multipart 上传

以下两个是手工执行的 `main` 脚本，**不含 JUnit 用例**，surefire 不会执行：
`SimpleParserTest`、`TestDrawConfigParser`（读本地 JSON，路径硬编码，仅本地排查用）。

**注意：根 `pom.xml` 的 surefire 默认跳过测试（`skip.tests` 缺省 `true`），
必须显式开启才会执行本模块测试：**

```bash
mvn -pl Cute-agent-trigger test -Dskip.tests=false
```

---

## 常见问题 (FAQ)

**Q: Trigger 层和 API 层的区别？**
A: Trigger 层是实际的控制器实现（Controller），API 层是接口契约定义（DTO + Interface）。

**Q: 为什么 Admin 接口都在 trigger 层？**
A: Admin 接口是面向运营后台的 HTTP 接口，属于触发器职责。

---

## 相关文件清单

### Controller
| 文件路径 | 说明 |
|---------|------|
| `src/main/java/org/wwz/ai/trigger/http/AiAgentController.java` | 核心 Agent 接口 |
| `src/main/java/org/wwz/ai/trigger/http/agent/mapper/AgentIngressHttpMapper.java` | 入站协议头、成功结果字段裁剪与共享 `inject_failed` 503 响应映射 |
| `src/main/java/org/wwz/ai/trigger/http/dataagent/DataAgentController.java` | DataAgent HTTP 入口 |
| `src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationController.java` | 会话管理接口 |
| `src/main/java/org/wwz/ai/trigger/http/agent/AgentMessageController.java` | 消息接口 |
| `src/main/java/org/wwz/ai/trigger/http/admin/AdminUserAdminController.java` | 管理员接口 |
| `src/main/java/org/wwz/ai/trigger/http/admin/AiClientAdminController.java` | 客户端管理 |
| `src/main/java/org/wwz/ai/trigger/http/admin/AiClientApiAdminController.java` | API 管理 |
| `src/main/java/org/wwz/ai/trigger/http/admin/AiClientAdvisorAdminController.java` | Advisor 管理 |
| `src/main/java/org/wwz/ai/trigger/http/admin/AiClientModelAdminController.java` | 模型管理 |
| `src/main/java/org/wwz/ai/trigger/http/admin/AiClientRagOrderAdminController.java` | RAG 订单管理 |
| `src/main/java/org/wwz/ai/trigger/http/admin/AiClientSystemPromptAdminController.java` | 系统提示词管理 |
| `src/main/java/org/wwz/ai/trigger/http/admin/AiClientToolMcpAdminController.java` | MCP 工具管理 |
| `src/main/java/org/wwz/ai/trigger/http/admin/AiAgentDrawAdminController.java` | 绘图配置管理 |
| `src/main/java/org/wwz/ai/trigger/http/admin/AiAgentDataStatisticsAdminController.java` | 数据统计 |

### VO
| 文件路径 | 说明 |
|---------|------|
| `src/main/java/org/wwz/ai/trigger/http/agent/vo/ConversationCreateReqVO.java` | 创建会话 VO |
| `src/main/java/org/wwz/ai/trigger/http/agent/vo/ConversationListRespVO.java` | 会话列表 VO |
| `src/main/java/org/wwz/ai/trigger/http/agent/vo/ConversationDetailRespVO.java` | 会话详情 VO |
| `src/main/java/org/wwz/ai/trigger/http/agent/vo/ConversationRenameReqVO.java` | 重命名 VO |
| `src/main/java/org/wwz/ai/trigger/http/agent/vo/MessageSendReqVO.java` | 发送消息 VO |
| `src/main/java/org/wwz/ai/trigger/http/agent/vo/MessageRespVO.java` | 消息 VO |
| `src/main/java/org/wwz/ai/trigger/http/agent/vo/PageRespVO.java` | 分页 VO |

### Job
| 文件路径 | 说明 |
|---------|------|
| `src/main/java/org/wwz/ai/trigger/job/AgentTaskJob.java` | Agent 定时任务 |

### 工具类
| 文件路径 | 说明 |
|---------|------|
| `src/main/java/org/wwz/ai/trigger/http/cute/support/SseEmitterAgentSessionStream.java` | trigger 侧 SSE 协议适配 |
| `src/main/java/org/wwz/ai/trigger/http/cute/support/SseLifecycleSupport.java` | SSE 生命周期与心跳支持 |
| `src/main/java/org/wwz/ai/trigger/http/admin/util/DrawConfigParser.java` | 绘图配置解析器 |
| `src/main/java/org/wwz/ai/trigger/config/BaseFilterConfig.java` | 过滤器配置 |

---

## 变更记录 (Changelog)

### 2026-10-27
- 新增 `http/channel/`（IM 渠道绑定入口）。连接生命周期按边界约束放在 infrastructure。

### 2026-04-07
- 初始化模块文档
