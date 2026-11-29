# 037 · OpenUI 修复后 DSL 的持久化与回放命中

> 解决的问题：Autofix 修好的程序目前只活在浏览器内存里（`OpenUiMarkdown.tsx` 的 `repairedCache`，最近 50 条）。
> 刷新页面、重开会话、换设备 → 缓存没了 → 同一段坏 DSL **再修一次**。
> 更糟的是回放路径：历史里那段程序本来就渲染不了，**每次打开会话都会打一次按次计费的 Thesys**。
>
> 本文是执行任务书。前置上下文见 [036 §6](./036-openui-integration-execution.md)（Autofix 链路）。

---

## 0 · 现状确认（已核实，勿重复调研）

| 事实 | 位置 |
| --- | --- |
| 前端判定不可渲染后调后端修 | `ui/src/components/openui/OpenUiMarkdown.tsx` → `services/openUiRepair.ts` |
| 后端修复入口 | `POST /api/agent/openui/repair` → `OpenUiRepairController` → `OpenUiAutofixService` |
| 修复结果的下落 | 只回给前端，进 `repairedCache`（内存 Map），**服务端不留痕** |
| 回放时 assistant 正文仍走同一渲染路径 | `Dialogue/index.tsx` / `ConclusionSection.tsx` → `OpenUiMarkdown` |
| 库版本锚点 | `ui/scripts/openui-generate.mjs` 产出头部 `library.ts@c6a1f6e52408`，但 **Java 侧读不到** |
| 当前用户获取方式（trigger 层） | `UserRequestContext.requireUserId()` |
| 迁移执行方式 | `db/migrations/*.sql` 手工跑本地库，**没有 Flyway** |
| 持久化硬规则 | `CLAUDE.md` L223：只能写 Execution Ledger 表；`ai_agent_message*` 不许复活 |

**关键约束（决定方案形态）**：能不能渲染只有浏览器里的 `lang-core` parser 说了算，后端没有 parser。
所以「修好的程序」这个事实**只能由前端发现、由服务端在修复那一刻顺手留底**——不可能是后端离线批量算出来的。

---

## 1 · 方案定案：旁路缓存表（原文 hash → 修复后程序）

### 1.1 一句话

后端在 `repair` 成功返回的同时把「**送入 Autofix 的程序原文** → **修好的程序**」落库，
下次同一段程序再出现（无论哪个会话、哪次回放），先查库，命中就直接返回，**零调用、零计费**。

### 1.2 为什么放在 repair 内部，而不是新开一个「前端回写」接口

| 方案 | 评价 |
| --- | --- |
| **A. 后端在 repair 时落库（选它）** | 写入点唯一且不可绕过；前端协议几乎不用改；天然幂等（同 hash upsert）；不需要信任前端提交的"修复结果" |
| B. 前端修好后再 PUT 回写 | 多一次往返；前端可以伪造 content；前端漏调/离线就丢缓存 |
| C. 后端离线扫账本预修 | **不可行**：后端没有 parser，判不出"渲染不了" |
| D. 把修好的程序改写回账本正文（工作记忆/llm_invocation） | **否决**，见 §1.4 |

### 1.3 缓存键

```
source_hash = sha256( 送入 Autofix 的 program 文本 )   // 即 normalizeOpenUiProgram 之后的那份
有效维度   = (user_id, source_hash, lib_hash)
```

- 用 **Autofix 的输入** 做键，不用模型原文 `text`：语义就是"这个输入 → 这个输出"，前端纠偏逻辑升级后旧缓存自然 miss（重修一次，可接受）。
- `lib_hash` 进键：组件库升级后旧程序可能不再合法，版本对不上直接视为 miss。
- `user_id` 进键：程序里可能带业务数据，不做跨用户共享。跨用户命中率本来也极低（程序里全是各自的数据）。

### 1.4 已否决：改写账本正文

看着最省事（回放天然拿到对的 DSL），但四条代价都不划算：

1. **违背 ledger 语义**——`CLAUDE.md` L223 把账本定为"执行事实记录"，把 Thesys 的输出冒充模型输出，排障时无法解释。
2. **污染下一轮上下文**——`ai_agent_working_memory_message.content` 会被 hydrate 进 LLM，改了就等于拿第三方输出去教模型。
3. **改不全**——回放帧来源不止一处（`llm_invocation` / working memory / 子会话投影），改一处会留下不一致。
4. **并发与幂等**——同一段文本被多路径重写，需要额外锁。

缓存表是**附加事实**（"这段程序的修复结果"），不篡改任何既有事实，可随时清空重建。

---

## 2 · 表设计

`db/migrations/20261018_ai_agent_openui_program.sql`（手工执行，跑前先备份）：

```sql
CREATE TABLE IF NOT EXISTS ai_agent_openui_program (
    id              BIGINT       NOT NULL AUTO_INCREMENT,
    user_id         VARCHAR(64)  NOT NULL COMMENT '归属隔离',
    session_id      VARCHAR(64)  NULL     COMMENT '产生位置，仅供清理，不做 JOIN',
    run_id          BIGINT       NULL     COMMENT '同上，弱关联',
    source_hash     CHAR(64)     NOT NULL COMMENT 'sha256(autofix 输入程序)',
    source_chars    INT          NOT NULL DEFAULT 0,
    program         MEDIUMTEXT   NOT NULL COMMENT '修复后的可渲染程序',
    status          VARCHAR(16)  NOT NULL COMMENT 'fixed / fix_failed',
    lib_hash        VARCHAR(32)  NOT NULL COMMENT 'library.ts 版本锚点',
    fix_errors      JSON         NULL     COMMENT 'fixed_errors 明细，排障用',
    hit_count       INT          NOT NULL DEFAULT 0,
    expire_time     DATETIME     NULL     COMMENT '负缓存到期时间；正缓存为 NULL',
    create_time     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted         TINYINT(1)   NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_openui_prog (user_id, source_hash, lib_hash, deleted),
    KEY idx_openui_user_time (user_id, last_hit_time, deleted)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
```

配套：`update_time` 之外再加 `last_hit_time DATETIME`（LRU 清理用），索引改成 `(user_id, last_hit_time, deleted)`。

**两类行**：

| status | 何时写 | expire | 作用 |
| --- | --- | --- | --- |
| `fixed` | Thesys 返回 `fixed` | NULL（长期） | 正缓存，命中直接渲染 |
| `fix_failed` | Thesys 返回 `fix_failed` | now + 24h | **负缓存**：回放时不重复为同一段注定修不好的程序付费 |

> 负缓存是这条链路里省钱最狠的一刀：今天每次打开含坏 DSL 的会话都会再烧一次调用。

---

## 3 · 链路

```text
[首次]  回放/实时 → 前端 isRenderableProgram() = false
        → POST /repair { program, sessionId }
            → hash → 未命中 → Thesys → fixed
            → 落库(status=fixed) → 返回 { status:fixed, content, cached:false }
        → 前端再校验 content 可渲染 → 渲染；不可渲染 → invalidate(hash) + 降级原文

[重开]  同一会话回放 → 前端判定 false
        → POST /repair（或回放时 batch 预取）
            → hash 命中 → 返回 { status:fixed, content, cached:true }   ← 零调用
        → 渲染

[回放批量] 历史加载完 → POST /programs/batch { hashes:[...] }
        → 命中的段**渲染前**就拿到正确程序 → 不闪"渲染失败"角标
```

**前端永远是最终裁判**：后端缓存只提供"候选程序"，前端拿到后仍要过一次 `isRenderableProgram`，
不过就调 invalidate 撤销该条缓存（防止一条坏结果被永久复用）。

---

## 4 · Task 清单

> T1→T2→T3 串行；T4 依赖 T3；T5 依赖 T4（可与 T3 并行开发）；T6 最后。

### T1 · 把库版本锚点送到 Java 侧

**目标**：后端能拿到 `library.ts@<hash>`，缓存键才具备版本维度。

1. `ui/scripts/openui-generate.mjs` 增加第 5 个产物 `openui-build.json`：
   `{ "libraryHash": "c6a1f6e52408", "generatedAt": "..." }`（脚本已经算过这个 hash，直接落盘）。
2. 拷贝进 `Reactor-agent-domain/src/main/resources/openui/openui-build.json`（Maven 打进 classpath）。
3. `OpenUiResources` 加 `libraryHash()`：读不到/解析失败降级 `"unknown"` 并 warn（不阻断启动）。
4. `openui:check` 把 build.json 纳入漂移校验。

**验收**：`mvn -o compile` 通过；单测断言 `libraryHash()` 非空且等于产物值；删掉资源文件后启动不报错、返回 `unknown`。

### T2 · 表 + 仓储

1. 建表 SQL 落 `db/migrations/20261018_ai_agent_openui_program.sql`，**手工跑本地库**（跑前 `mysqldump` 备份该库或至少 `CREATE TABLE ... LIKE` 备份）。
2. domain 新增（放 `domain/.../agent/runtime/openui/` 下，跟 Autofix 同包）：
   - `OpenUiProgramRecord`（record）
   - `OpenUiProgramStore`（port）：`find(userId, hash, libHash)` / `findBatch(userId, hashes, libHash)` / `upsert(record)` / `invalidate(userId, hash, libHash)` / `touchHit(id)`
3. infra 实现 + `Reactor-agent-app/src/main/resources/mybatis/mapper/openui_program_mapper.xml`。
   **不要塞进 `IExecutionLedgerWriteRepository`**——那张口子写的是执行事实，这是旁路缓存。

**验收**：单测（mapper 层）覆盖 upsert 幂等、不同 lib_hash 视为两行、invalidate 软删、batch 只返回命中项。

### T3 · 服务层：缓存前置 + 落库

1. `OpenUiAutofixService` 注入 `OpenUiProgramStore`（可为空实现，开关关闭时不装配）。
2. `fix()` 流程改造：
   ```
   hash = sha256(program)
   hit  = store.find(userId, hash, libHash)          // persist.enabled=false 时跳过全部
   if (hit 命中 && 未过期) { touchHit; return fixed(content, cached=true) }
   result = 调 Thesys
   if (result.status == fixed)      store.upsert(fixed 行)
   else if (result.status == fix_failed) store.upsert(负缓存行, expire=now+24h)
   return result (cached=false)
   ```
   `disabled` / `error`（401、网络异常、超长）**一律不落库**——那不是"这段程序修不好"的结论。
3. 返回体加 `cached: boolean`（`OpenUiFixResult` 加字段或单独 VO 字段，别破坏现有单测断言）。
4. 配置（只写 `application-dev.yml`，prod 用环境变量）：
   - `autobots.autoagent.openui.autofix.persist.enabled`（默认 true）
   - `...persist.max-program-chars`（默认 65536，超了不落库）
   - `...persist.negative-ttl-hours`（默认 24）
5. `userId` 从哪来：`OpenUiAutofixService` 在 domain，`UserRequestContext` 在 types——
   **不要让 service 自己去取上下文**，由 Controller 取 `UserRequestContext.requireUserId()` 作为参数传入（`fix(program, context, owner)` 重载），保持 domain 无上下文依赖。

**验收**（`OpenUiAutofixServiceTest` 扩例）：
- 命中缓存 → fake `RemoteHttpPort` 调用次数 = 0，`cached=true`
- 未命中 → 调用 1 次并落库；再调一次 → 命中，次数仍为 1
- `lib_hash` 变 → miss
- `fix_failed` → 落负缓存；24h 内的第二次调用次数不变
- HTTP 401 / 网络异常 → **不落库**
- 超长程序 / `persist.enabled=false` → 行为与今天完全一致（透传）

### T4 · 接口

在 `OpenUiRepairController` 上扩（保持"失败不抛 5xx"的既有约定）：

| 端点 | 用途 |
| --- | --- |
| `POST /repair`（已有） | body 增加可选 `sessionId`/`runId`（只记归属，不 JOIN）；响应加 `cached` |
| `POST /programs/batch` `{ hashes: [...] }` | 回放预取，**只读不触发修复**；未命中的 hash 不返回 |
| `POST /programs/invalidate` `{ hash }` | 前端校验修复结果失败时撤销该条 |

三条都走 `UserRequestContext.requireUserId()` 做隔离；鉴权沿用 Bearer（前端已带）。

**验收**：Controller 层单测（未命中返回空列表、跨 userId 看不到别人缓存、invalidate 后 batch 查不到）。

### T5 · 前端

1. `services/openUiRepair.ts`：请求带 `sessionId`；响应类型加 `cached`。
2. `OpenUiMarkdown.tsx`：
   - `repairedCache` 从内存 Map 升级为 **localStorage**（key = `sha256(program)`，LRU 50，带 schema 版本号）——
     刷新后同浏览器立刻命中，省一次往返，也消除"先闪一下失败角标"。
   - 缓存命中（本地或后端 `cached:true`）时**不显示**"界面渲染失败"告警条；只有 cold 修复期间才显示"正在自动修复…"。
   - 修好的程序经 `isRenderableProgram` 校验不过 → 调 `invalidate`。
3. **回放批量预取（P1）**：历史回放加载完成后，收集本 run 所有 openui 段 → 一次 `programs/batch` →
   把命中结果注入对应段，**渲染前**就是正确的，彻底没有"原文 → UI"的跳变。

**验收**：`pnpm exec tsc -b` 零错误；`openUiRepair.test.ts` 补 cached 字段用例；手测刷新/换浏览器（见 T6）。

### T6 · 端到端验收

- [ ] 一段坏 DSL → 首次修好并渲染；后端落一行 `status=fixed`
- [ ] **刷新页面** → 仍渲染，`cached=true`，Thesys 零请求（看日志/计费）
- [ ] **换浏览器 / 清 localStorage** → 仍渲染（这一步证明后端表真的生效，不只是 localStorage）
- [ ] 构造一段注定修不好的程序 → 首次 `fix_failed`，24h 内反复打开会话不再产生调用
- [ ] `persist.enabled=false` → 行为与改造前一致
- [ ] `mvn -o compile` + `pnpm build` 零错误；既有 openui 单测全绿

---

## 5 · 风险与预案

| 风险 | 概率 | 预案 |
| --- | --- | --- |
| `lib_hash` 取不到（产物没生成/资源缺失） | 中 | 降级 `"unknown"`；所有缓存都挂在 unknown 版本下，组件库升级后手动清一次表即可 |
| 一条坏修复被无限复用 | 低 | 前端校验不过 → `invalidate`；`hit_count` 异常增长可排查 |
| 程序含敏感业务数据落库 | 中 | 与账本同级别（账本也是明文）；`persist.enabled=false` 可整体关闭；后续要加密只改 store 实现 |
| 表无限增长 | 低 | 按 `last_hit_time` 的清理任务（默认先不做，量级：单用户几百行 × 几 KB） |
| 前端 normalized 逻辑升级导致全量 miss | 低 | 只影响"多修一次"，无正确性风险 |
| 并发同 hash 双写 | 低 | `uk_openui_prog` 唯一键 + `ON DUPLICATE KEY UPDATE`，不额外加锁 |

---

## 6 · 明确不做（本期）

- **后端 Java 版 parser / 后端自研 Autofix**：判定权保留在浏览器，这是 036 的定案。
- **改写账本正文**：§1.4 已否决。
- **跨用户共享缓存**：程序里带业务数据，不跨用户命中。
- **根因治理（P2，另开）**：把 `fixed_errors` 反馈给模型重试、把高频错误模式沉淀进 `prompt-resident.txt`，
  让模型第一次就写对——缓存是省钱的止血，这才是减少"坏 DSL"的治本。
