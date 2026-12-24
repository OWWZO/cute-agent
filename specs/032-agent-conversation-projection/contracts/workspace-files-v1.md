# Workspace Files Projection v1

**Feature**: `032-agent-conversation-projection`

文件树独立于 conversation 轨迹，代表整个 workspace。主 Agent、后台 Agent、
任意层级子 Agent、用户和外部进程的变更都进入同一投影。

---

## 1. 快照

```http
GET /api/workspace/{workspaceId}/files/snapshot?generation=0
```

**v1 映射**: `workspaceId` 等于 `rootSessionId`；文件路径相对于该 root session 的
`workspaceRoot`。子 Agent 的文件事件必须归并到同一个 root session。

```json
{
  "workspaceId": "ws_...",
  "generation": 128,
  "seq": 512,
  "entries": [
    {
      "path": "src/main.ts",
      "name": "main.ts",
      "type": "file",
      "size": 1024,
      "mtime": "2026-12-01T10:00:00.000Z",
      "contentVersion": "sha256:...",
      "origin": "agent",
      "writerAgentId": "sub_...",
      "deleted": false
    }
  ]
}
```

**规则**: 客户端用 snapshot 整体替换文件集合；`generation` 小于当前的响应必须丢弃。

---

## 2. Delta

通过 workspace SSE 的 `files` topic 推送：

```json
{
  "frameType": "delta",
  "topic": "files",
  "seq": 513,
  "payload": {
    "generation": 129,
    "operations": [
      { "op": "fileUpsert", "entry": { } },
      { "op": "fileRemove", "path": "old.txt" }
    ]
  }
}
```

**规则**:

- 文件 delta 不进入 conversation timeline，不携带 `runId` / `turnId`。
- 同一路径并发写入以最后一次成功写入为准，不自动合并。
- 删除/重命名都产生 `generation++`。
- 客户端收到比当前更旧的 `generation` 时忽略。

---

## 3. 预览

```http
GET /api/workspace/{workspaceId}/files/preview?path=src/main.ts&generation=129
```

响应必须带：

```json
{
  "path": "src/main.ts",
  "generation": 129,
  "contentVersion": "sha256:...",
  "content": "...",
  "truncated": false
}
```

**规则**:

- 预览响应 `generation` / `contentVersion` 比客户端当前值旧时，客户端拒绝并重新请求。
- 文件刚创建但尚未进入投影时，工具卡预览可触发一次目录刷新；不得永久显示“不在会话产物中”。
- 工具卡的 artifact 引用与文件树指向同一 workspace 路径。

---

## 4. 实时性

- watcher 事件到达后，服务端先更新投影，再发布 delta。
- 若 watcher 不可用，服务端必须周期性全量扫描并按 `generation` 收敛。
- 文件树订阅不依赖任何 conversation 面板是否打开。

---

## 5. 错误

| 错误码 | 含义 |
|---|---|
| `WORKSPACE_NOT_FOUND` | 工作区不存在 |
| `FILE_NOT_FOUND` | 路径不存在 |
| `STALE_GENERATION` | 请求基于旧代次，需刷新 |
| `PREVIEW_TOO_LARGE` | 文件超过预览上限 |
| `ACCESS_DENIED` | 无权限 |
