---
title: Skill 导入安全、信任等级与路径防护契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: domain skill import security
source_zread:
supersedes:
superseded_by:
---

# Skill 导入安全、信任等级与路径防护契约

## 适用范围

本文说明 Skill 包从导入到落盘的安全边界：威胁扫描、信任等级、扫描规则严重度、来源处置、路径逃逸防护和文件数量/体积上限。`docs/reference/skill-package-frontmatter-and-script-contract.md` 负责包格式，本文负责安全策略。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillThreatScanner.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillInstallPolicy.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillScanRules.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillPathGuard.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillMaterializer.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillThreatScannerTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillInstallPolicyTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillPathGuardTest.java`
- 已知漂移：
  - 包格式与 frontmatter 规范另见 `docs/reference/skill-package-frontmatter-and-script-contract.md`。

## 威胁扫描

`SkillThreatScanner` 对 Skill 包内容做静态扫描，`SkillScanRules` 定义危险模式与严重度。扫描器不能被 loader 绕过：任何导入来源进入 materializer 前都必须经过策略判定。

命中结果至少区分：

- 严重度：用于决定是否直接拒绝或降级信任。
- 命中位置与规则：用于给用户可读的安装反馈。
- 来源：用于后续信任等级与处置策略。

## 信任等级与安装策略

`SkillInstallPolicy` 根据扫描结果和 Skill 来源决定：

- 允许安装、提示后安装或拒绝安装。
- 是否降级为受限信任。
- 哪些脚本或文件类型不得执行。

信任不是“包里写了什么”自证，而是导入链路根据扫描与来源计算出来的。

## 路径防护

`SkillPathGuard` 负责：

- 拒绝符号链接逃逸。
- 拒绝绝对路径或 `..` 越过目标根目录。
- 对解压后的真实路径做规范化检查，不能只看归档里的名字。
- 限制文件数量与单文件/总文件体积，防止 zip bomb 类导入。

`SkillMaterializer` 按安全路径落盘，不能绕开 guard 直接写目标目录。

## 关键不变量

- 扫描是导入必经步骤，不能被任何 loader 或快捷路径绕过。
- 路径校验必须基于规范化后的真实落盘路径。
- 高严重度威胁不能通过信任提示“放行”。
- 文件数量与体积限制属于安全策略，不是体验优化。
- 外部来源 Skill 默认低信任。

## 变更记录

- 2026-11-29：根据第 32 轮只读审计新增。
