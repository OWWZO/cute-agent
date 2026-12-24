## 1. Visitor 持久化与命名能力

- [ ] 1.1 扩展 `ai_agent_visitor_identity` 表、`schema.sql`、PO、领域实体与 Mapper XML，新增 visitor 用户名字段并保持 UTF-8/现有编码不变
- [ ] 1.2 扩展 `IVisitorIdentityDao` 与 `AnonymousVisitorRepository`，支持查询当前 visitor 命名状态和“仅当未命名时首次写入用户名”的原子更新
- [ ] 1.3 新增 visitor 命名应用服务，统一处理用户名非空/长度等基础校验，以及已命名 visitor 的重复命名拒绝

## 2. Bootstrap 与 Trigger 入口

- [ ] 2.1 新增 visitor bootstrap 响应模型与应用服务，组装当前 visitor 的最小状态视图（visitor 已建立、是否已命名、当前用户名）
- [ ] 2.2 在 trigger 层新增 visitor bootstrap 接口与首次命名接口，继续复用现有 `VisitorIdentityFilter` / `VisitorRequestContext`
- [ ] 2.3 调整 `VisitorIdentityFilter` 相关协作与定向约束，确保 supported homepage flow 下 visitor bootstrap 能作为首个受保护入口稳定建立 Cookie

## 3. 首页进入链路与命名门槛

- [ ] 3.1 调整 `ui/src/pages/Home` 首屏启动顺序，先执行 visitor bootstrap，再继续近期会话列表、历史探测和聊天工作区装配
- [ ] 3.2 新增首页首次命名门槛视图与提交逻辑：未命名 visitor 先填写用户名，命名成功后才进入 `ChatView` 和近期会话列表
- [ ] 3.3 保持现有聊天、历史恢复与 `sessionId` 逻辑不变，确保已命名 visitor 继续复用原 `visitorId -> sessionId` 会话历史

## 4. 回归与缺陷验证

- [ ] 4.1 补充后端定向测试，锁定 bootstrap 状态返回、首次命名成功、重复命名拒绝与同名 visitor 允许并存
- [ ] 4.2 补充首页启动时序测试，锁定“先 bootstrap，再请求近期会话/历史”的前端行为
- [ ] 4.3 补充首次进入缺陷回归测试，验证新浏览器首访流程最终只创建一条 `ai_agent_visitor_identity` 记录
- [ ] 4.4 运行受影响模块定向测试与必要构建检查，确认访客命名、首页 bootstrap 和现有 visitor 会话治理链路协同正常
