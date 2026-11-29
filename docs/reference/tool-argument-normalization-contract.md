---
title: 工具入参归一化安全契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: domain tool argument parsing
source_zread:
supersedes:
superseded_by:
---

# 工具入参归一化安全契约

## 适用范围

模型 function calling 的 `input` 形态不稳定，`ToolArgs` 负责把它统一成工具可消费的只读参数表，并阻止 JSON 反序列化进入危险路径。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolArgs.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ToolArgsSecurityTest.java`
- 已知漂移：
  - 过去这些约束只体现在测试注释中。

## 归一化契约

- 最终统一为 `Map<String, Object>`。
- 返回只读 map，工具执行期不能修改入参。
- 字符串 JSON 使用 fastjson safeMode，显式关闭 autoType。
- `@type` 不能触发任意类实例化。
- `mapStrict` 不允许把普通字符串误当参数表。

## 关键不变量

- 模型传入的 input 永远是不可信输入。
- JSON 字符串解析必须走 safeMode。
- 参数表只读，避免工具间串改。
- 字符串与 map 形态必须严格区分。

## 变更记录

- 2026-11-29：根据第 34 轮只读审计新增。
