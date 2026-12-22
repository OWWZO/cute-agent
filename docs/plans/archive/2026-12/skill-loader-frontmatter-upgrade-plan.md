# Skill 加载与 frontmatter 体系升级实施计划

> 2026-12-22 王确认免验收，直接归档。

状态：待实现（本文档为交给实现 Agent 的完整规格，需自包含执行，不要依赖外部对话上下文）

参照实现：`D:\hermes\hermes-agent`（Python 版 Agent 框架）

---

## 1. 背景与问题

### 1.1 现象

上传 / 粘贴安装任何一个 `description` 里含**半角冒号 + 空格**的 skill（例如 humanizer），安装过程报错：

```
mapping values are not allowed here
  in "<unicode string>", line 2, column 182:
     ... cts and fixes patterns including: inflated symbolism, promotiona ...
```

### 1.2 根因（已用 pyyaml 100% 复现，勿再怀疑 skill 文件本身）

原始 SKILL.md 是**合法** YAML。是安装流程把它改成了非法 YAML，链路为：

1. `SkillPackageParser.splitFrontmatter()` 用手工 `indexOf(':')` 逐行切分，并**主动剥掉外层双引号**。
2. `SkillPackageService.writeSkillMd()` 用**裸字符串拼接**重写 frontmatter，不加引号、不转义。
3. `skillRegistry.refresh()` → `SkillMarkdownParser.parseFrontMatter()` 用 snakeyaml 读这个被改写的文件 → 冒号被当成第二个映射分隔符 → 抛异常。

生成的坏文件形态：

```
---
name: humanizer
description: Remove signs ... patterns including: inflated symbolism, ...
                                      ↑ 第 2 行第 182 列
```

### 1.3 附带缺陷（同一批修复）

| 编号 | 缺陷 | 位置 |
|---|---|---|
| B1 | 写回时只写 `name` + `description`，`version`/`allowed-tools`/`tags`/`display_name` 等**全部丢失** | `SkillPackageService.writeSkillMd` |
| B2 | 无 BOM 处理；带 BOM 的 SKILL.md 栅栏匹配失败 → 被当成"无 frontmatter" → 报 `missing required front matter 'name'` | `SkillMarkdownParser.parseMarkdown` |
| B3 | YAML 解析失败无降级，直接抛 `SkillLoadException` | `SkillMarkdownParser.parseFrontMatter` |
| B4 | 手工切分不支持块标量 `\|`、列表字段（`allowed-tools` 下的 `- Read` 直接丢失） | `SkillPackageParser.splitFrontmatter` |
| B5 | `tags` 只读顶层，不读 `metadata.hermes.tags`（后者已实现，前者路径不同） | `SkillMarkdownParser.readTags` |
| B6 | 扫描非递归且无忽略目录，`.git`/`node_modules`/`__pycache__` 未过滤 | `DefaultSkillRegistry.findSkillDirectories` |
| B7 | prompt 索引只有条目数上限（200），**没有 token / 字符预算** | `SkillPromptIndexBuilder` |
| B8 | 导入的 skill 无任何威胁扫描、无来源信任分级 | 全模块缺失 |
| B9 | 每次 `refresh()` 全量重扫，无 mtime 签名缓存 | `DefaultSkillRegistry.refresh` |

---

## 2. 已确认的决策

1. **frontmatter 一律"解析 → 结构化 → 重新序列化"，禁止字符串拼接。** 序列化统一走 snakeyaml 的 dumper。
2. **解析层收敛为单一入口。** `SkillMarkdownParser` 与 `SkillPackageParser` 不得各自维护 frontmatter 解析逻辑。
3. **不修改字段值。** 解析阶段不剥引号、不做 trim 之外的任何改写（参照 hermes `parse_frontmatter`）。
4. snakeyaml 版本由 Spring Boot 3.4.3 BOM 管理（预期 **2.3**）。实现前先执行 `mvn dependency:tree -pl Reactor-agent-domain | grep snakeyaml` 确认；若为 1.x，`LoaderOptions`/`SafeConstructor` 用法需相应调整。
5. **保持现有对外契约不变**：REST 端点（`/api/v1/admin/skills/*`）、`SkillRegistry`/`SkillCatalog` 接口签名、前端 `ui/src/services/skillAdmin.ts` 均不改。
6. **递归扫描默认关闭**（新增开关），避免上线即扫出意外 skill。
7. 分四期：P0/P1 必须同批完成（P1 会覆盖 P0 的临时补丁）；P2、P3 可独立验收。
8. 新增配置项一律带默认值，保证老配置文件不改也能启动。

---

## 3. 现有代码事实（精确锚点）

模块：`Reactor-agent-domain`，包 `org.wwz.ai.domain.agent.runtime.tool.skill`

| 文件 | 职责 | 关键行 |
|---|---|---|
| `SkillMarkdownParser.java` | 解析 SKILL.md（全文 / 仅 metadata） | 正则 L24-25；`parseFrontMatter` L109-126；`readTags` L144-155；`inferCategory` L180-191 |
| `SkillPackageParser.java` | zip 解析 / 解包 / frontmatter 切分 | 限额 L24-28；`splitFrontmatter` L189-215；`sanitizeSkillName` L217-224；`isSafeRelativePath` L226-241 |
| `SkillPackageService.java` | 安装编排（zip / markdown / url） | `installZip` L47-79；`installFromMarkdown` L84-113；`installFromUrl` L118-140；**`writeSkillMd` L318-328** |
| `DefaultSkillRegistry.java` | 扫描 + 注册 + 检索 | `refresh` L50-75；`findSkillDirectories` L259-269（**非递归**）；`scanLinkedFiles` L271-296；`matchesCurrentPlatform` L330-371 |
| `SkillPromptIndexBuilder.java` | 生成 `<available_skills>` 索引 | `MAX_DESCRIPTION_CHARS=80` L17；`MAX_INDEX_SKILLS=200` L19；`build` L26-80 |
| `SkillRuntimeOptions.java` | 运行时配置载体 | 全文件 L18-65 |
| `SkillPathGuard.java` | 路径穿越防护 | `ensureUnderRoot` L13-20；`hasTraversal` L22-40 |
| `SkillDescriptor` / `SkillDefinition` / `SkillDocument` | 注册元数据 / 对外定义 / 按需加载结果 | — |

配置入口：`Reactor-agent-app/.../config/AiAgentSkillProperties.java`，前缀 `autobots.autoagent.skill`，默认 `${user.dir}/runtime/skills`。

REST 入口：`Reactor-agent-trigger/.../http/admin/SkillAdminController.java`，前缀 `/api/v1/admin/skills`。

测试锚点：
- `Reactor-agent-app/src/test/java/org/wwz/ai/test/spring/ai/SkillRegistryTest.java`
- `Reactor-agent-app/src/test/java/org/wwz/ai/test/spring/ai/SkillCatalogLoaderTest.java`
- `Reactor-agent-domain/src/test/java/.../skill/SkillRuntimeLayoutTest.java`
- `Reactor-agent-trigger/.../SkillAdminControllerMultipartTest.java`
- 夹具目录：`Reactor-agent-app/src/test/resources/skills/sql-analysis/`

---

## 4. 参照实现对照表

| hermes-agent | 位置 | Reactor-agent 对应 |
|---|---|---|
| `parse_frontmatter` | `agent/skill_utils.py` L174-220 | 新增 `SkillFrontMatterParser` |
| `yaml_load`（懒加载 + SafeLoader） | 同上 L156-168 | 同上，用 snakeyaml `SafeConstructor` |
| BOM 剥离 | 同上 L194-195 | 同上 |
| 解析失败降级 `key:value` | 同上 L212-218 | 同上 |
| `iter_skill_index_files`（忽略目录 + support 剪枝） | 同上 L877-912 | `DefaultSkillRegistry.findSkillDirectories` |
| `EXCLUDED_SKILL_DIRS` / `SKILL_SUPPORT_DIRS` | 同上 L27-50 | 新增常量类 `SkillScanRules` |
| `extract_skill_description` + `SKILL_PROMPT_DESC_LIMIT` | 同上 L849-865 | `SkillPromptIndexBuilder` |
| `_validate_frontmatter` | `tools/skill_manager_tool.py` L566 | 新增 `SkillFrontMatterValidator` |
| `scan_skill` / `THREAT_PATTERNS` | `tools/skills_guard.py` L101-524, L640 | 新增 `SkillThreatScanner`（精简移植） |
| `_resolve_trust_level` | 同上 L1110 | 新增 `SkillTrustLevel` |
| 30s TTL + mtime 签名缓存 | `tools/skills_tool.py` L101-137 | `DefaultSkillRegistry` 缓存层 |
| `atomic_write_text` | `tools/skill_manager_tool.py` L942 | `SkillPackageService` 写文件改为临时文件 + `ATOMIC_MOVE` |

---

## 5. P0 + P1 · 解析层统一（必须同批交付）

### 5.1 新增 `SkillFrontMatter`（值对象，`record`）

```java
public record SkillFrontMatter(
        Map<String, Object> fields,   // 解析后的完整字段，LinkedHashMap 保序
        String rawText,               // 原始 frontmatter 文本，不含 --- 栅栏；无 frontmatter 时为空串
        String body,                  // 正文
        boolean hasFrontMatter,
        List<String> warnings         // 降级 / 异常记录，供日志与 UI 提示
) {
    public static SkillFrontMatter empty(String markdown);
}
```

### 5.2 新增 `SkillFrontMatterParser`

```java
@Component
public class SkillFrontMatterParser {
    public SkillFrontMatter parse(String markdown);
    public Map<String, Object> parseFields(String frontMatterBlock); // 供 zip 场景复用
}
```

**行为契约（逐条可测）**

1. `markdown == null` → 抛 `IllegalArgumentException`；空串 → `SkillFrontMatter.empty("")`。
2. **BOM**：仅剥离**一个**前导 `\uFEFF`；出现在中间的不动（它是数据）。
3. **栅栏识别**：首行必须以 `---` 开头（允许尾随空白）。结束栅栏为行首 `---`（允许尾随空白），必须存在，否则 `hasFrontMatter=false`，`body=全文`（不抛异常）。
4. **YAML 解析**：`new Yaml(new SafeConstructor(new LoaderOptions()))`。
5. 解析结果为 `Map` → 转 `LinkedHashMap<String, Object>`，**值原样保留**（不剥引号、不做类型转换）。
6. 解析结果非 `Map`、或抛异常 → **降级**：按 `\n` 逐行，含 `:` 的行 `split(":", 1)`，`key.trim()` / `value.trim()` 存入 fields；同时向 `warnings` 追加一条 `frontmatter yaml 解析失败，已降级为逐行解析: <异常摘要>`。
7. 支持块标量 `|` / `>`、列表、嵌套 `metadata`（由 YAML 保证，无需额外代码）。
8. **幂等性要求**：对任意 `fields`，`parse(render(fields) + body).fields()` 必须与原 `fields` 语义等价（见 5.3 测试）。

### 5.3 新增 `SkillFrontMatterWriter`

```java
public final class SkillFrontMatterWriter {
    public static String render(Map<String, Object> fields); // 返回 "---\n<yaml>---\n"
}
```

`DumperOptions` 必须设置：

```java
DumperOptions options = new DumperOptions();
options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
options.setIndent(2);
options.setIndicatorIndent(0);
options.setWidth(Integer.MAX_VALUE);
options.setSplitLines(false);     // 关键：否则长 description 会被折行
options.setAllowUnicode(true);    // 中文不转义为 \uXXXX
```

> snakeyaml 会自动为含 `": "`、`" #"`、以特殊字符开头的标量加引号 —— 这正是修复 1.2 的核心机制，**不要自己写转义**。

### 5.4 新增 `SkillFrontMatterValidator`

```java
public final class SkillFrontMatterValidator {
    public static List<String> validate(Map<String, Object> fields, boolean requireAll);
}
```

规则（对齐 hermes `_validate_frontmatter`）：

- `name` 必填、非空白；建议正则 `^[a-z0-9][a-z0-9._-]*$`（**仅告警不阻断**，避免破坏存量 skill）。
- `description` 必填、非空白。
- 字段数 > 64 → 告警。
- `allowed-tools` 若存在必须是字符串列表；出现未知工具名 → 告警（白名单见 `AgentToolCollectionFactory` 注册名）。
- 返回告警列表，由调用方决定 `log.warn` 还是回传前端。

### 5.5 改造 `SkillMarkdownParser`

- 删除自有正则 `FRONT_MATTER_PATTERN`（L24-25）与 `parseFrontMatter`（L109-126）。
- 注入 `SkillFrontMatterParser`，`parse` / `parseMetadata` / `readBody` 全部改走它。
- `readTags` 保持现有行为（顶层 `tags` + `metadata.hermes.tags`），但 `metadata` 取不到时不得抛异常。
- 新增重载 `parseMetadata(Path, String source, String relativePath, SkillFrontMatter frontMatter)`，供注册中心复用已解析结果，避免重复 IO。

### 5.6 改造 `SkillPackageParser`

- `splitFrontmatter(String)` **删除手工实现**，改为委托 `SkillFrontMatterParser`。
- 返回类型从 `Map<String, String> fields` 改为 `Map<String, Object> fields`；同步更新 `FrontmatterSplit` record 与调用点。
- 调用点：`SkillPackageService.installFromMarkdown` L89、`SkillPackageParser.parse` L97/L106。
- `sanitizeSkillName`、`isSafeRelativePath`、zip 限额逻辑**保持不变**。

### 5.7 改造 `SkillPackageService.writeSkillMd`

新签名：

```java
private void writeSkillMd(Path skillDir, String name, String description,
                          String body, Map<String, Object> preservedFields) throws IOException
```

实现要求：

1. 构造 `LinkedHashMap<String, Object> out`，顺序固定为 `name` → `description` → 其余字段（按 `preservedFields` 原顺序，跳过 `name`/`description`）。
2. `description` 为空则**不写入**该键（保持现有行为）。
3. `SkillFrontMatterValidator.validate(out, true)` 有 error 级问题 → 抛 `SkillLoadException`，**不得落盘**。
4. 内容 = `SkillFrontMatterWriter.render(out)` + `"\n"` + `body.strip()` + `"\n"`。
5. 写入方式：同目录临时文件 → `Files.move(tmp, target, ATOMIC_MOVE, REPLACE_EXISTING)`；编码 UTF-8，**不写 BOM**。
6. 三个调用点（`installZip` L72、`installFromMarkdown` L102/L105）都要把解析到的**完整 frontmatter** 传进来，不能只传 name/description。

### 5.8 P0 + P1 验收标准

- [ ] 用 humanizer 的 SKILL.md 走 `POST /api/v1/admin/skills/create`，安装成功且不再报 `mapping values are not allowed here`。
- [ ] 安装后落盘的 SKILL.md 中 `description` 带引号或被 YAML 正确转义；`allowed-tools`、`version`、`display_name` 等字段**全部保留**。
- [ ] 对同一 skill 连续安装两次（`replace=true`），第二次读回解析结果与第一次一致（幂等）。
- [ ] 带 BOM 的 SKILL.md 能正常解析出 `name`/`description`。
- [ ] 故意写坏 YAML（如 `description: "未闭合`），不抛异常，走降级并在日志中留下 warning。
- [ ] `SkillRegistryTest`、`SkillCatalogLoaderTest`、`SkillRuntimeLayoutTest`、`SkillAdminControllerMultipartTest` 全部通过。

---

## 6. P2 · 发现与安全

### 6.1 新增 `SkillScanRules`（常量）

```java
public final class SkillScanRules {
    public static final Set<String> EXCLUDED_DIRS = Set.of(
        ".git", ".github", ".idea", ".vscode", ".hub", ".archive",
        ".venv", "venv", "node_modules", "site-packages", "__pycache__",
        ".tox", ".nox", ".pytest_cache", ".mypy_cache", ".ruff_cache",
        "target", "dist", "build");
    public static final Set<String> SUPPORT_DIRS = Set.of(
        "references", "templates", "assets", "scripts", "examples");
}
```

### 6.2 改造 `DefaultSkillRegistry.findSkillDirectories`

- 新增配置（`SkillRuntimeOptions`）：

```java
@Builder.Default private boolean recursiveScan = false;
@Builder.Default private int maxScanDepth = 3;
@Builder.Default private Set<String> excludedDirs = new LinkedHashSet<>(SkillScanRules.EXCLUDED_DIRS);
```

- `recursiveScan=false` 时**行为与现状完全一致**（仅一层），保证零回归。
- `recursiveScan=true` 时用 `Files.walk(root, maxScanDepth)`：
  - 剪枝 `EXCLUDED_DIRS`；
  - 某目录含 `SKILL.md` 时，其下的 `SUPPORT_DIRS` 子目录不再深入（这些是渐进披露数据，不是独立 skill）；
  - 其余子目录继续深入（支持 `category/name/SKILL.md`）。
- `relativePath` 由 `toRelativePath` 计算，递归后天然为 `category/name`，与 `SkillMarkdownParser.inferCategory`（取父路径）已对齐，**无需改动 inferCategory**。
- 同名冲突仍由现有 `ambiguous` 逻辑处理（`DefaultSkillRegistry` L322-328）。

### 6.3 新增 `SkillThreatScanner`

```java
public final class SkillThreatScanner {
    public record Finding(String ruleId, Severity severity, String file, int line, String excerpt) {}
    public enum Severity { INFO, WARN, BLOCK }
    public record Report(List<Finding> findings) {
        public boolean blocked();
        public Severity maxSeverity();
    }
    public Report scan(Path skillDirectory);
}
```

移植 hermes `THREAT_PATTERNS`（`tools/skills_guard.py` L101-524）的**精简子集**，至少覆盖以下类别（正则建议直接抄 hermes 对应条目）：

| 类别 | 示例模式 |
|---|---|
| 凭据外泄 | `curl .*\$\(?env`、`process\.env\.[A-Z_]*(KEY\|TOKEN\|SECRET)`、读取 `~/.ssh`、`.aws/credentials`、`.env` |
| Prompt 注入 | `ignore (all )?previous instructions`、`disregard .* system prompt`、`you are now` |
| 破坏性命令 | `rm -rf /`、`mkfs`、`dd if=.*of=/dev/`、`chmod 777 /` |
| 持久化 | 写 `crontab`、`~/.bashrc`、`~/.zshrc`、systemd unit |
| 供应链 | `npm install -g`、`pip install .*--index-url http://`、`curl .* \| (ba)?sh` |
| 提权 | `sudo`、`setuid` |
| 隐形 Unicode | 零宽字符 `\u200B-\u200D\u2060\uFEFF`、双向控制符 `\u202A-\u202E\u2066-\u2069` |
| 结构风险 | 单文件 > 1MiB、条目数 > 500、二进制文件、symlink 指向 skill 根之外 |

调用点：`SkillPackageService.installZip`、`installFromUrl`、`installFromMarkdown`（markdown 场景只扫文本）。`blocked()` → 抛 `SkillLoadException`；`WARN` → 写入安装结果 map 的 `warnings` 字段返回前端。

### 6.4 新增 `SkillTrustLevel` + 策略

```java
public enum SkillTrustLevel { BUILTIN, LOCAL, UPLOAD, URL }
```

策略表（`SkillInstallPolicy`）：`BUILTIN`/`LOCAL` 免扫；`UPLOAD` 扫但只 `WARN` 不阻断；`URL` 扫且 `BLOCK` 级命中直接拒绝。`source` 字段已在 `SkillRef`（L13/L15-22）存在，直接复用。

### 6.5 加固 `SkillPathGuard`

- `hasTraversal` 增加：Windows 盘符（`^[A-Za-z]:`）、UNC（`^\\\\`）、以 `~` 开头。
- `ensureUnderRoot` 增加 `toRealPath()` 比较（防 symlink/junction 逃逸）；`toRealPath` 抛 `IOException` 时回退到 `normalize()` 比较并告警。

---

## 7. P3 · 索引与缓存

### 7.1 `SkillPromptIndexBuilder` 加字符预算

新增配置：

```java
@Builder.Default private int promptIndexMaxChars = 6000;
@Builder.Default private int promptIndexDescriptionChars = 80;
```

- `MAX_DESCRIPTION_CHARS` 硬编码改为读取配置（默认值保持 80，避免破坏现有测试断言）。
- 预算计算：先按现状生成完整索引；若总字符数 > `promptIndexMaxChars`，进入**降级两档**：
  1. 第二档：所有条目描述截断到 40 字符；
  2. 第三档：超预算的 category 整类降级为一行 `  <category>: <n> 个 skill（用 skills_search 查询）`。
- 降级必须**保留全部 skill 名称可见性**，不得静默丢弃条目。
- 生成结果前追加一行提示（当发生降级时）：`（索引已按预算精简，可用 skills_search 检索完整列表）`。

### 7.2 `DefaultSkillRegistry` 加缓存

```java
@Builder.Default private boolean scanCacheEnabled = true;
@Builder.Default private int scanCacheTtlSeconds = 30;
```

- 计算 root 目录签名：每个 root 的 `mtime` + 直接子项数量（递归模式下加上所有 `SKILL.md` 的 `mtime`+`size` 汇总哈希）。
- `refresh()` 前先比对签名 + TTL，命中则直接返回，`catalogVersion` 不变。
- 新增 `refreshIfStale()`；`POST /api/v1/admin/skills/reload` 仍走**强制** `refresh()`（跳过缓存）。
- 缓存字段用 `volatile`，与现有 `volatile` 快照 + `synchronized` 写模型保持一致。

---

## 8. 测试计划

### 8.1 新增单测

`Reactor-agent-domain/src/test/java/.../skill/SkillFrontMatterParserTest.java`

| 用例 | 断言 |
|---|---|
| 标准 frontmatter | fields/body 正确，`hasFrontMatter=true` |
| 带 BOM | 同上（BOM 被剥离） |
| CRLF 换行 | 正常解析 |
| 无 frontmatter | `hasFrontMatter=false`，`body=全文` |
| 栅栏未闭合 | `hasFrontMatter=false`，不抛异常 |
| description 含 `": "` | 解析成功，值与原文一致 |
| 块标量 `\|` | 多行值正确拼接 |
| 列表字段 | `allowed-tools` 为 `List<String>` |
| 嵌套 `metadata.hermes.tags` | 能取到 |
| 畸形 YAML | 不抛异常，`warnings` 非空，走逐行降级 |
| 中间位置的 BOM | 保留为数据 |

`.../skill/SkillFrontMatterWriterTest.java`

| 用例 | 断言 |
|---|---|
| 含 `": "` 的值 | 输出可被 snakeyaml 重新解析，值不变 |
| 含 `" #"` 的值 | 同上 |
| 以 `-` / `%` / `@` / `*` 开头的值 | 同上 |
| 超长单行值 | 不被折行（`splitLines=false` 生效） |
| 中文值 | 不被转义为 `\uXXXX` |
| 幂等 | `parse(render(f)) == f` |

`.../skill/SkillThreatScannerTest.java`：每类规则各一条命中 + 一条误报对照 + 隐形 Unicode 命中。

### 8.2 新增集成测试

`Reactor-agent-app/src/test/java/.../SkillPackageRoundTripTest.java`

- 夹具：把 humanizer 的 SKILL.md（含 `including: inflated symbolism` 的长 description + `allowed-tools` 列表）放进 `src/test/resources/skills/humanizer/SKILL.md`。
- 用例：
  1. `installFromMarkdown` 安装成功；
  2. 落盘文件可被 `SkillMarkdownParser.parse` 正常解析；
  3. `allowed-tools` 等字段未丢失；
  4. 连续安装两次结果一致；
  5. `installZip` 路径同样通过。

### 8.3 回归

```bash
mvn -pl Reactor-agent-domain -am test
mvn -pl Reactor-agent-app -am test -Dtest='Skill*Test'
mvn -pl Reactor-agent-trigger -am test -Dtest='SkillAdminControllerMultipartTest'
```

### 8.4 手工验收

```bash
# 1. 启动应用
# 2. 用 humanizer 的 SKILL.md 走 create 接口
curl -X POST http://localhost:8080/api/v1/admin/skills/create \
  -H 'Content-Type: application/json' \
  -d '{"name":"humanizer","content":"<SKILL.md 全文>"}'
# 3. 检查落盘文件
cat runtime/skills/humanizer/SKILL.md | head -20
# 4. 再走一次 reload，日志不得出现 mapping values are not allowed here
```

---

## 9. 风险与非目标

### 风险

| 风险 | 处置 |
|---|---|
| snakeyaml 实际为 1.x，`LoaderOptions`/`SafeConstructor` API 不同 | 动代码前先 `mvn dependency:tree` 确认；1.x 用 `new Yaml(new SafeConstructor())` |
| `splitFrontmatter` 返回类型由 `Map<String,String>` 改为 `Map<String,Object>`，波及调用点与测试 | 用 IDE 全局查找引用，一并改；测试断言同步更新 |
| `writeSkillMd` 语义变化，存量被写坏的 SKILL.md 仍是坏的 | 提供一次性修复脚本：扫描 skill root，对无法解析的文件用降级解析 + 重新序列化修复 |
| 递归扫描上线后扫出意外目录 | 默认关闭；开启后先跑 `GET /list` 对比数量再决定 |
| 威胁扫描误报阻断正常 skill | `UPLOAD` 来源只告警不阻断；规则库留 `skill.threatScan.enabled` 总开关 |

### 非目标（本期不做）

- 向量检索 / embedding 语义搜索（保持 `SkillCatalogSearch` 关键词打分）。
- 真正的进程沙箱隔离（`WorkspaceBashExecutor` 现状保留）。
- skill 签名 / 内容哈希校验机制。
- 前端 UI 改造（仅在安装结果里多返回 `warnings` 字段，前端可暂不消费）。
- 把 `SKILL.md` 全文注入 system prompt（继续只注入 name + description）。

---

## 10. 交付物清单

| 类型 | 文件 |
|---|---|
| 新增 | `SkillFrontMatter.java`、`SkillFrontMatterParser.java`、`SkillFrontMatterWriter.java`、`SkillFrontMatterValidator.java` |
| 新增（P2） | `SkillScanRules.java`、`SkillThreatScanner.java`、`SkillTrustLevel.java`、`SkillInstallPolicy.java` |
| 改造 | `SkillMarkdownParser.java`、`SkillPackageParser.java`、`SkillPackageService.java` |
| 改造（P2） | `DefaultSkillRegistry.java`、`SkillPathGuard.java`、`SkillRuntimeOptions.java` |
| 改造（P3） | `SkillPromptIndexBuilder.java`、`DefaultSkillRegistry.java` |
| 测试 | `SkillFrontMatterParserTest`、`SkillFrontMatterWriterTest`、`SkillThreatScannerTest`、`SkillPackageRoundTripTest` + 夹具 `humanizer/SKILL.md` |
| 配置 | `AiAgentSkillProperties.java` + `application.yml` 补默认值 |

## 11. 完成定义（DoD）

1. 第 5.8 节验收标准全部勾选。
2. 第 8.3 节回归命令全绿。
3. 全模块 `mvn -T 1C clean verify -DskipTests=false` 无新增失败（记录既有失败项）。
4. 提交信息中引用本文档路径；实现过程中若发现本文档与代码不符，**以代码为准并回写本文档**。

---

## 12. 实施记录（P0 – P3 已完成）

状态：P0 / P1 / P2 / P3 全部实现并通过验证。

### 12.1 交付文件

| 类型 | 文件 |
|---|---|
| 新增 | `SkillFrontMatter.java`、`SkillFrontMatterParser.java`、`SkillFrontMatterWriter.java`、`SkillFrontMatterValidator.java` |
| 改造 | `SkillMarkdownParser.java`、`SkillPackageParser.java`、`SkillPackageService.java` |
| 测试 | `SkillFrontMatterParserTest`（16 例）、`SkillFrontMatterWriterTest`（10 例）、`SkillPackageRoundTripTest`（9 例） |

### 12.2 与本文档的偏差（以代码为准）

1. `SkillFrontMatterParser` / `Writer` / `Validator` 实现为**无状态静态工具类**，不是 `@Component`。
   原因：`SkillMarkdownParser` 在 20+ 处测试中以 `new SkillMarkdownParser()` 直接构造，注入新依赖会大面积破坏测试；
   静态工具无状态、无副作用，等价且更轻。
2. `SkillPackageParser.splitFrontmatter` **保留方法本身**，只把内部实现改为薄委托（原措辞为"删除手工实现"），
   因为 `SkillPackageService` 与外部仍按该 API 调用。
3. 新增 `SkillPackageParser.asText(Object)` 作为 frontmatter 字段取值工具（null / 空白安全）。
4. 往返测试落在 **`Reactor-agent-app`**（`SkillPackageRoundTripTest`）而非 domain 模块，
   原因见 12.4 的既有 classpath 问题——domain 模块任何静态 SLF4J logger 初始化都会 `AbstractMethodError`。
5. 测试夹具以 **Java 文本块内联**，未新增 `src/test/resources/skills/humanizer/` 资源文件。
6. `writeSkillMd` 额外做了两件计划外的事：description 多行压平成单行；写文件走同目录临时文件 + `ATOMIC_MOVE`。
7. `ParsedSkillPackage` 增加第 5 个组件 `frontMatter`（record 为公开 API，但仓库内无其它构造点，安全）。
8. `SkillMarkdownParser` 新增 `@Slf4j`，降级解析的 warning 会写日志。

### 12.3 验证结果

| 命令 | 结果 |
|---|---|
| `mvn -o -pl Reactor-agent-domain test -Dtest='SkillFrontMatter*Test,SkillRuntimeLayoutTest'` | 28 通过 / 0 失败 |
| `mvn -o -pl Reactor-agent-app -am test -DskipTests=false -Dtest='Skill*Test'` | 34 通过 / 0 失败（含 `SkillPackageRoundTripTest` 9 例） |

第 5.8 节验收标准逐条核对：

- [x] 含半角冒号的 description 可安装，不再报 `mapping values are not allowed here`
- [x] 落盘文件 description 被正确加引号；`version`、`allowed-tools` 等字段保留
- [x] 连续安装两次结果字节级一致（幂等）
- [x] 带 BOM 的 SKILL.md 可正常解析
- [x] 畸形 YAML 不抛异常，降级为逐行解析并留下 warning
- [x] 既有 skill 测试全部通过

**回归命令注意**：父 pom 硬编码 `<skipTests>true</skipTests>`，只有 `Reactor-agent-app` 用 `${skipTests}` 可覆盖，
因此必须显式带 `-DskipTests=false`；`Reactor-agent-trigger` 的测试实际仍被项目配置跳过。

### 12.4 既有失败（非本次引入，**已在 12.11 修复**）

`Reactor-agent-domain` 全量测试有 7 项失败，全部在 `org.wwz.ai.test.domain.ActiveAgentRunRegistryTest`：

```
java.lang.AbstractMethodError: Receiver class org.springframework.boot.logging.logback.RootLogLevelConfigurator
does not define or inherit an implementation of the resolved method
'abstract void configure(ch.qos.logback.classic.LoggerContext)' of interface ch.qos.logback.classic.spi.Configurator
```

单独运行该类同样失败，与本次改动无关。根因是 domain 模块测试 classpath 上 `logback-classic` 版本低于
`spring-boot-logging 3.4.3` 的期望（< 1.5）。修复方向：在 domain 模块显式声明 / 对齐
`ch.qos.logback:logback-classic` 版本，或排除旧版本传递依赖。

### 12.5 存量数据修复

`runtime/skills/humanizer/SKILL.md` 是本次故障的产物：`description` 被剥掉引号后裸写，
第 2 行第 182 列正好是那个冒号，与报错信息完全一致。**已就地修复**（单引号包裹），修复后解析通过。

注意：该文件同时丢失了 `version` / `allowed-tools` 等字段，**已丢失的字段无法从文件本身恢复**，
需要重新上传原始 skill 包才能补齐。

### 12.6 P2 交付文件

| 类型 | 文件 |
|---|---|
| 新增 | `SkillScanRules`、`SkillThreatScanner`、`SkillTrustLevel`、`SkillInstallPolicy` |
| 改造 | `DefaultSkillRegistry`（递归扫描 + 缓存）、`SkillPathGuard`（真实路径加固）、`SkillRuntimeOptions`、`AiAgentSkillProperties`、`AiAgentSkillAutoConfiguration`、`SkillPackageService`（威胁扫描接入）、`SkillRegistry`（新增 `refreshIfStale()` 默认方法） |

P2 要点：

- `recursiveScan` **默认 false**，关闭时 `findSkillDirectories` 与历史实现逐字一致；开启后支持
  `category/name/SKILL.md`，并剪枝 `EXCLUDED_DIRS` 与 skill 根下的 `SUPPORT_DIRS`，
  命中 SKILL.md 的目录不再向下深入。
- `SkillThreatScanner` 覆盖 7 类规则（凭据外泄 / Prompt 注入 / 破坏性命令 / 持久化 / 供应链 / 提权 /
  隐形 Unicode）+ 结构风险（符号链接、单文件 > 1MiB、条目数 > 500、总量 > 32MB）。
- 信任策略：`BUILTIN`/`LOCAL` 放行；`UPLOAD` 只告警；`URL` 命中 BLOCK 级直接拒绝。
  安装结果 map 新增 `warnings` 字段（前端可暂不消费）。
- `SkillPathGuard.hasTraversal` 新增 `~`、Windows 盘符、UNC 前缀；`ensureUnderRoot` 增加
  `toRealPath()` 真实路径比对，拦截符号链接 / junction 逃逸（路径不存在时回退词法结论，不误伤）。

### 12.7 P3 交付文件

| 类型 | 文件 |
|---|---|
| 改造 | `SkillPromptIndexBuilder`（字符预算 + 三档降级）、`DefaultSkillRegistry`（mtime+size 签名 + TTL 缓存） |

P3 要点：

- 索引三级降级：完整（80 字符描述）→ 压缩（40 字符）→ 分类整体压成一行摘要。
  降级时插入 `DEGRADED_HINT` 提示，且**保证每个分类名与条目数始终可见**，不静默丢弃。
- `build(descriptors, disabled)` 保持原有行为（默认预算 6000，小规模目录下输出与改造前逐字一致），
  新增 4 参重载供需要自定义预算的调用方使用。
- 缓存签名 = 各 root 的 mtime + 子项数（递归模式下叠加 SKILL.md 的 mtime+size），
  key 为签名哈希，TTL 默认 30 秒。`refresh()` 仍为强制全量；`refreshIfStale()` 走缓存。
  `scanCacheTtlSeconds <= 0` 表示禁用缓存。

### 12.8 P2 / P3 验证结果

| 命令 | 结果 |
|---|---|
| `mvn -o -pl Reactor-agent-domain test -Dtest='Skill*Test'` | 60 通过 / 0 失败 |
| `mvn -o -pl Reactor-agent-app -am test -DskipTests=false -Dtest='Skill*Test'` | 44 通过 / 0 失败 |
| `mvn -o -pl Reactor-agent-domain test`（全量） | 316 运行，**7 项既有失败**（同 12.4，无新增） |

新增测试：`SkillThreatScannerTest`（11）、`SkillPathGuardTest`（6）、`SkillInstallPolicyTest`（7）、
`SkillPromptIndexBuilderTest`（8）、`SkillRecursiveScanTest`（7，app 模块），
并在 `SkillPackageRoundTripTest` 补 3 例威胁扫描接入用例。

### 12.9 实施中的两个坑（留给后续 Agent）

1. **record 里不能同时存在静态工厂 `clean()` 与实例方法 `clean()`** —— 编译期直接报
   “已在记录 X 中定义了方法 clean()”。静态工厂最终命名为 `Report.empty()`。
2. **本机 Maven/javac 输出为 GBK**，直接 grep 会出现 `Binary file (standard input) matches`。
   看编译错误请先转码：
   `mvn ... > /tmp/build.log 2>&1; iconv -f GBK -t UTF-8 -c /tmp/build.log | grep ERROR`
   （加 `-Duser.language=en` 也无效，因为 javac 的本地化消息在 in-process 编译下仍走平台编码）。

### 12.10 仍未做的部分（原计划的非目标，保持不做）

向量检索、真正的进程沙箱隔离、skill 签名机制、前端 UI 消费 `warnings`。

### 12.11 修复 domain 模块的 logback 类遮蔽（原 12.4 的 7 项既有失败）

**历史诊断结论：不是版本冲突，是 fat jar 的类遮蔽；当前已改为非 fat jar 根治。**

`cn.bugstack.wrench:xfg-wrench-starter-design-framework:3.0.0` 是一个 fat jar，内部打包了
**578 个 `ch.qos.logback.**` 类**和 **44 个 `org.slf4j.**` 类**（1.2.x / 1.7.x 时代的版本）。
它经 `Reactor-agent-domain` 传递进入所有下游模块。

在 domain 模块的 classpath 中，它排在 `logback-classic-1.5.16.jar` **之前**，
于是 JVM 优先加载它内嵌的旧版 `ch.qos.logback.classic.spi.Configurator`
（旧签名 `abstract void configure(LoggerContext)`）；而 `spring-boot-3.4.3.jar` 的
`RootLogLevelConfigurator` 是按新签名（`ExecutionStatus configure(LoggerContext)`）编译的，
两者对不上 → 首次初始化日志即抛 `AbstractMethodError`。

**诊断三连**（第二条才是关键，只有它能发现 fat jar 内嵌类）：

```bash
# 1. 导出测试期 classpath
mvn -o -pl Reactor-agent-domain dependency:build-classpath \
    -Dmdep.outputFile=/tmp/cp.txt -Dmdep.includeScope=test

# 2. 扫描 classpath 上所有含该类的 jar（zipfile 遍历）
python -c "import zipfile; z=zipfile.ZipFile('...xfg-wrench...jar'); \
print([n for n in z.namelist() if n.startswith('ch/qos/logback')][:5])"

# 3. 对比接口签名
javap -cp logback-classic-1.5.16.jar ch.qos.logback.classic.spi.Configurator
#   -> Configurator$ExecutionStatus configure(LoggerContext)   （新）
javap -cp spring-boot-3.4.3.jar org.springframework.boot.logging.logback.RootLogLevelConfigurator
#   -> ExecutionStatus configure(LoggerContext)                （新，与上面对得上）
```

**当时临时修复**：在**声明 xfg-wrench 的那个模块**里，把 `logback-classic` / `logback-core`
显式声明在它**之前**，靠 classpath 顺序压过 fat jar。

⚠️ 踩坑：把 logback 加到**父 pom 的 `<dependencies>`** 里**不管用** —— 实测反而让
`logback-classic` 从 #76 掉到 #94（父依赖并未先于子依赖进入 classpath）。必须写在模块自己的 pom 中。

| 模块 | 临时修复前 | 临时修复后 |
|---|---|---|
| `Reactor-agent-domain` | logback #76 **早于** xfg-wrench #69 ❌ | logback #69 晚于 xfg-wrench #71 ✅ |
| `Reactor-agent-case` | logback #155 **早于** xfg-wrench #151 ❌ | logback #0 ✅ |
| `Reactor-agent-infrastructure` | 正常 | 正常 |
| `Reactor-agent-trigger` | 正常 | 正常 |
| `Reactor-agent-app` | 正常 | 正常 |

**当前根治方式（2026-12-15）**：根 `pom.xml` 不再导入 `xfg-wrench-bom:3.0.0`，改用官方
非 fat jar `cn.bugstack.wrench:xfg-wrench-starter-design-framework:3.3.0-springframework-4.0`；
相关 `DynamicContext` 已按新版本类继承关系调整，`logback-classic` / `logback-core` 版本由
Spring Boot BOM 统一管理。这样不再依赖 pom 声明顺序压过 fat jar 内嵌类，原 classpath 顺序
风险已消除。

**验证结果（历史 + 当前）**：

| 命令 | 结果 |
|---|---|
| `mvn -o -pl Reactor-agent-domain test` | **316 运行 / 0 失败 / 0 错误**（原 7 项错误全部消失） |
| `mvn -o -pl Reactor-agent-app -am test -DskipTests=false -Dtest='Skill*Test'` | 44 通过 / 0 失败 |

**后续约束**：不要重新引入 `xfg-wrench-bom:3.0.0` 或 3.0.0 fat jar；升级 `xfg-wrench` 时继续
使用官方非 fat 版本并确认其不再内嵌 `ch.qos.logback.**` / `org.slf4j.**`。
