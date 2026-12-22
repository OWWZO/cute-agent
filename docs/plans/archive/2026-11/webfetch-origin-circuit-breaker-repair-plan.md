# WebFetch Origin 级网络熔断修复计划

> 2026-12-22 核查确认已实现（文档状态未回填），归档。

## 1. 背景与问题

当前 Java 端 WebFetch 已经取消“同一 URL 最多 2 次”的限制，并增加了成功网页内容缓存。但现有网络熔断仍然是 run 级单一状态：

```text
同一个 run 内任意两个网络型 WebFetch 失败
→ 整个 run 的所有 WebFetch 被熔断
```

这会造成跨站点误伤。例如：

```text
raw.githubusercontent.com 连续失败
→ huggingface.co 也被禁止访问
```

父 Agent 与子 Agent 共享 `ToolAccessPolicy`，因此某个子 Agent 的网络失败也可能影响父 Agent 或其他子 Agent 尚未访问过的 URL。

当前还存在第二个诊断问题：Python WebFetch 将部分 `aiohttp.ClientError` 统一包装成 `502 / DOWNLOAD_FAILED`，Java 端无法区分代理失败、DNS 失败、TLS 失败、连接失败和真正的远端 5xx。

## 2. 修复目标

1. 保留网络熔断，避免代理或网络基础设施持续故障时无限重试。
2. 将熔断粒度从“整个 run”收窄到“目标 Origin”。
3. 一个 Origin 故障时，不影响其他 Origin。
4. 为熔断增加冷却和半开探测，避免在同一个 run 中永久阻断。
5. 只让网络基础设施故障触发熔断，避免把目标站点业务错误误判为网络故障。
6. 保留成功网页内容缓存、同 URL 并发去重和缓存命中绕过熔断。
7. 保持不同 prompt 不共享模型抽取结果。
8. 不恢复同一 URL 次数上限，不新增 WebFetch 专用全局预算。

## 3. 非目标

- 不引入 Resilience4j、Hystrix、Redis 或其他外部熔断组件。
- 不恢复 `MAX_WEB_FETCH_ATTEMPTS_PER_URL` 或类似 URL 次数限制。
- 不增加“每个 run 最多真实 WebFetch N 次”的专用预算。
- 不修改 WebFetch 页面缓存的 500 条容量和 10 分钟 TTL，除非测试证明需要单独调整。
- 不修改 LLM 重试策略、Code Mode 堆熔断或 MCP 单服务冷却的既有语义。
- 不把目标站点的 401、403、404、410、429、413、415 和正文提取失败统一当成网络熔断。

## 4. 最终设计

### 4.1 熔断 Key

按目标 Origin 建立独立状态：

```text
scheme + host + port
```

示例：

```text
https://raw.githubusercontent.com/Tencent/A/main/README.md
https://raw.githubusercontent.com/Tencent/B/main/LICENSE
→ 同一个 Origin

https://huggingface.co/api/models/tencent/Hy4-flash
→ 另一个 Origin
```

Key 规则：

- scheme 转小写。
- host 转小写。
- 保留显式端口。
- 不把 path、query、fragment 纳入熔断 Key。
- URL 解析失败时不进入 Origin 熔断表，交给原有参数校验返回错误。

### 4.2 状态机

每个 Origin 独立维护以下状态：

```text
CLOSED   正常允许请求
OPEN     冷却期间拒绝新请求
HALF_OPEN 冷却结束后只允许一个探测请求
```

建议第一版参数：

| 参数 | 建议值 | 说明 |
|---|---:|---|
| 连续失败阈值 | 3 | 同一 Origin 连续 3 次基础设施失败后打开熔断 |
| 初始冷却时间 | 30 秒 | Open 状态持续时间 |
| 最大冷却时间 | 5 分钟 | 连续探测失败时指数增长并封顶 |
| 半开探测并发数 | 1 | 同一 Origin 同时只允许一个探测请求 |
| 成功恢复条件 | 1 次成功 | 探测成功后恢复 Closed 并清零失败计数 |

冷却时间按失败轮次增长：

```text
30 秒 → 60 秒 → 120 秒 → 240 秒 → 300 秒封顶
```

### 4.3 请求决策

在真实调用 Python WebFetch 之前执行：

```text
缓存命中
→ 直接使用缓存，不访问熔断状态

缓存未命中 + Origin CLOSED
→ 允许真实抓取

缓存未命中 + Origin OPEN
→ 返回 origin_circuit_open，不调用 Python

缓存未命中 + Origin HALF_OPEN
→ 只有成功抢到探测许可的请求可以真实抓取
→ 其他并发请求返回 origin_probe_in_progress
```

缓存命中必须继续满足：

- 不调用 `beforeWebFetch()`。
- 不增加失败计数。
- 不受 Origin 熔断影响。
- 仍然调用小模型结合当前 prompt 抽取。

### 4.4 成功与失败处理

真实抓取成功：

1. 写入网页内容缓存。
2. 将该 Origin 状态恢复为 `CLOSED`。
3. 清零该 Origin 的连续失败计数和冷却轮次。
4. 返回 `fromCache=false`。

真实抓取失败：

1. 失败结果不得写入网页内容缓存。
2. 只有属于网络基础设施的失败才增加 Origin 失败计数。
3. 业务错误只返回结构化失败，不影响该 Origin 的网络熔断计数。
4. 半开探测失败时重新进入 `OPEN`，并增加冷却时间。
5. 返回结构化字段，至少包含：

```json
{
  "failureClass": "network_proxy",
  "origin": "https://raw.githubusercontent.com",
  "retryable": true,
  "retryAfterMs": 30000,
  "circuitState": "OPEN"
}
```

## 5. 失败分类调整

### 5.1 应计入 Origin 熔断

- DNS 解析失败。
- 代理连接失败。
- TCP 连接失败。
- TLS 握手失败或连接中断。
- 网络读取超时。
- 连接被重置、提前关闭或响应不完整。
- cute-tool WebFetch 服务自身不可用。
- 无法识别来源且明确属于网络传输层的异常。

### 5.2 不应计入 Origin 熔断

- HTTP 401。
- HTTP 403。
- HTTP 404。
- HTTP 410。
- HTTP 429。
- HTTP 413 / 415。
- 页面正文为空。
- HTML 正文提取失败。
- URL 参数非法。
- 目标页面本身返回的明确业务错误。

### 5.3 502 的处理

第一版在 Python 端补充更细的错误码，避免 Java 只能看到 `DOWNLOAD_FAILED`：

```text
DNS_FAILED
PROXY_CONNECT_FAILED
TLS_FAILED
CONNECTION_FAILED
DOWNLOAD_TIMEOUT
REMOTE_5XX
DOWNLOAD_FAILED
```

Java 端按 `errorCode` 和异常链分类：

- `DNS_FAILED`、`PROXY_CONNECT_FAILED`、`TLS_FAILED`、`CONNECTION_FAILED`、`DOWNLOAD_TIMEOUT`：计入熔断。
- `REMOTE_5XX`：是否计入由目标 Origin 策略决定；第一版计入，但仍然只影响该 Origin。
- 无法细分的 `DOWNLOAD_FAILED`：保守计入，但必须记录原始异常类型和摘要。

Python 返回给 Java 的结构应尽量保留：

```json
{
  "code": 502,
  "message": "网页下载失败",
  "errorCode": "PROXY_CONNECT_FAILED",
  "stage": "download",
  "requestId": "..."
}
```

不在 API 响应中返回代理凭据、完整 Cookie 或敏感请求头。

## 6. 代码改动清单

### 6.1 Java domain

修改：

```text
Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/access/ToolAccessPolicy.java
```

方向：

- 将单一 `consecutiveNetworkFailures` 改为 Origin → 熔断状态表。
- 增加 Origin 规范化方法。
- 增加 `beforeWebFetch(origin)` 的 CLOSED / OPEN / HALF_OPEN 决策。
- 增加成功、网络失败、业务失败的独立记录方法。
- 增加半开探测许可的原子占用，避免并发请求同时探测。
- 保留缓存命中完全绕过访问策略的行为。
- 保留子 Agent 共享策略对象，但共享的是各 Origin 状态，不再共享一个全局失败计数。

修改：

```text
Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/WebFetchTool.java
```

方向：

- 从原始 URL 派生 Origin 并传给访问策略。
- 熔断拒绝信息改为 `origin_circuit_open`。
- 失败 detail 增加 `origin`、`circuitState` 和 `retryAfterMs`。
- 根据 Python 新错误码区分网络故障与目标站点业务错误。
- 保持页面缓存、`fromCache`、prompt 抽取和 `durationMs` 现有语义。

新增或调整包内异常：

```text
Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/WebFetchPageFetchException.java
```

要求：失败必须通过异常离开 Guava loader，不能把失败 payload 当成缓存 value。

### 6.2 Python cute-tool

修改：

```text
cute-tool/cute_tool/tool/web_fetcher.py
cute-tool/cute_tool/api/tool.py
```

方向：

- 保留 HTTP 状态码和原始错误阶段。
- 对 DNS、代理、TLS、连接、超时等异常生成稳定 `errorCode`。
- 对真实远端 5xx 使用 `REMOTE_5XX` 或同等明确标识。
- 记录异常类型和安全摘要，便于通过 `requestId` 追查根因。
- 不把敏感代理信息写入错误响应或日志。

## 7. 观测与日志

每次真实 WebFetch 失败至少记录：

```text
requestId
origin
url（可按现有日志策略脱敏 query）
errorCode
failureClass
statusCode
exceptionType
circuitState
consecutiveFailures
retryAfterMs
```

缓存命中只记录：

```text
requestId
origin
normalizedUrl
cacheHit=true
```

禁止日志输出：

- 完整网页正文。
- Cookie。
- Authorization。
- 代理用户名和密码。
- 未脱敏的敏感 query 参数。

## 8. 测试计划

### 8.1 `ToolAccessPolicy` 测试

新增或调整：

1. 同一 Origin 连续 3 次网络失败后进入 `OPEN`。
2. 不同 Origin 的失败计数互相独立。
3. 同一个 Origin 的不同 path 共享计数。
4. 业务错误不会增加网络失败计数。
5. 成功请求清零当前 Origin 状态。
6. OPEN 状态冷却期间拒绝真实请求。
7. 冷却结束只允许一个 HALF_OPEN 探测。
8. 半开探测成功恢复 CLOSED。
9. 半开探测失败重新 OPEN，并增加冷却时间。
10. 并发状态更新不会产生两个半开探测请求。

### 8.2 `WebFetchTool` 测试

1. `raw.githubusercontent.com` 连续失败不会阻断 `huggingface.co`。
2. 熔断拒绝时 Python HTTP 端口不会被调用。
3. 缓存命中时 Origin 已熔断仍然返回成功。
4. 缓存 miss 且 Origin 已熔断时返回 `origin_circuit_open`。
5. 403、404、429 和正文提取失败不打开网络熔断。
6. 代理、DNS、TLS、连接失败会增加对应 Origin 计数。
7. 成功网页继续写入 10 分钟页面缓存。
8. 失败 payload 不进入页面缓存。
9. `fromCache` 能区分真实抓取和缓存命中。
10. 缓存命中仍然执行当前 prompt 的模型抽取。

### 8.3 Python WebFetch 测试

增加 fake `aiohttp` 异常用例：

1. DNS 异常映射到 `DNS_FAILED`。
2. 代理连接异常映射到 `PROXY_CONNECT_FAILED`。
3. TLS 异常映射到 `TLS_FAILED`。
4. 连接重置映射到 `CONNECTION_FAILED`。
5. 超时映射到 `DOWNLOAD_TIMEOUT`。
6. 真实 502/503/504 保留远端状态并映射到 `REMOTE_5XX`。
7. 401/403/404/429 保留原状态，不映射为网络异常。

## 9. 实施顺序

1. **确认当前行为**
   - verify: 记录 Origin、失败分类、熔断状态和当前测试基线。

2. **补充 Python 错误分类**
   - verify: Python WebFetch 单元测试覆盖 DNS、代理、TLS、连接、超时和远端 5xx。

3. **实现 Java Origin 状态机**
   - verify: `ToolAccessPolicy` 单元测试覆盖隔离、冷却、半开和并发。

4. **接入 `WebFetchTool`**
   - verify: WebFetch 集成测试验证缓存、熔断、失败分类和 `fromCache`。

5. **补充观测字段和日志**
   - verify: 失败 payload 不丢失 origin、errorCode、circuitState 和 retryAfterMs。

6. **回归现有页面缓存行为**
   - verify: 页面缓存定向测试继续通过，缓存命中绕过熔断。

7. **执行模块级验证**
   - verify: domain 与 cute-tool 定向测试通过；app 若被无关工作区编译错误阻塞，记录阻塞原因，不修改无关文件。

## 10. 验收标准

- [ ] GitHub Raw 连续失败不会熔断 Hugging Face。
- [ ] 同一 Origin 连续 3 次基础设施失败后进入冷却。
- [ ] 冷却期间同 Origin 快速失败，不调用 Python。
- [ ] 冷却结束允许且只允许一个半开探测。
- [ ] 半开探测成功后恢复该 Origin。
- [ ] 403、404、429、正文提取失败不会触发网络熔断。
- [ ] 缓存命中不受任何 Origin 熔断影响。
- [ ] 成功网页缓存和 prompt 抽取语义保持不变。
- [ ] 不再出现 run 级单一 WebFetch 网络计数造成的跨站点误伤。
- [ ] 不恢复同一 URL 次数上限。
- [ ] 不新增 WebFetch 专用全局预算。
- [ ] 日志和错误响应不泄露代理凭据、Cookie 或 Authorization。

## 11. 风险与回滚

| 风险 | 处理 |
|---|---|
| Origin 状态表长期增长 | 使用有界 Guava/定期清理，或在状态恢复 Closed 且空闲一段时间后删除 |
| 半开探测本身失败 | 重新进入 Open，并使用有上限的指数冷却 |
| 502 来源仍无法准确识别 | 暂时按网络失败处理，但严格按 Origin 隔离，并记录原始异常类型 |
| 多进程实例状态不共享 | 第一版接受；每个实例独立保护自身网络资源 |
| 误把真实远端 5xx 当代理故障 | 错误码区分来源；即使分类不完美也不跨 Origin 扩散 |
| Origin 熔断过于宽松 | 继续由页面缓存、请求超时、Agent maxSteps 和上层 run 生命周期限制总消耗 |

回滚策略：

- 保留现有 `ToolAccessPolicy` API 兼容入口，必要时可切回当前 run 级实现。
- Python 错误码新增字段保持向后兼容，Java 未识别新错误码时使用已有兜底分类。
- 页面缓存逻辑不随 Origin 熔断回滚而删除。
