# WebFetch 页面缓存与访问策略简化开发计划

> 2026-12-22 王确认免验收，直接归档。

## 1. 背景

当前 `WebFetch` 链路存在一个明显问题：同一个 URL 被重复请求时，Java 侧访问策略会直接报：

> 同一 URL 已达到抓取上限。不要重复抓这个地址；请换信息源或输出最终答案。

这个提示来自项目自己的 `ToolAccessPolicy`，不是目标网站报错，也不是 Python `WebFetch` 服务报错。

当前行为的问题：

- `ToolAccessPolicy.beforeWebFetch()` 每次调用都会给 URL 计数加一。
- `MAX_WEB_FETCH_ATTEMPTS_PER_URL = 2` 会限制同一 URL 最多 2 次。
- 父子 Agent、并发子任务共享同一个 run 级 `ToolAccessPolicy`。
- 缓存命中之前也会先走计数逻辑，所以即使没有真正抓取网页，后续 Agent 也可能被拦。
- 当前 run 级缓存没有 TTL，且失败 payload 也可能被当成非 null 结果缓存。

用户决策：

- 取消“同一 URL 最多 2 次”的限制。
- 不增加“每个 run 最多真实 WebFetch 50 次”之类的全局预算。
- 保留“同一 URL 正在抓时，并发请求共享同一次抓取”。
- 保留“网络连续失败时熔断”。
- 新增 Java 端网页内容缓存，缓存时间为几分钟。

已确认补充决策：

- 缓存是进程级 Guava 缓存，但不引入 Redis。
- 缓存层只做轻量公网判断：`OutboundUrlGuard.isBlockedHostForDisplay()`；不调用 `validateHttpUrl()`，不改变现有 WebFetch 对 `localhost`/裸主机名的请求行为。
- `finalUrl` 第一版写别名缓存，但只有合法公网 `finalUrl` 才写，且不递归抓取 finalUrl。
- 缓存命中仍调用小模型结合 prompt 抽取，不缓存 prompt 抽取结果。
- `durationMs` 保持“入口到抽取完成”的总耗时语义，不新增 `fetchDurationMs`。
- 第一版缓存容量确认使用 `maximumSize(500)`，不引入 `maximumWeight`。
- 新增测试放 domain 模块；若实际 surefire 配置跑不到，再移到 app 模块。
- 不清理也不修改 `GuavaConfig.cache()` 这个 3 秒 Bean；它不是本次改动造成的孤立项。

## 2. 目标

### 2.1 业务目标

1. 同一个 URL 在缓存有效期内被重复请求时，不再重复调用 Python WebFetch。
2. 缓存命中不再受任何 URL 次数限制或网络熔断影响。
3. 多个 Agent 并发抓取同一个 URL 时，只发生一次真实抓取。
4. 网络基础设施连续失败时仍然熔断，避免 Agent 在代理/网络故障时反复消耗预算。
5. 彻底移除“同一 URL 已达到抓取上限”的提示。

### 2.2 成功标准

- 同一 URL 第二次请求命中缓存时，`WebFetchTool` 不调用 Python。
- 两个线程同时请求同一 URL 时，Python 只被调用一次。
- 缓存命中时，即使网络熔断已打开，也能正常返回缓存内容并继续 prompt 抽取。
- 缓存未命中且网络熔断打开时，才返回熔断失败。
- 成功网页内容缓存 10 分钟后过期。
- 401/403/429/5xx/超时/代理错误不进入网页内容缓存。
- 代码中不再出现 `url_attempt_limit` 和 `MAX_WEB_FETCH_ATTEMPTS_PER_URL`。
- 不新增 WebFetch 专用全局预算。

## 3. 非目标

本计划不做以下事情：

- 不缓存 prompt 抽取后的模型答案。
- 不引入 Redis 或其他跨进程缓存。
- 不修改 Python WebFetch 的抓取逻辑。
- 不新增 WebFetch 专用全局请求预算。
- 不改评测系统已有的 `RunBudget`。
- 不缓存需要登录、权限、验证码或实时性极强的页面结果。
- 不缓存 prompt 抽取后的模型答案。
- 不修改 `Cute-agent-app/src/main/java/org/wwz/ai/config/GuavaConfig.java` 中现有的 `cache()` Bean。

## 4. 核心设计

### 4.1 总体链路

```text
WebFetch(url, prompt)
  ↓
规范化 URL
  ↓
查 Java 网页内容缓存
  ↓ 命中
直接使用缓存正文 → 调小模型 + prompt 抽取
  ↓ 未命中
Guava 按 URL 并发去重
  ↓
检查网络熔断
  ↓ 正常
调用 Python WebFetch
  ↓ 成功
写入网页内容缓存 → 重置网络失败计数 → 调小模型 + prompt 抽取
```

关键原则：

> 缓存命中路径不访问网络，不进入访问策略，不计数，不被熔断。

### 4.2 缓存位置

新增 domain 层 Guava 缓存：

```text
Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/WebFetchPageCache.java
```

不直接使用 `Cute-agent-app/src/main/java/org/wwz/ai/config/GuavaConfig.java` 里的 Bean，原因：

- `WebFetchTool` 当前通过 `new WebFetchTool()` 创建，不走 Spring 注入。
- `WebFetchTool` 位于 domain 模块。
- 现有 `ToolDefinitionCache` 也是 domain 层静态 Guava 缓存，风格一致。

### 4.3 缓存 Key

使用规范化 URL 作为 key：

- scheme 转小写。
- host 转小写。
- 去掉 `#fragment`。
- 保留 path。
- 保留 query。
- 保留显式端口。
- 不排序 query 参数，避免破坏签名类 URL。

示例：

```text
https://Example.com/a#top  ->  https://example.com/a
https://example.com/a?x=1  ->  https://example.com/a?x=1
https://example.com/a?x=2  ->  https://example.com/a?x=2
```

### 4.3.1 缓存准入判断

写入缓存前，使用 `OutboundUrlGuard.isBlockedHostForDisplay()` 做轻量判断：

- `localhost`、`.local`、`.internal`、单段主机名、内网 IP 字面量等不进入共享缓存。
- 该判断不做 DNS，不调用 `OutboundUrlGuard.validateHttpUrl()`。
- 本次不改 `WebFetchTool.validateUrl()`，因此 `localhost`/裸主机名仍可按现有逻辑请求，只是不写入进程级共享缓存。

### 4.4 缓存 Value

缓存完整网页抓取结果，而不是只缓存字符串：

```java
record FetchedPageSnapshot(
        String finalUrl,
        int statusCode,
        String statusText,
        String content,
        String contentFormat,
        String contentSource,
        int wordCount,
        JSONObject metadata,
        long cachedAt
)
```

如果 Python 返回了 `finalUrl`，第一版会把两个 key 都指向同一份缓存：

```text
原始 URL    -> snapshot
finalUrl   -> snapshot
```

限制：

- 只有 `finalUrl` 通过 `OutboundUrlGuard.isBlockedHostForDisplay()` 的公网判断时才写别名。
- 不递归抓取 `finalUrl`，只是复用本次已经抓到的 snapshot。

### 4.5 缓存策略

| 场景 | 是否缓存 | TTL | 说明 |
|---|---:|---:|---|
| 200 且正文非空 | 是 | 10 分钟 | 主要缓存对象 |
| 重定向后的 finalUrl | 是 | 10 分钟 | 与原 URL 共享 snapshot |
| 404 / 410 | 暂不缓存 | - | 第一版保守处理 |
| 401 / 403 | 否 | - | 权限状态可能变化 |
| 429 | 否 | - | 限流状态会变化 |
| 5xx | 否 | - | 临时故障 |
| 超时 / 代理错误 | 否 | - | 临时故障 |
| prompt 抽取结果 | 否 | - | 不同 prompt 应独立抽取 |

第一版只缓存成功网页正文。

### 4.6 Guava 配置

第一版建议：

```java
Cache<String, FetchedPageSnapshot> CACHE = CacheBuilder.newBuilder()
        .maximumSize(500)
        .expireAfterWrite(10, TimeUnit.MINUTES)
        .recordStats()
        .build();
```

第一版确认使用 `maximumSize(500)`，不引入 `maximumWeight + weigher`。如果后续发现大页面占用内存明显，再单独调整。

### 4.7 prompt 抽取与耗时语义

- 缓存命中只代表网页正文复用，不代表模型答案复用。
- 缓存命中后仍调用小模型，把缓存正文与本次 prompt 结合抽取。
- `durationMs` 保持现有语义：从 `WebFetchTool.execute()` 入口到 prompt 抽取完成的总耗时。
- 第一版不新增 `fetchDurationMs` 或单独的缓存命中耗时字段。

## 5. 访问策略调整

### 5.1 `ToolAccessPolicy` 需要删除的内容

删除：

- `MAX_WEB_FETCH_ATTEMPTS_PER_URL`
- `webFetchAttempts`
- `webFetchResults`
- `webFetchLocks`
- `loadWebFetchResult()`
- `hasWebFetchResult()`
- `getWebFetchAttemptCount()`
- `WebFetchResult`
- `ThrowingSupplier`
- `CachedWebFetchResult`

删除后，不再有：

```text
同一 URL 已达到抓取上限
```

### 5.2 `ToolAccessPolicy` 保留的内容

保留：

- `NETWORK_CIRCUIT_FAILURE_THRESHOLD`
- `consecutiveNetworkFailures`
- `webFetchCircuitReason`
- `recordWebFetchSuccess()`
- `recordWebFetchFailure(boolean networkFailure)`
- `isWebFetchCircuitOpen()`
- `getConsecutiveNetworkFailures()`

`beforeWebFetch()` 只做一件事：判断网络熔断是否打开。

如果熔断未打开，直接允许真实抓取。

如果熔断打开，返回：

```text
WebFetch 网络链路已连续失败，禁止继续抓网页。请停止外联，改用本地工作区信息或基于已有证据收尾。
```

### 5.3 不新增全局预算

明确不新增以下逻辑：

- 每个 run 最多真实 WebFetch N 次。
- 每个 URL 最多 WebFetch N 次。
- 每个 Agent 最多 WebFetch N 次。

防止模型死循环继续由已有 `maxSteps`、超时和上层任务预算负责，而不是在 WebFetch 里再做一套专用预算。

## 6. 并发去重设计

并发去重交给 Guava `Cache.get(key, loader)`：

- 同一个 key 只有一个线程执行 loader。
- 其他线程等待同一个结果。
- loader 抛异常时不写缓存。

注意：

- loader 只能返回成功抓取结果。
- 失败不能作为普通 value 返回，否则可能被 Guava 缓存。
- 失败应通过异常抛出，由 `WebFetchTool` 统一转成 `ToolResultPayload.failureFrom(...)`。

建议引入一个包内异常，例如：

```java
WebFetchPageFetchException
```

它携带原有失败 detail，避免丢失 status、errorCode、stage、failureClass、retryable 等结构化信息。

## 7. 代码改动清单

### 7.1 新增

```text
Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/WebFetchPageCache.java
```

职责：

- 规范化 URL key。
- Guava 缓存 `FetchedPageSnapshot`。
- 提供 `getOrFetch(url, loader)` 或等价方法。
- 提供 `getIfPresent(url)`、`putSnapshot(url, snapshot)` 供测试和特殊情况使用。

### 7.2 修改

```text
Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/access/ToolAccessPolicy.java
```

改为只保留网络熔断。

```text
Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/WebFetchTool.java
```

改为：

1. 先查 `WebFetchPageCache`。
2. 命中直接进入 prompt 抽取。
3. 未命中时通过 cache loader 执行真实抓取。
4. loader 内部先检查网络熔断。
5. 成功后写缓存并 `recordWebFetchSuccess()`。
6. 失败不写缓存，并按原逻辑返回结构化失败 payload。
7. 成功 payload 增加或保留 `fromCache` 字段，便于观测。

### 7.3 测试调整

```text
Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ToolAccessPolicyTest.java
```

删除/改写与同 URL 次数上限相关的测试：

- `sameWebFetchUrlIsLimitedToTwoAttempts`
- `circuitOpenKeepsTheAttemptCountForTheSameUrl`
- `differentPortsUseIndependentAttemptBuckets`

保留/加强网络熔断测试：

- 连续网络失败后熔断打开。
- 成功后熔断关闭。
- 非网络失败打断连续失败链。

新增/调整测试（实际因 app 模块存在无关测试编译错误，全部落在 domain 模块）：

```text
Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ToolAccessPolicyTest.java
Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/WebFetchPageCacheTest.java
Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/WebFetchStructuredResultTest.java
```

覆盖：

- 缓存命中。
- 并发同 key 只加载一次。
- fragment 归一化。
- query 不同不互相命中。
- loader 失败不缓存。
- TTL 过期后重新加载。
- 内网/localhost 字面量不进入缓存。
- 合法公网 `finalUrl` 写别名，非法 `finalUrl` 不写别名。

修改：

```text
Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/WebFetchTool.java
```

增加：

- 同一 URL 第二次调用不再触发 Python HTTP。
- 缓存命中时 `fromCache=true`。
- 网络熔断打开时缓存命中仍可用。
- 熔断打开但缓存未命中时仍拒绝。

## 8. 测试计划

### 8.1 单元测试

1. `ToolAccessPolicyTest`
   - 网络失败 2 次后熔断。
   - 成功重置熔断。
   - 非网络失败重置连续失败计数。
   - 熔断时 `beforeWebFetch` 拒绝。

2. `WebFetchPageCacheTest`
   - 同 URL 第二次命中缓存。
   - `#fragment` 不同命中同一缓存。
   - query 不同命中不同缓存。
   - 并发同 URL 只调用一次 loader。
   - loader 抛异常后不缓存。
   - 过期后重新加载。
   - 内网/localhost 字面量不进入缓存。
   - 合法公网 `finalUrl` 写别名，非法 `finalUrl` 不写别名。

3. `WebFetchStructuredResultTest`
   - 成功抓取后第二次命中缓存，不再请求 HTTP。
   - 缓存命中仍执行 prompt 抽取。
   - 403/timeout 不写缓存。
   - 熔断打开但缓存命中时仍返回成功结果。

### 8.2 验证命令

优先运行定向测试：

```powershell
mvn -q -pl Cute-agent-app -am '-DskipTests=false' '-Dsurefire.failIfNoSpecifiedTests=false' '-Dtest=ToolAccessPolicyTest,WebFetchStructuredResultTest' test
```

如果当前工作区已有无关测试编译错误，先只跑 domain 编译：

```powershell
mvn -q -pl Cute-agent-domain -am -DskipTests compile
```

再用 JUnitCore 或干净的 Maven 子模块环境跑新增测试。

## 9. 观测要求

成功 payload 增加：

```json
{
  "fromCache": true
}
```

缓存 miss 时为：

```json
{
  "fromCache": false
}
```

日志建议：

```text
WebFetch cache hit url={}
WebFetch cache miss url={}
WebFetch network circuit open url={}
```

不要在日志里打印完整网页正文。

## 10. 风险与处理

| 风险 | 处理 |
|---|---|
| 网页内容 10 分钟内过期，用户拿到旧内容 | 这是可接受权衡；必要时后续加刷新参数或手动失效接口 |
| 大页面占用内存 | 第一版用 `maximumSize(500)`；后续改 `maximumWeight` |
| 缓存命中绕过熔断导致用户以为网络正常 | payload 带 `fromCache=true`，日志明确 hit |
| 失败被 Guava 缓存 | loader 只返回成功 snapshot，失败必须抛异常 |
| 多进程部署时缓存不共享 | 第一版接受；后续如需跨进程再考虑 Redis |

## 11. 实施步骤

1. **简化访问策略**
   - 删除同 URL 计数与结果缓存。
   - `beforeWebFetch` 只保留网络熔断判断。
   - verify: `ToolAccessPolicyTest` 通过，且不再出现 `url_attempt_limit`。

2. **新增页面缓存**
   - 新建 `WebFetchPageCache`。
   - 定义 `FetchedPageSnapshot`。
   - 实现 URL 归一化和 Guava 缓存。
   - verify: `WebFetchPageCacheTest` 通过。

3. **接入 WebFetchTool**
   - 缓存命中直接抽取。
   - 缓存 miss 才检查熔断并调用 Python。
   - 失败不缓存，成功写缓存。
   - verify: `WebFetchStructuredResultTest` 通过。

4. **补充观测**
   - 成功 payload 写入 `fromCache`。
   - 增加 cache hit/miss 日志。
   - verify: 命中路径返回 `fromCache=true`。

5. **清理旧代码**
   - 删除 `ToolAccessPolicy` 里旧缓存和计数 API。
   - 删除“同一 URL 已达到抓取上限”提示。
   - verify: 全仓搜索不再出现 `MAX_WEB_FETCH_ATTEMPTS_PER_URL` 和 `url_attempt_limit`。

## 12. 最终验收

- [ ] 同一 URL 连续请求 3 次，第 2、3 次不调用 Python。
- [ ] 多个并发 Agent 同时请求同一 URL，Python 只调用一次。
- [ ] 缓存命中时网络熔断打开也不影响返回。
- [ ] 连续网络失败仍能触发熔断。
- [ ] 403/429/timeout 不进入缓存。
- [ ] `fromCache` 字段可区分命中与未命中。
- [ ] 代码中没有同 URL 次数上限。
- [ ] 代码中没有新增 WebFetch 全局预算。
