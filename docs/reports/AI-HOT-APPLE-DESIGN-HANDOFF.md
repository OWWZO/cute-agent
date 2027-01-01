# AI Hot 前端 Apple Design 大重构 — Agent 交接计划书

> 生成时间：2026-12-28。目标：把当前会话已完成的诊断、重构与验证状态完整交给另一个 Agent 继续收尾，**不重复排查、不覆盖他人改动**。
> 仓根：`D:\Java Code\ai-agent\Cute-agent`；前端：`ui/`；Windows PowerShell 环境，禁止裸 `bash`。

---

## 0. 一句话现状与最关键提醒

**AI Hot 的 Apple Design 统一重构主体已完成并已并入 master（提交 `4068953d6` 等）；当前工作区是干净的，只剩 4 个与本次任务无关的未跟踪文件。**

⚠️ **交接时务必先核对 Git 状态**：此前摘要中“待重跑 / 待清理 / 待验证”的事项，经核查**已经存在于当前 HEAD 代码里**（`Sheet` 与 `SearchOverlay` 的 `createPortal` 已在 `4068953d6` 落地；`check-design-tokens.mjs`/`check-ui-debt.mjs` 已移除 Hotspot 豁免；`docs/product/DESIGN.md` §21 已写）；不要照搬旧摘要重复修改。当前真正剩下的是：**对当前 HEAD 完整重跑验证 + 清理 `hotspot:theme` 残留兼容 + 修文档口径小偏差**。

---

## 1. 用户原始诉求与验收标准

用户要求从产品视角审视整个前端（重点是 AI Hot 界面），按 Apple Design 做大型 UI/UX 重构：

- 可以打破原有 Token 门禁或平行样式体系，重新建立统一的 Apple 标准；
- 要「和 Apple 风格一样丝滑」的整体交互：可打断的物理弹簧、毛玻璃只用于真浮层、明暗双主题完整、中文排印克制；
- 优先复用现有成熟库与统一设计语言：Motion（`motion/react`）、Lucide 图标、项目内 `--apple-*` 语义 token；
- 改完代码必须同步更新 `docs/`，不要出现代码新、文档旧；
- 不要 commit/push（除非用户明确要求）；只改本次 Hotspot 相关文件，保留工作区其他会话产物。

---

## 2. 已完成工作（已核实，不要再重做）

### 2.1 根因诊断（证据充分）

旧 AI Hot 号称「1:1 复刻 AIHOT、作用域隔离」，但在 `ui/src/styles/hotspot.css` 内覆盖 `--color-accent` / `--color-sidebar` / `--color-surface` / `--color-line` 实际无效：Tailwind v4 `@theme inline` 把主站 token 直接编译进工具类（`.bg-accent → var(--apple-fill-2)`、`.bg-sidebar → var(--apple-sidebar)`）。导致暗色侧栏整块变亮白、AI 评分胶囊空白、详情页「AI 导读」几乎隐形、选中态错位。旧门禁 `check-design-tokens.mjs`/`check-ui-debt.mjs` 把 `pages/Hotspot/` 和 `styles/hotspot.css` 整体豁免，等于保护这套坏掉的平行系统。

改造前真机基线截图：`$env:TEMP\hotspot-apple-audit\before-light-*.png`、`before-dark-*.png`、`before-mobile-*.png`。

### 2.2 已落地的代码重构（当前 HEAD 已包含）

| 范围 | 落地内容 | 关键文件 |
|---|---|---|
| 单一 Token 底座 | 删除 Hotspot 专属 50+ 字号/颜色 token；`--bg/--surface/--ink/--line/--accent` 全部桥接到全局 `--apple-*`；新增 `.hotspot-material` / `.hotspot-popover-material` / `.hotspot-sidebar-material` 与 reduced-transparency / contrast-more 降级 | `ui/src/styles/hotspot.css:1`、`ui/src/global.css:10` |
| 主题统一 | 删除 `data-hotspot-theme` 分支；明暗主题统一走 `html.dark` + `cute:theme`；`ReadingControls` 收敛为带文字的浅色/深色切换胶囊 | `ui/src/lib/theme.ts:1`、`ui/src/pages/Hotspot/Public/readingStore.ts:1` |
| 35 个 TSX 语义类迁移 | 批量从平行色板迁到 `bg-card`/`bg-fill-2`/`bg-action`/`bg-action-soft`/`text-foreground`/`text-foreground-subtle`/`text-action`、`rounded-sm/md/lg/xl`；中文标题去负字距 | `ui/src/pages/Hotspot/Public/**`、`Admin/**` |
| 可打断动效 | `PillTabs` 改 Motion `layoutId` + `SPRING_SOFT`，删手写 WAAPI 240ms 滑块；`Sheet` 重写为 `AnimatePresence` + 手柄 `useDragControls` 跟手拖拽/速度关闭/橡皮筋回弹，并 `createPortal(..., document.body)`；`SearchOverlay` 重写为全站 Spotlight 搜索并 `createPortal` | `ui/src/pages/Hotspot/Public/shell/ui.tsx:527-638`、`ui/src/pages/Hotspot/Public/shell/SearchOverlay.tsx:1` |
| 导航与布局 | 224px 毛玻璃侧栏 / 80px 图标栏，选中胶囊 `layoutId` 弹簧滑动；底部 TabBar、PhoneBar、MoreMenu、LanguageSwitch 全部 Apple 化；宽屏首页 `hs-side` 双栏（左时间线 + 右 300px 吸顶「当前热点」）；文章阅读页不渲染侧栏 | `ui/src/pages/Hotspot/Public/shell/shell.tsx:1`、`ui/src/pages/Hotspot/Public/Home/index.tsx:1` |
| 门禁重建 | 从 `check-design-tokens.mjs`、`check-ui-debt.mjs` 移除 Hotspot 豁免；`ROUNDED_3XL_EXEMPT_PREFIXES = []`；`nativeTitle` 计数只数小写 DOM 标签，基线收紧到 12 | `ui/scripts/check-design-tokens.mjs:140`、`ui/scripts/check-ui-debt.mjs:55`、`ui/scripts/check-ui-debt.test.mjs:69` |
| 文档同步 | `DESIGN.md` §21「AI热点 Apple Design 统一」、前端架构文档、特性矩阵、测试套件映射、`APPLE-GRADE-CHECKLIST.md` 已同步 | `docs/product/DESIGN.md:§21`、`docs/architecture/frontend-architecture.md:43`、`docs/product/feature-matrix.md:84`、`docs/reference/test-suite-map.md:171`、`ui/APPLE-GRADE-CHECKLIST.md` |

典型「富数据」改造后截图：`$env:TEMP\hotspot-apple-audit\after\desk-light-home.png`、`after\desk-dark-home.png`、`after\desk-light-detail.png`、`after\mobile-home.png`；Spotlight/`⌘K` 与手机 Sheet：`$env:TEMP\hotspot-apple-audit\final\spotlight-light.png`、`final\mobile-sheet-open.png`。

---

## 3. 当前仍待处理的事项（按优先级）

### P0 — 对当前 HEAD 完整重跑验证（摘要中“未重跑”的项目，必须重新确认）

在 `ui/` 目录依次执行：

```powershell
npx tsc --noEmit
npx vitest run src/lib/theme.test.ts scripts/check-ui-debt.test.mjs src/pages/Hotspot --reporter=dot
npx eslint (Get-ChildItem src/pages/Hotspot -Recurse -Include *.ts,*.tsx).FullName src/lib/theme.ts --quiet
node scripts/check-design-tokens.mjs
node scripts/check-ui-debt.mjs
pnpm run audit:css:check
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

上轮（在 `createPortal` 合入前）实测：tsc 退出码 0；11 文件 / 41 测试全过；`check-design-tokens` 0 violations（682 files；`fontMedium=21/21`、`rounded2xl=1/1`、`maxWOffLadder=77/77`、`nativeTitle=12/12`）；`check-ui-debt` 通过（`ringAll=59/59`、`backdropBlur=12/12`、`arbitraryRoundedOffLadder=5/5`、`halfSpacingDelta=-9`）；`audit:css:check` 通过；`check-docs.ps1` failures 0、broken links 0；ESLint 0 error。现在要在最新 HEAD 上重新确认。

**已知非本次失败**：`src/lib/motionContract.test.ts` 有一条 HEAD 既有失败（断言 `DESIGN.md` 含「月相单点规则」，当前文档为「月相等待位」）；与本次 Hotspot 改动无关，不要顺手改。

### P0 — 验证手机 Sheet 拖拽关闭是否真正修好

这是上一轮发现的**真实交互 bug**：手机端 Sheet 在路由进场 `transform` 容器内时，`position: fixed` 被祖先 transform 影响，手柄 `rect.y = -385` 跑到屏幕外，拖拽失败。当前 HEAD 已通过 `createPortal(..., document.body)` 修复，但需要在当前 HEAD 重跑真机脚本确认：

1. 启动干净的本地 dev server（推荐 `cd ui; pnpm dev --port 3000` 或可用端口；后端 API 在 `127.0.0.1:8100`，数据稀疏，只有 1 条精选）。
   - 用户原 Vite dev server `localhost:3000`（PID 4716，2026/12/26 启动）曾变慢/挂起，**不要擅自杀掉用户进程**；可另起端口并用脚本 URL 指向新端口。
2. 运行 `$env:TEMP\hotspot-apple-audit\drag.mjs`（Playwright 已装在 `D:/npm-global/node_modules/@playwright/cli/node_modules/playwright-core`；Chromium 在 `C:/Users/WWZ/AppData/Local/ms-playwright/chromium-1234/chrome-win64/chrome.exe`）。成功标准：`before` 的 `rect.y` 在屏幕内（约 750–844 之间），拖拽后 `after count: 0`。
3. 再跑 `$env:TEMP\hotspot-apple-audit\verify.mjs`：成功标准 `Spotlight open/afterEsc: 1 0`、`dark class toggled: true`、`Sheet visible/dragDismissedCount: true 0`、`Overflow desktop/mobile: false false`、`pageErrors: []`。
   - 若仍失败，重点检查 `ui/src/pages/Hotspot/Public/shell/ui.tsx:527-638` 的 `SheetPanel` 的 `dragControls` / `useSpringValue` / `createPortal`；`SearchOverlay.tsx:122` 已确认 `return createPortal(<AnimatePresence>..., document.body);` 语法闭合正确。
4. 富数据视觉回归（可选）：`$env:TEMP\hotspot-apple-audit\mock.mjs` 用 route fulfill 注入 6 条精选 + 5 条热点，确认双栏、评分胶囊、详情页 AI 导读在明暗两套主题下都清晰。

### P1 — 清理 `hotspot:theme` 残留兼容代码

用户明确不喜欢兼容旧链路。**当前 HEAD 实际残留（已核实）**：

- `ui/src/pages/Hotspot/Public/readingStore.ts:34`：`theme: "hotspot:theme"` 定义仍在；
- `ui/src/pages/Hotspot/Public/readingStore.ts:325`：`setTheme` 仍写 `writeString("cute:theme", theme)` 之外还写 `writeString(HOTSPOT_STORAGE_KEYS.theme, theme)`；
- `ui/src/pages/Hotspot/Public/accessibility.test.tsx:51`：测试 mock 仍放 `["hotspot:theme", "dark"]`，而且 `expect(html).not.toContain("data-hotspot-theme")` 实际只验证了不渲染旧属性，未验证读取全局 `cute:theme`。

清理要求：
1. 删除 `HOTSPOT_STORAGE_KEYS.theme` 与 `setTheme` 中旧 key 写入；仅保留 `cute:theme` + `applyTheme` + `cute:theme-change` 事件。
2. 同步 `accessibility.test.tsx`：mock 改 `["cute:theme", "dark"]`，保留 `data-hotspot-font="serif"` / 不出现 `data-hotspot-theme` 断言；若要验证主题生效，检查 `renderToStaticMarkup` 是否带 `dark` class（`lib/theme.ts` 的 getter 应读 `cute:theme`）。
3. 检查 `readingStore.test.ts`：`setTheme("dark")` 已断言 `cute:theme === "dark"`，不改；再跑全量 Hotspot 测试。
4. 检查 `docs/product/DESIGN.md` §21 中「删除 `data-hotspot-theme` 与旧 `hotspot:theme` 读取兼容」一句：当前是**读已删、写仍留**，清理完即与文档一致；若决定保留写入，必须改文档说明。

### P1 — 文档口径小偏差（改完代码顺手同步）

- `ui/scripts/check-ui-debt.mjs:13` 与 `:63` 文件头注释仍写「Hotspot 阅读站登记例外」与「rounded3xl 12→2（Hotspot 阅读站 10 处登记例外）」，而实际 `ROUNDED_3XL_EXEMPT_PREFIXES = []` 且基线已是 2。把注释改成「Hotspot 已纳入统一门禁，无例外」。
- 核对 `docs/product/DESIGN.md` §21 的 `theme` 行与清理后的代码一致。

---

## 4. 可直接复用的验证脚本与素材

- `$env:TEMP\hotspot-apple-audit\drag.mjs`：手机 390×844 Sheet 手柄拖拽关闭测试（见上）。
- `$env:TEMP\hotspot-apple-audit\verify.mjs`：Spotlight 快捷键/ESC、分类点击、主题切换、Sheet 关闭、桌面/手机横向溢出、pageerror 综合验证。
- `$env:TEMP\hotspot-apple-audit\mock.mjs`：富数据 route fulfill 视觉回归脚本，用于检查真实 API 数据稀疏时的 UI 观感。
- `$env:TEMP\hotspot-apple-audit\before-*`、`after\`、`final\`、`mock\`：同机位改造前后截图对照。

注意：脚本 URL 硬编码 `http://localhost:3000/hotspot...`，若另起端口需同步替换；脚本使用 `waitUntil: 'commit'` 与较长超时，避免老 dev server 首屏卡住。

---

## 5. 边界、风险与注意事项

1. **工作区未跟踪文件**：`autobots.db`、`docs/reports/cuteui-component-style-choice.html`、`scripts/.classpath.txt.bak-20261212-e2e`、`scripts/qa-asset-placeholder/` 属于其他会话/运行产物，不删、不提交、不覆盖。
2. **不要回退或覆盖他人文件**：近期提交多来自其他会话（`08d64eb0b` 等 cuteui 提交），只动本次 Hotspot 相关文件与必要门禁/文档。
3. **不要 commit/push**，除非用户明确要求。
4. **Apple Design 原则不可违背**：单一 `--apple-*` 底座与单一强调色；中文标题字距 0；毛玻璃只给真浮层；动效只取 `@/lib/motion` 的 `DURATION`/`SPRING_*`，与 `global.css --duration-*` 对账；reduced-motion / reduced-transparency / contrast-more 三兜底；`pnpm check:tokens` / `check:debt` 只降不升。
5. **后端真实数据稀疏**（127.0.0.1:8100 仅 1 条精选），视觉审查要用 `mock.mjs` 注入富数据，不要误判为前端布局问题。
6. **文档同步**：任何代码改动后同步 `docs/` 与 `ui/APPLE-GRADE-CHECKLIST.md`，并跑 `powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1`。
7. **不要重复排查已证实的根因**：旧平行 token 覆盖 Tailwind v4 `@theme inline` 无效，已彻底拆除。

---

## 6. 给接手 Agent 的简短执行顺序

1. `git status --short` 核对基线（应只有 4 个无关未跟踪文件）。
2. 执行 P0 全量验证命令，记录精确输出；若全绿，进入下一步。
3. 清本地 dev server 状态并跑 `drag.mjs` + `verify.mjs`；若 Sheet 拖拽仍失败，先查 `createPortal` 是否生效与祖先 transform，不要盲改弹簧参数。
4. 清理 `readingStore.ts` 的 `hotspot:theme` 写入与 `accessibility.test.tsx` 的旧 mock；同步 `check-ui-debt.mjs` 注释和 `DESIGN.md` §21 口径。
5. 重跑 P0 验证 + `check-docs.ps1`，向用户汇报证据与剩余风险；不 commit。
