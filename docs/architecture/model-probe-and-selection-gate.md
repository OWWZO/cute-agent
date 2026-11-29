---
title: Responses 模型探测与选择门禁
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: model config + responses probe + selection gate
source_zread:
supersedes:
superseded_by:
---

# Responses 模型探测与选择门禁

## 它解决什么问题

本文说明 Responses 协议的探测状态由谁写、普通 CRUD 如何保留或清空、`apiId` / `modelId` 改变时为何失效，以及为什么 `NOT_REQUIRED` 不能解锁 Responses。

## 当前系统怎么做

`ModelConfigApplicationService` 管理模型配置与探测状态，`ResponsesProbePolicy` 定义协议选择和门禁。只有 probe 状态为 PASSED 且配置未发生变化时，Responses 才可选择。

## 模块边界

- `case/.../catalog/model/ModelConfigApplicationService.java`
- `domain/.../agent/catalog/model/ResponsesProbePolicy.java`
- `docs/architecture/catalog-and-admin.md`：管理后台入口。

## 主调用链

1. 管理员配置模型和 API。
2. 系统按策略执行 Responses probe。
3. probe PASSED 写入模型配置。
4. 运行时按策略和状态选择 Responses 协议。
5. `apiId` 或 `modelId` 变化时清空旧状态。

## 关键不变量

- `NOT_REQUIRED` 不等于 PASSED，不能解锁 Responses。
- apiId 或 modelId 变化后旧 probe 失效。
- 普通 CRUD 不能无意保留过期 PASSED。
- 探测状态由服务端写，不由前端信任。
- 选择门禁必须在模型调用前生效。

## 已知偏差

- README/RFC 只写“需要 probe PASSED”，没有写 CRUD 与失效规则。

## 相关决策

- 探测状态与模型配置绑定。
- 门禁策略放在 domain，管理用例负责写入。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/catalog/model/ModelConfigApplicationService.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/catalog/model/ResponsesProbePolicy.java`
- 保护测试：
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/catalog/model/ModelConfigApplicationServiceTest.java`
- 修改检查清单：
  - 是否改变 probe 状态语义？
  - 是否在 apiId/modelId 变化时清空状态？
  - 是否让 NOT_REQUIRED 误解锁 Responses？
  - 是否同步管理页字段？
