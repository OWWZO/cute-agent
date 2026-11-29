---
title: Skill 包 Frontmatter 与脚本契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: skill frontmatter + scripts.yaml + safe yaml + writeback
source_zread:
supersedes:
superseded_by:
---

# Skill 包 Frontmatter 与脚本契约

## 它解决什么问题

本文说明 Skill 包的 frontmatter 如何解析、校验、写回，以及外部 `scripts.yaml` 如何做体积、alias 和 YAML 安全限制。

## 适用范围

- frontmatter 解析与降级。
- YAML 安全构造。
- 写回前字段校验。
- scripts.yaml 脚本发现。
- 威胁扫描与 prompt index。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillFrontMatterParser.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillFrontMatterWriter.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillFrontMatterValidator.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillScriptDiscoverer.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillPackageService.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillFrontMatterParserTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillFrontMatterWriterTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillScriptDiscovererSecurityTest.java`

## 字段 / 契约来源

`SkillFrontMatterParser` 是唯一解析入口，定义 BOM、栅栏、YAML 降级和安全构造规则。`SkillFrontMatterWriter` 负责 YAML 序列化，禁止字符串拼接。`SkillFrontMatterValidator` 在写回前校验字段。

`SkillScriptDiscoverer` 对外部 `scripts.yaml` 做大小和 alias 限制，并强制 SafeConstructor，避免 YAML 反序列化风险。

## 默认值与不变量

- 解析只允许走统一 parser。
- YAML 写回必须用 serializer，不能拼接字符串。
- 写回前必须校验字段。
- 外部 scripts.yaml 不能无限大。
- alias 数量受限，YAML 构造必须安全。
- 威胁扫描和风险提示不能被 loader 绕过。

## 修改检查清单

- 是否新增 frontmatter 字段？
- 是否绕过 parser 或 validator？
- 是否改变 scripts.yaml 大小/alias 上限？
- 是否仍使用 SafeConstructor？
- 是否同步 skill 安全测试？
