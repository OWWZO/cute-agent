## Why

当前产品希望用户在进入对话前只输入一次用户名，用当前浏览器区分“是谁在使用”，而不引入注册、跨设备登录或正式账号体系。现有匿名访客治理已经提供了基于 Cookie 的浏览器级身份，但还缺少“首次命名后进入聊天”的产品闭环。

同时，新浏览器第一次打开首页时会并发触发多个受 visitor 保护的接口，请求在浏览器尚未落下首个 Cookie 前各自创建匿名访客，导致 `ai_agent_visitor_identity` 被重复插入多条记录。这个问题已经影响数据正确性，必须和访客命名一起收口。

## What Changes

- 新增“当前浏览器访客首次命名”能力：匿名访客首次进入首页时必须填写用户名，填写成功后方可进入聊天页和近期会话列表。
- 用户名仅绑定当前 `visitorId`，不注册、不跨设备找回、不强调唯一性，允许不同访客使用相同用户名。
- 当前访客用户名只允许首次写入一次；后端必须拒绝对已命名访客的重复命名请求，但前端不额外强调“不可修改”文案。
- 新增首页 visitor bootstrap 流程：前端在加载近期会话、历史探测和聊天工作区前，先完成当前匿名访客解析与命名状态检查。
- 修复新访客首次进入首页时 `ai_agent_visitor_identity` 并发插入两条记录的问题，确保同一次首次进入流程只落一条 visitor 身份记录。
- 继续复用现有 `visitorId -> sessionId` 会话归属、安全校验与历史/附件治理链路，不新增 `user_id`、`ai_agent_user_identity` 或匿名历史迁移逻辑。

## Capabilities

### New Capabilities
- `visitor-naming-bootstrap`: 为当前浏览器匿名访客提供首次命名、首页 bootstrap、命名状态查询与首次进入去重保障。

### Modified Capabilities

## Impact

- 前端 `ui/`：首页进入链路、访客命名门槛、近期会话与历史恢复的启动时序。
- `ai-agent-station-study-trigger`：visitor bootstrap / 命名相关 HTTP 入口，以及 `VisitorIdentityFilter` 首次进入去重协作。
- `ai-agent-station-study-case`：匿名访客命名应用服务、bootstrap 视图组装与首次写入约束。
- `ai-agent-station-study-domain` / `infrastructure` / `app`：`ai_agent_visitor_identity` 持久化模型扩展、并发去重策略、Mapper XML、`schema.sql` 与定向测试。
