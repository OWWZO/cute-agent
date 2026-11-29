---
title: Skill 发现、提示索引与刷新缓存契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: skill registry snapshot + scan cache + prompt index
source_zread:
supersedes:
superseded_by:
---

# Skill 发现、提示索引与刷新缓存契约

## 它解决什么问题

现有 Skill 文档覆盖包写回和脚本执行，但不覆盖注册中心如何递归扫描、目录签名 / TTL 缓存如何避免重复扫描、快照如何原子发布，以及 prompt 索引在预算不足时如何降级。本文补齐这层决定“模型能看到哪些 Skill”的契约。

## 适用范围

- `DefaultSkillRegistry` 的发现与缓存。
- `SkillPromptIndexBuilder` 的 system prompt 短索引。
- `SkillRuntimeOptions` 的扫描、导入安全和索引预算配置。
- 管理端 reload 与安装后刷新。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/DefaultSkillRegistry.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillPromptIndexBuilder.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/skill/SkillRuntimeOptions.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/DefaultSkillRegistrySnapshotTest.java`
- 已知漂移：
  - `docs/reference/skill-package-frontmatter-and-script-contract.md` 覆盖 frontmatter 与写回，`docs/reference/skill-script-runtime-contract.md` 覆盖脚本执行，本文覆盖发现与索引。

## 快照发布

注册中心只缓存 metadata 和文件清单，不缓存 Skill 正文。一次扫描生成不可变 `SkillSnapshot`：

- `descriptors`：全量 descriptor 列表。
- `byId`：按稳定 id 索引。
- `byName`：同名 skill 的列表。
- `byUniqueName`：同名只保留第一个，用于列表和 prompt。

读者一次只捕获一个 snapshot 引用，不会看到新旧两代索引混搭。`refresh()` 强制全量重扫；`refreshIfStale()` 走缓存命中判断。

## 扫描缓存

缓存命中需要同时满足：

- `scanCacheTtlSeconds > 0`；默认 30 秒。
- 上次签名存在。
- 距离上次刷新未超过 TTL。
- 当前目录签名与上次一致。

签名由根路径最后修改时间、子项数量、递归扫描深度内的 `SKILL.md` 名称 / mtime / size 组成。目录读取异常会写入签名错误标记，避免静默命中旧缓存。

递归扫描默认关闭；开启后按 `maxScanDepth` 限制深度，并跳过 `SKILL_SCAN_EXCLUDED_DIRS` 中的目录。`recursiveScan=false` 时只扫一层，保持历史行为。

## 路径与查找

`resolveAllowedPath` 只接受 snapshot 中已注册 skill base path 下的路径，并经过 `SkillPathGuard.ensureUnderRoot`。find / resolve 支持：

1. 精确 id。
2. 相对路径（含 `/`）。
3. `source:name` 形式（含 `:` 且格式合法）。
4. 名称 / 唯一名称。

未找到时按契约抛错或返回空，不从外部目录临时加载。

## Prompt 索引

`SkillPromptIndexBuilder` 把短索引写入 system prompt，不把 `SKILL.md` 正文放进 tools[]。索引包含 `<available_skills>`，提示模型先 `skill_view` 加载正文、不确定时先 `skills_search`。

默认参数：

- 单条描述 80 字符。
- 总预算 6000 字符。
- 最多 200 个 skill。
- 第二档描述压缩到 40 字符。
- 搜索描述 300 字符。

三级降级：

1. 完整分类索引。
2. 单条描述缩短。
3. 分类整体压成“N 个 skill（用 skills_search 查询）”，保留分类名和数量，不静默丢 skill。

被会话级 disabled 的 skill 不进入索引。同名 skill 在分类内按名称去重。

## 关键不变量

- 读者只能看到完整快照，不能看到半新半旧索引。
- TTL 和目录签名必须同时命中才算缓存有效。
- 扫描路径不能越过注册根目录。
- 同名冲突有稳定取舍，prompt 不去重会误导模型。
- prompt 超预算时降级，不静默截断到不可用。
- skill 发现只给元数据，正文必须显式 `skill_view`。

## 修改检查清单

- 是否改变 snapshot 发布方式？
- 是否改变目录签名组成或 TTL？
- 是否改变递归 / 排除目录规则？
- 是否改变 id / path / source:name 查找优先级？
- 是否改变 prompt 预算或降级顺序？
- 是否同步 `DefaultSkillRegistrySnapshotTest`？

## 相关文档

- `docs/reference/skill-package-frontmatter-and-script-contract.md`
- `docs/reference/skill-script-runtime-contract.md`
- `docs/reference/session-capability-toggle.md`
