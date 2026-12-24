# Contract: Binding API

**位置**：`Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/channel/ChannelBindingController.java`
**鉴权**：全部走现有 `AuthenticationFilter`（`/api/channel/**` 不在白名单里，自动要求 JWT）

## 1. 端点清单

| 方法 | 路径 | 用途 |
|---|---|---|
| `GET` | `/api/channel/binding/mine` | 查当前用户的绑定 |
| `POST` | `/api/channel/binding/qr` | 创建扫码任务，返回二维码 |
| `GET` | `/api/channel/binding/qr/{taskId}` | 轮询扫码状态 |
| `POST` | `/api/channel/binding/{bindingId}/retry` | ERROR 状态下重试连接 |
| `DELETE` | `/api/channel/binding/{bindingId}` | 解绑 |
| `GET` | `/api/channel/binding/{bindingId}/sessions` | owner 查该 bot 的会话列表 |

## 2. `GET /api/channel/binding/mine`

**响应**：

```json
{
  "code": "0000",
  "info": "success",
  "data": {
    "binding": {
      "bindingId": 42,
      "appId": "102xxxxx",
      "botOpenid": "A1B2C3...",
      "status": "ACTIVE",
      "lastError": null,
      "connectedAt": "2026-10-26T10:00:00"
    },
    "globalBindingCount": 3,
    "maxBindings": 10
  }
}
```

`binding` 为 `null` 表示未绑定。`globalBindingCount` / `maxBindings` 供前端展示「已达上限」提示。

**响应中 MUST NOT 包含 `app_secret`。**

## 3. `POST /api/channel/binding/qr`

**前置校验**（任一失败返回 400 + 明确原因）：

| 校验 | 错误信息 |
|---|---|
| 当前用户未绑定 | 「已绑定，请先解绑」 |
| 全局绑定数 < `max-bindings` | 「已达绑定上限（10），请联系管理员」 |
| 无进行中的扫码任务 | 若有则返回已有 `taskId`（幂等） |

**响应**：

```json
{
  "code": "0000",
  "data": {
    "taskId": "abc123",
    "qrUrl": "https://q.qq.com/qqbot/openclaw/connect.html?task_id=abc123&_wv=2&source=hermes",
    "expiresInSeconds": 600
  }
}
```

**实现**：

```java
// 1. 生成 32 字节随机 AES key，base64 编码
String bindKey = QqBotCrypto.generateBindKey();

// 2. POST https://q.qq.com/lite/create_bind_task {"key": bindKey}
//    → {"retcode": 0, "data": {"task_id": "..."}}

// 3. 存进 ChannelBindingQrService 的内存任务表
//    Map<taskId, QrTask{bindKey, status, createdAt, result}>

// 4. 返回 qrUrl
```

**注意**：`source=hermes` 参数**保持原值不改**——不确定 QQ 是否校验，改了可能扫不出来，等 Phase 0 实测再定。

## 4. `GET /api/channel/binding/qr/{taskId}`

**响应**（按状态）：

```json
// 扫码中
{ "code": "0000", "data": { "status": "PENDING" } }

// 成功（此时绑定已落库，连接已异步启动）
{ "code": "0000", "data": { "status": "COMPLETED", "bindingId": 42 } }

// 过期
{ "code": "0000", "data": { "status": "EXPIRED" } }

// 任务不存在（超过 10 分钟被清理）
{ "code": "0001", "info": "任务已失效，请重新生成二维码" }
```

**后端轮询逻辑**（异步，每 2 秒）：

```java
// POST https://q.qq.com/lite/poll_bind_result {"task_id": taskId}
// → (BindStatus, bot_appid, encrypted_secret, user_openid)

switch (status) {
    case NONE:      // 未扫码，继续轮询
    case PENDING:   // 已扫码未确认，继续轮询
    case COMPLETED:
        String secret = QqBotCrypto.decryptSecret(encryptedSecret, bindKey);
        // 落库 binding (status=PENDING) → 异步起 WS → ACTIVE/ERROR
        return COMPLETED;
    case EXPIRED:   // 重建 task（最多 3 次），或置 EXPIRED
}
```

**轮询生命周期**：

| 参数 | 值 | 依据 |
|---|---|---|
| 间隔 | 2 秒 | `onboard.py:192` |
| 总超时 | 600 秒 | `onboard.py:156` |
| EXPIRED 重建次数 | 3 | `onboard.py:153` |
| 任务内存保留 | 10 分钟（超时后清理） | 防止泄漏 |

## 5. `POST /api/channel/binding/{bindingId}/retry`

**前置**：`binding.ownerUserId == currentUserId` 且 `status == ERROR`。

**动作**：重置状态为 `PENDING`，异步重新起连接，成功 → `ACTIVE`，失败 → `ERROR` + 更新 `last_error`。

**响应**：`{"code": "0000", "data": {"status": "PENDING"}}`

## 6. `DELETE /api/channel/binding/{bindingId}`

**前置**：`binding.ownerUserId == currentUserId`。

**动作**：
1. 优雅关闭 WS 连接（等待 5 秒，超时强制断）
2. `status = DISABLED`，`deleted = 1`
3. **不删除** `ai_agent_channel_identity` 与历史会话

**响应**：

```json
{
  "code": "0000",
  "data": {
    "unbound": true,
    "notice": "历史会话仍可在 Web UI 查看，但 QQ 侧无法再接续之前的对话（openid 随 bot 变化）"
  }
}
```

## 7. `GET /api/channel/binding/{bindingId}/sessions?limit=20`

**前置**：`binding.ownerUserId == currentUserId`。

**响应**：

```json
{
  "code": "0000",
  "data": {
    "sessions": [
      {
        "sessionId": "qq_c2c_A1B2C3...",
        "title": "你好",
        "runCount": 3,
        "lastActiveAt": "2026-10-26T10:30:00"
      }
    ]
  }
}
```

**不返回** QQ 用户的 openid / 昵称（Q38=A 的隐私决策：owner 能看到对话内容，但不暴露陌生人身份）。

**实现**：`ChannelOwnerQueryService` → `ledgerReadRepo.querySessionsByBindingId(bindingId, limit)`。

## 8. 授权契约（核心层改动）

`ConversationSessionAuthorizationService` 新增 owner 分支：

```java
private void assertAccessible(String userId, DialogueSession session) {
    // 原有路径：会话归属本人
    if (StringUtils.equals(session.getUserId(), userId)) {
        return;
    }
    // 新分支：会话属于某个 binding，且当前用户是该 binding 的 owner
    Long bindingId = session.getBindingId();
    if (bindingId != null) {
        ChannelBinding binding = bindingRepository.findById(bindingId);
        if (binding != null && StringUtils.equals(binding.getOwnerUserId(), userId)) {
            return;   // owner 放行
        }
    }
    throw new SessionOwnershipDeniedException("当前用户无权访问该会话");
}
```

**不变量**：
- `binding_id` 为 `null` 时走原路径，**零行为变化**
- owner 只对自己 binding 下的会话放行，不能跨 binding
- 陌生人的 `user_id`（`ch_xxx`）不是任何 `user_account.user_id`，所以陌生人之间互不可见

## 9. 前端契约

**服务封装** `ui/src/services/channel.ts`：

```typescript
export const channelApi = {
  mine: () => api.get<BindingMineResp>("/api/channel/binding/mine"),
  createQr: () => api.post<QrCreateResp>("/api/channel/binding/qr"),
  pollQr: (taskId: string) => api.get<QrPollResp>(`/api/channel/binding/qr/${taskId}`),
  retry: (bindingId: number) => api.post(`/api/channel/binding/${bindingId}/retry`),
  unbind: (bindingId: number) => api.delete(`/api/channel/binding/${bindingId}`),
  sessions: (bindingId: number, limit = 20) =>
    api.get(`/api/channel/binding/${bindingId}/sessions?limit=${limit}`),
};
```

**轮询停止条件**（`QrBindDialog.tsx`）：

```typescript
// 必须在这三种情况停止轮询，否则会一直打后端
if (status === "COMPLETED" || status === "EXPIRED") stop();
if (elapsed > 600_000) stop();          // 客户端也设超时兜底
if (dialogClosed) stop();               // 用户关闭弹层
```

**页面结构**（`ui/src/pages/ChannelAdmin/index.tsx`）：

```
┌─────────────────────────────────────┐
│ 我的机器人                            │
├─────────────────────────────────────┤
│ 未绑定：                              │
│   [扫码绑定]                          │
│   已用 3/10                           │
├─────────────────────────────────────┤
│ 已绑定：                              │
│   AppID: 102xxxxx   ● 已连接          │
│   连接时间：2026-10-26 10:00          │
│   [查看会话] [重试] [解绑]            │
├─────────────────────────────────────┤
│ 会话列表（点「查看会话」展开）         │
│   「你好」  3 轮  10-26 10:30         │
└─────────────────────────────────────┘
```

状态色：`ACTIVE` 绿 / `ERROR` 红 / `PENDING` 黄 / `DISABLED` 灰。

## 10. 安全约束

| # | 约束 |
|---|---|
| S1 | 所有端点 MUST 从 `UserRequestContext.currentUserId()` 取身份，MUST NOT 信任请求体里的 userId |
| S2 | 所有带 `bindingId` 的端点 MUST 先校验 `binding.ownerUserId == currentUserId` |
| S3 | 响应体 MUST NOT 包含 `app_secret` |
| S4 | 日志 MUST NOT 打印 `app_secret`（含 DEBUG 级别） |
| S5 | `qrUrl` 里的 `task_id` 是短期凭证，MUST NOT 落库 |
