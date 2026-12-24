# 本地假 OpenAI 服务

用于 Java 热点后端与 AIHOT 参照站对拍、故障注入和恢复测试，不依赖第三方 npm 包。

## 启动

```powershell
node scripts/hotspot/fake-openai/server.mjs
```

默认监听 `0.0.0.0:18080`，故障模式为 `ok`。可通过环境变量调整：

- `FAKE_OPENAI_HOST`：监听地址，默认 `0.0.0.0`
- `FAKE_OPENAI_PORT`：监听端口，默认 `18080`
- `FAKE_OPENAI_MODE`：默认模式，取值 `ok`、`rate_limit`、`server_error`、`timeout`、`accept_then_timeout`
- `FAKE_OPENAI_TIMEOUT_MS`：`timeout` / `accept_then_timeout` 保持连接多久后主动断开，默认 `60000`
- `FAKE_OPENAI_LOG_FILE`：可选 JSONL 日志文件路径；不设置时只保留内存日志

## 接口

- `POST /v1/chat/completions`：OpenAI 兼容聊天接口，按模型、提示词类型和输入文本确定性返回 JSON 或摘要。
- `POST /v1/embeddings`：OpenAI 兼容向量接口，默认返回 256 维归一化向量。
- `POST /v1/tool/embedding/text`：Cute-agent 内部 embedding 代理格式，返回 `{"vectors":[...]}`。
- `GET /health`：健康检查。
- `GET /__control/mode` / `POST /__control/mode`：读取或切换故障模式，请求体为 `{"mode":"ok"}`。
- `GET /__control/requests`：读取请求日志，包含 `purpose`、`inputHash`、`model`、`mode` 和结果。
- `POST /__control/reset`：清空内存请求日志。

单次请求也可通过请求头 `x-fake-mode` 或查询参数 `?mode=` 指定故障模式，便于并发测试。

## 示例

```powershell
Invoke-RestMethod -Method Post -Uri http://127.0.0.1:18080/__control/mode `
  -ContentType application/json -Body '{"mode":"rate_limit"}'

Invoke-RestMethod http://127.0.0.1:18080/__control/requests
```

Java 侧使用 `http://127.0.0.1:18080/v1`；Docker 中的 AIHOT 使用 `http://host.docker.internal:18080/v1`。
