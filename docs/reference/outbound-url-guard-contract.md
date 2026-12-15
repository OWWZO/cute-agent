---
title: 出站 URL 校验与 Pinned Fetch 安全契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-15
verified_commit: working-tree
scope: domain outbound security + infrastructure pinned fetch
source_zread:
supersedes:
superseded_by:
---

# 出站 URL 校验与 Pinned Fetch 安全契约

## 适用范围

`OutboundUrlGuard` 与 `PinnedHttpFetcher` 是服务端发起外部 HTTP 请求时的共用安全边界，覆盖技能包下载、桌面 URL 校验和外部资源访问。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/security/OutboundUrlGuard.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillPackageDownloadPort.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillPackageService.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/http/PinnedHttpFetcher.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/security/OutboundUrlGuardTest.java`
  - `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/http/OutboundUrlGuardPinnedFetchTest.java`
- 已知漂移：
  - `docs/architecture/auth-and-authorization.md` 只写“阻止 SSRF”的总原则。

## URL 阻断规则

拒绝：

- 非 http/https scheme。
- 带用户名或密码的 URL。
- 缺失 host、非规范 IPv4、八进制/十六进制/省略段写法。
- loopback、link-local、site-local/private、multicast、`0.0.0.0`、保留段。
- IPv6 ULA、IPv4-mapped、NAT64 内嵌 IPv4。
- metadata host、内部域名后缀、单段主机名。

展示态判定 `isBlockedHostForDisplay()` 不做 DNS，只拦字面量内网地址和特殊 host；真正请求前必须用 `validateHttpUrl()` 做 DNS 解析并 fail closed。

## Pinned Fetch

分层边界：`OutboundUrlGuard` 与 `SkillPackageDownloadPort` 留在 domain，OkHttp 与 IP 钉住实现
`PinnedHttpFetcher` 放在 infrastructure，由 Spring 注入 `SkillPackageService`；domain 不直接 import
`okhttp3`。`SkillPackageService` 在委派下载前先做 URL 语法与字面量内网 host 的轻量拒绝，下载器在真正
连接前再做 DNS 校验并固定解析结果，防止 DNS rebinding：

- 校验阶段解析得到固定地址。
- 连接阶段自定义 DNS 只返回该固定地址，不再重新解析域名。
- 连接超时 10 秒，总调用超时 60 秒。
- 逐跳处理重定向，每一跳都重新做 URL 校验。
- 响应体有 `maxBytes` 限制，超限拒绝。
- 禁止依赖 OkHttp 默认隐式重定向。

## 关键不变量

- 展示判断不能替代请求前校验。
- 校验和连接必须使用同一组解析地址。
- 重定向不是绕过校验的通道。
- DNS 解析失败必须 fail closed。
- 响应体必须有界。

## 变更记录

- 2026-11-29：根据第 34 轮只读审计新增。
- 2026-12-15：`PinnedHttpFetcher` 下沉到 infrastructure，domain 通过 `SkillPackageDownloadPort` 注入；恢复 DDD 导入守卫并通过全量测试。
