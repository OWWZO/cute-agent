## ADDED Requirements

### Requirement: Browser visitors SHALL complete a bootstrap request before loading visitor-protected homepage data
首页在加载近期会话、历史探测或聊天工作区前 MUST 先完成一次 visitor bootstrap 请求；该请求 SHALL 建立或解析当前浏览器的匿名访客身份，并返回当前访客的最小状态视图。

#### Scenario: First browser visit bootstraps a new visitor before homepage data loads
- **WHEN** 新浏览器第一次进入首页，且当前请求还没有有效的 `ai_agent_visitor_token`
- **THEN** 系统必须先完成 visitor bootstrap，请求结束后为当前浏览器建立匿名访客身份并回写 Cookie
- **THEN** 前端必须在 bootstrap 成功之后，才允许继续加载近期会话、历史探测或聊天工作区

#### Scenario: Returning browser visit reuses the existing visitor during bootstrap
- **WHEN** 浏览器已持有有效的 `ai_agent_visitor_token` 并再次进入首页
- **THEN** visitor bootstrap 必须复用现有 `visitorId`
- **THEN** bootstrap 响应必须返回该 visitor 当前的命名状态，而不是新建额外的访客记录

### Requirement: Visitor bootstrap SHALL expose naming status for the current browser visitor
visitor bootstrap 响应 MUST 告知当前 `visitorId` 是否已经完成首次命名，以及已命名访客的当前用户名，使前端能够决定展示命名门槛还是直接进入聊天主界面。

#### Scenario: Unnamed visitor is directed to the naming gate
- **WHEN** 当前 `visitorId` 尚未写入用户名
- **THEN** bootstrap 响应必须明确标识该 visitor 处于“未命名”状态
- **THEN** 前端必须展示首次命名门槛，而不是直接展示近期会话列表或聊天页

#### Scenario: Named visitor can enter the chat homepage directly
- **WHEN** 当前 `visitorId` 已经写入用户名
- **THEN** bootstrap 响应必须返回“已命名”状态及当前用户名
- **THEN** 前端可以直接进入聊天主页并继续加载近期会话和历史

### Requirement: Current visitors SHALL be able to set a username exactly once
系统 MUST 允许当前 `visitorId` 在尚未命名时写入一次用户名；一旦写入成功，该 visitor 的用户名 SHALL 视为已固定，后续重复命名请求 MUST 被拒绝。

#### Scenario: First naming succeeds for an unnamed visitor
- **WHEN** 当前 `visitorId` 尚未设置用户名，并提交一个满足校验规则的用户名
- **THEN** 系统必须把该用户名写入当前 visitor 记录
- **THEN** 命名成功后该 visitor 必须被视为“已命名”状态

#### Scenario: Renaming is rejected after the visitor has already been named
- **WHEN** 当前 `visitorId` 已经拥有用户名
- **THEN** 系统必须拒绝该 visitor 的再次命名请求
- **THEN** 系统不得覆盖原有用户名

### Requirement: Visitor usernames SHALL remain browser-scoped and non-unique
visitor 用户名 MUST 只代表当前浏览器里的 `visitorId`，系统 SHALL NOT 将其解释为跨设备账号，也 SHALL NOT 要求全局唯一。

#### Scenario: Two different visitors can use the same username
- **WHEN** 两个不同浏览器或两个不同 `visitorId` 分别提交相同的用户名
- **THEN** 系统必须允许这两个 visitor 都命名成功
- **THEN** 两者的会话和历史仍必须继续按各自 `visitorId` 独立隔离

#### Scenario: Clearing cookies creates a new browser visitor even if the same username is reused
- **WHEN** 用户清除 Cookie 或在另一浏览器重新进入首页，并再次提交先前使用过的同名用户名
- **THEN** 系统必须把该请求视为一个新的 `visitorId`
- **THEN** 系统不得因为用户名相同而恢复旧 visitor 的历史或会话

### Requirement: Supported first-visit homepage flow SHALL create only one visitor identity record
在产品支持的首次进入首页流程中，系统 MUST 确保同一次首访不会因为首页初始化并发请求而创建多条 `ai_agent_visitor_identity` 记录。

#### Scenario: First homepage load creates a single visitor identity record
- **WHEN** 新浏览器第一次进入首页并走完整个 supported bootstrap 流程
- **THEN** 系统最终只能为该浏览器创建一条有效的 `ai_agent_visitor_identity` 记录
- **THEN** 后续近期会话、历史探测和聊天请求必须复用这同一条 visitor 身份

#### Scenario: Bootstrap prevents duplicate visitor creation during initial homepage initialization
- **WHEN** 首页初始化需要继续请求近期会话列表和历史探测
- **THEN** 这些请求必须发生在 bootstrap 完成并使浏览器持有有效 visitor Cookie 之后
- **THEN** 系统不得因为首屏初始化时序而为同一次首次进入额外创建第二条 visitor 记录
