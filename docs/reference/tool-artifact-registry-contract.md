---
title: 工具产物注册表与去重身份契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: domain runtime artifact registry
source_zread:
supersedes:
superseded_by:
---

# 工具产物注册表与去重身份契约

## 适用范围

`ToolArtifactRegistry` 是单次请求运行期内“工具生成了哪些文件”的唯一可信来源。本文说明去重键、可见产物过滤和工具调用归属。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/artifact/ToolArtifactRegistry.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/artifact/ToolArtifactRegistryTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/artifact/ToolArtifactRegistryDedupeTest.java`
- 已知漂移：
  - `docs/architecture/workspace-and-artifacts.md` 负责产物总览，不展开注册表身份规则。

## 去重键

去重键由六个字段拼接：

- toolCallId
- toolName
- fileName
- relativePath
- fileUrl
- internalFlag

`relativePath` 是必要的：同名文件（如不同目录下的 `index.html`）在没有 URL 时不能互相吞掉。

重复登记时返回 `bindingsByKey` 中已有的同一个 `ToolArtifactBinding` 对象，不新增绑定。

## 查询语义

- `findBindingsByToolCallId()` 只返回 source 非空且 toolCallId 匹配的绑定；空 id 返回可变空列表。
- `listVisibleBindings()` 只返回非 internal 文件，内部中间产物不应进入用户可见文件卡。

## 关键不变量

- registry 是生成文件来源的唯一事实源。
- 同名不同路径文件必须共存。
- 重复登记返回同一实例，避免回放和终答解析看到不同对象。
- 内部文件不能泄漏到可见产物列表。
- 所有公开方法 synchronized，流式执行可能并发登记。

## 变更记录

- 2026-11-29：根据第 35 轮只读审计新增。
