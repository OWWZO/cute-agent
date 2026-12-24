# Quickstart: Agent Conversation Projection

**Feature**: `032-agent-conversation-projection`

本文件是验收运行指南，不包含完整实现代码。协议细节见
`contracts/conversation-protocol-v1.md`，模型见 `data-model.md`。

---

## 1. 前置条件

- Java 21、Maven 3.8+
- Node.js 20+、pnpm
- MySQL 8 可连接；本地配置已指向开发库
- 已登录的测试账号；测试 workspace 可写
- Windows 环境使用 PowerShell

---

## 2. 启动

```powershell
# 后端
mvn -pl Cute-agent-app spring-boot:run

# 前端（新终端）
Set-Location ui
pnpm install
pnpm dev
```

前端默认 `http://localhost:3000`。

---

## 3. 自动化验证

### 3.1 后端

```powershell
# 全量 app 测试
mvn test -pl Cute-agent-app -DskipTests=false

# 只跑投影/协议相关（类名以最终实现为准）
mvn test -pl Cute-agent-app -Dtest='*ConversationProjection*' -DskipTests=false
```

### 3.2 前端

```powershell
Set-Location ui
pnpm test
pnpm lint
pnpm build
```

### 3.3 文档

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

通过标准：`failures: 0`、`broken links: 0`、`broken code anchors: 0`。

---

## 4. 手工验收场景

### 场景 A：新会话首请求

1. 新建会话，发送第一条提示词。
2. 观察执行轨迹与错误提示。

**期望**: 不出现“requestId 对应的 run 不存在”“当前会话不存在”“历史身份缺失”；
用户消息只出现一次，助手正文只出现一次。

### 场景 B：多轮 + 并行工具

1. 发送一个会触发多轮模型输出、并行工具调用的任务。
2. 运行中刷新页面。

**期望**: 行 identity/顺序/状态与刷新前一致；无重复助手行或工具行；
已完成工具不再显示运行中扫光。

### 场景 C：后台任务唤醒

1. 触发后台任务，等待完成唤醒。
2. 观察上一轮最终回复与新回复的边界。

**期望**: 后台完成事件作为新 run/turn 展示；上一轮 `final` 行不被替换；
两轮之间有清晰间距/边界。

### 场景 D：三层子 Agent

1. 让主 Agent 派发子 Agent，子 Agent 再派发孙 Agent。
2. 分别从主会话派发卡、左侧会话树、右侧 Agent 面板打开每一层。

**期望**: 每层显示提示词、完整执行轨迹和终答；不出现空面板或“历史身份缺失”；
从子面板继续下钻孙 Agent 同样正常。

### 场景 E：所有 Agent 写文件

1. 主 Agent、后台 Agent、子 Agent、孙 Agent 分别创建/修改/重命名/删除文件。
2. 不打开任何会话面板，观察左侧文件列表。

**期望**: 写入完成后 ≤ 2s 出现；点击文件可立即预览；
刚创建文件不再出现“该文件不在会话产物中”；删除/重命名正确反映。

### 场景 F：多标签页

1. 同一会话在两个标签页打开。
2. 在标签页 A 发送消息，等待标签页 B 更新；刷新 B。

**期望**: 两标签页最终行集合一致；刷新后不分叉；旧快照不覆盖新状态。

### 场景 G：断线与服务重启

1. 运行中断开网络 30s 后恢复。
2. 重启后端，重新打开会话。

**期望**: 恢复为一次 snapshot 或连续 delta；不重复、不缺失；
无法恢复的运行态明确显示，不伪装成成功。

### 场景 H：HITL 与队列

1. 触发待确认交互；刷新页面；确认/取消。
2. 在 Agent 运行中排队、引导、停止。

**期望**: `hitl` row 与 `pendingInteractions` 同时恢复；重复确认不产生重复执行；
队列操作不产生重复用户行。

### 场景 I：长会话

1. 打开 500+ 行的历史会话。
2. 向上滚动加载更早内容。

**期望**: 首屏 ≤ 2s；加载不重复、不跳锚点；流式更新不打断滚动。

### 场景 J：旧历史与未知协议

1. 打开旧版本产生的会话。
2. 用 mock 发送未知 row kind 与不支持的主版本。

**期望**: 能重建的旧会话正常显示；不能重建的给出明确原因；
未知 kind 渲染为 `systemNotice`；不支持主版本明确拒绝，不静默按旧版解释。

---

## 5. 通过标准

- `SC-001` 到 `SC-013` 全部有对应证据（自动化或手工记录）。
- 任意入口打开同一 session，行集合一致。
- 旧链路删除后，主流程无回归。
- `scripts\check-docs.ps1` 无 failure / broken link / broken code anchor。
