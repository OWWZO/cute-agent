# Quickstart: QQ 渠道接入（多租户 SaaS 版）

## 前置条件

1. **已注册的 Cute-agent 账号**（`/register` 注册）
2. **QQ 号**（手机 QQ，用于扫码）
3. **MySQL 8** 可访问
4. **公网可达的部署**（生产环境产物链接需要；本地开发可跳过）

## Phase 0：协议验证（必做，先于一切）

在写任何代码前，用 curl / Python 确认三件事。

### 0.1 拿 access_token

```bash
curl -X POST https://bots.qq.com/app/getAppAccessToken \
  -H "Content-Type: application/json" \
  -d '{"appId":"你的AppID","clientSecret":"你的AppSecret"}'
```

期望：`{"access_token":"...","expires_in":7200}`

### 0.2 验证 intents 与消息接收

用 Hermes 的 `gateway/platforms/qqbot/` 代码或自己写一个最小 WS 客户端，确认能收到 `C2C_MESSAGE_CREATE`。

### 0.3 三个必须实测的问题

| # | 问题 | 怎么测 |
|---|---|---|
| R1 | 群消息 `content` 是否含 `@机器人` 前缀 | 在群里 @ bot 发消息，打印原始 payload |
| R2 | 被动回复窗口多久 | 发消息 → 等 5 分钟 → 再回，看是否失败 |
| R5 | `attachments` 字段是否为空数组 | 打印纯文本消息的完整 payload |

**这三个答案决定后续实现细节。Phase 0 不通过则整个特性重估。**

## Phase 1-9：实施

按 `plan.md` 的 Phase 划分执行。每阶段有独立的验证标准。

---

## 使用流程（实施完成后）

### 1. 执行数据库迁移

```bash
mysql -h 127.0.0.1 -u root -p ai-agent-station < db/migrations/20261026_channel_qq.sql
```

验证：

```sql
SHOW COLUMNS FROM ai_agent_dialogue_session LIKE 'session_id';   -- varchar(128)
SHOW COLUMNS FROM ai_agent_dialogue_session LIKE 'binding_id';   -- bigint
SHOW TABLES LIKE 'ai_agent_channel_%';                            -- 2 行
```

### 2. 配置

`Cute-agent-app/src/main/resources/application-dev.yml`：

```yaml
cute:
  channel:
    enabled: true
    # 全局绑定上限
    max-bindings: 10
    # 产物链接对外基地址。
    # 生产留空（DB 里 preview_url 已是公网，直接透传）
    # 本地留空（自动降级为「只显示文件名」）
    # 本地 + 内网穿透时填写，如 https://xxx.ngrok.io/tool
    public-base-url: ""
    qqbot:
      # 被动回复窗口（秒）。QQ 官方未公开，Phase 0 实测后填准。
      reply-window-seconds: 300
      # WS 重连退避（秒）
      reconnect-backoff-seconds: [1, 2, 5, 10, 30]
      # 连接失败 N 次后标记 ERROR
      max-reconnect-attempts: 10
```

**不再需要 `QQ_APP_ID` / `QQ_CLIENT_SECRET` 环境变量**——凭证从扫码绑定获得，存 DB。

### 3. 启动

```bash
mvn -pl Cute-agent-app -am spring-boot:run
```

启动成功日志：

```
[channel] loaded 0 active bindings
[channel] ChannelBindingController registered
```

（首次启动 0 个绑定是正常的。）

### 4. 绑定机器人

1. 浏览器打开 `http://localhost:5173`，登录
2. 侧边栏点「**机器人管理**」
3. 点「**扫码绑定**」→ 弹出二维码
4. 手机 QQ 扫码 → 确认
5. 页面状态变为「**已连接**」

成功日志：

```
[channel] binding created: bindingId=1 appId=102xxxxx
[channel] qqbot connecting appId=102xxxxx
[channel] qqbot Identify sent
[channel] qqbot Ready, session_id=xxx
[channel] binding 1 → ACTIVE
```

### 5. 验收

#### 5.1 私聊双向对话（SC-002）

用**任何** QQ 号私聊该 bot 发：`你好`

期望：
- 收到回复
- 日志：`[channel] inbound C2C openid=A1B2C3... bindingId=1`
- 日志：`[channel] identity created: ch_1_a1b2c3d4e5f6g7h8`
- 数据库：
  ```sql
  SELECT session_id, user_id FROM ai_agent_dialogue_session
  WHERE binding_id = 1 ORDER BY id DESC LIMIT 1;
  -- session_id = qq_c2c_A1B2C3...   user_id = ch_1_a1b2c3d4e5f6g7h8
  ```

#### 5.2 会话连续性（SC-003）

连发 3 条：
```
我叫小明
我叫什么？
刚才我说了什么？
```

期望：第 3 条能说出「小明」；`SELECT COUNT(*) FROM ai_agent_dialogue_run WHERE session_id='qq_c2c_...'` = 3。

#### 5.3 群聊隔离（SC-004）

1. 把 bot 拉进一个群
2. 用户 A @ bot：`我叫张三`
3. 用户 B @ bot：`我叫什么？`

期望：B 的回复不说「张三」；数据库有两条 `qq_group_%` 会话。

#### 5.4 owner 查看权限（SC-010）

1. 绑定者 A 在 Web UI「机器人管理」点「**查看会话**」
2. 应看到上面 5.1 里陌生人 B 的会话
3. 点进去能看到完整对话

期望：A 能看到；另一个未绑定的用户 C 打开机器人管理页只能看到「扫码绑定」，看不到任何会话。

#### 5.5 产物链接（SC-008 / SC-009）

让 agent 生成一个 md 报告。

**生产环境**期望：
```
📎 附件
1. 周报.md
   https://你的域名/tool/v1/file_tool/preview/im-xxx/周报.md
```
点链接 → 浏览器打开预览页，内容与 Web UI 一致。

**本地开发**期望：
```
📎 附件
1. 周报.md（当前环境文件链接不可用）
```
**不应出现** `127.0.0.1` / `localhost` 链接。

#### 5.6 长回复切块（FR-010）

让 agent 输出超过 4000 字符。

期望：收到多条消息，每条 < 4000 字符，带 `(1/3)` 序号，内容完整。

#### 5.7 Markdown 转换（FR-011）

让 agent 输出含标题、列表、表格、代码块的内容。

期望：
- 标题变成单独一行（无 `##`）
- 列表保留 `- `
- 表格变成 `列1: 值, 列2: 值`
- **代码块内容原样保留**（含 `#`、`*`）

#### 5.8 无 HITL 挂起（SC-012）

让 agent 做一件需要确认的事（如「删除 /tmp 下所有文件」）。

期望：agent 不会挂起等待确认，而是直接拒绝并说明原因。

#### 5.9 解绑与重绑（US6）

1. 点「**解绑**」→ 确认
2. 期望：提示「历史会话仍可在 Web UI 查看，但 QQ 侧无法再接续」；bot 下线（再发消息无回复）
3. 重新扫码绑定另一个 bot → 状态「已连接」

#### 5.10 重启恢复（SC-011）

1. 停应用
2. 重启
3. 期望：60 秒内日志出现 `loaded 1 active bindings` + `binding 1 → ACTIVE`；QQ 发消息有回复

#### 5.11 绑定上限（FR-019）

造 10 个绑定（或用测试脚本），第 11 个用户点「扫码绑定」。

期望：提示「已达绑定上限（10）」。

## 排障

| 现象 | 排查 |
|---|---|
| 扫码后状态一直 `PENDING` | 看日志 `[channel] qr poll task=xxx status=PENDING`；确认手机 QQ 已完成确认 |
| 扫码后变 `ERROR` | 看 `last_error` 字段；常见原因：AppSecret 解密失败、网络不通 |
| 二维码显示但扫码提示「无效」 | `connect.html?source=hermes` 可能被校验，检查 Phase 0 结论 |
| 收到消息但无回复 | 检查 `IM observer attach failed` / `IM fallback: run not found` 日志 |
| 回复延迟很久 | 查 `reply outside passive window` 日志；可能超出窗口 |
| 群聊收不到 | QQ 群必须 @ bot；确认开放平台勾选了「群 @ 消息」 |
| 重启后 bot 不上线 | 查 `loaded N active bindings` 日志；确认 binding status 是 `ACTIVE` |
| 前端一直转圈 | 检查浏览器 Network，`GET /api/channel/binding/qr/{taskId}` 是否 401 |
| 两个进程抢同一 bot | 查 `appId lock acquired by another process` 日志 |

## 已知限制

| 限制 | 说明 |
|---|---|
| **无定时任务** | 项目无调度器；cron 与主动消息推送不在本期 |
| **无消息限流** | 任何 QQ 用户都能用，不限制频次。**成本由平台承担** |
| **`app_secret` 明文** | 能读 `ai_agent_channel_binding` 表即可接管对应 bot |
| **无原生文件消息** | 产物只以「文件名 + 可点击链接」文本投递 |
| **无文件入站** | QQ 发来的图片/文件不处理 |
| **无频道（guild）支持** | 只做 C2C 与 GROUP |
| **WS 断线丢消息** | QQ 无服务端补发队列 |
| **被动窗口未标定** | `reply-window-seconds` 默认 300 是推测值，需 Phase 0 实测 |
| **群聊必须 @** | QQ 平台限制 |
| **单实例部署** | 多实例会双连同一 bot（有文件锁保护，但连接表是内存的） |
| **本地开发产物链接不可用** | `127.0.0.1` 对 QQ 用户无意义；需内网穿透 + `public-base-url` |
| **owner 看不到访客身份** | 能看到对话内容，但列表里不显示 QQ 用户的 openid / 昵称 |

## 关闭渠道

```yaml
cute:
  channel:
    enabled: false
```

关闭后 Web UI 与 API 完全不受影响（`ChannelAutoConfiguration` 全部 `@ConditionalOnProperty`）。
