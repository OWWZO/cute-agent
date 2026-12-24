# 架构降熵 P1 进度

> 背景与路线图见《Cute架构降熵分析总报告-2026-12-24》（P1 删除批与迁移收敛等）。
> 执行分支 `OWWZO/arch-entropy-p1`（worktree `arch-entropy-p1`，基线 master `285130a51`，P0 已合并）。
> 各批次独立提交、**未 push、未合并 master**；提交号以 `git log` 为准。

## 批次A：specs 与 openspec 两套都入库一起用

王已拍板两套都留。本批把此前只存在本机、被 `.gitignore` 排除的
`specs/` 与 `openspec/` 从主仓库只读复制入库，并写清分工。

### 入库内容

- `specs/`：236 文件（.md 229、.json 5、.yaml 2，约 2.2MB），
  spec-kit 编号功能规格（001–033，含 `specs/README.md` 索引）。
- `openspec/`：180 文件（.md 145、.yaml 35，约 0.64MB），
  其中 `changes/` 179 文件、`config.yaml` 1 文件；
  `openspec/specs/` 当前为空目录，Git 不跟踪空目录，归档填充后自然入库。
- `.gitignore`：移除 `/specs/`、`/openspec/` 两行忽略，
  并更新其上方注释说明已入库；其余本地 Agent 资产忽略不变。
- `specs/README.md`：更新「默认不纳入 Git」旧口径为 2026-12-24 P1 起纳入 Git，
  并指向 CLAUDE.md 分工说明；编号规则与目录索引不变。

### 入库前扫描（全量，只看形态/键名、不输出真值）

- 密钥形态：`sk-` 前缀、GitHub/AWS/Slack token、私钥头、Bearer 长串、JWT、
  `api key/token/secret/password` 赋值、URL 内嵌凭据、长高熵随机串，
  均无真值命中。命中逐个判定均为误报：
  - `specs/021-.../contracts/ipage-bsk-client.md:216` `secret:` 赋值为
    `process.env.*` 环境变量引用，非真值；
  - `specs/027-.../contracts/binding-api-contract.md:112` `secret =` 为解密函数调用，非赋值真值；
  - `specs/010-.../quickstart.md` 三处 `apiKey/password` 为 `${...}` 环境变量占位；
  - `specs/027-.../contracts/qqbot-transport-contract.md:35` token 值为带尖括号的占位符；
  - `specs/031-.../contracts/admin-config-api.md:16` apiKey 值为 redacted 占位符。
- 大文件：无 >1MB 文件，最大为 `specs/033-aihot-java-port/tasks.md` 约 72KB。
- 构建产物/二进制：无二进制扩展名、无 NUL 字节；仅
  `specs/024-hermes-full-compact/tasks.md` 为混合编码文本（非纯 UTF-8），
  按历史原文原样入库，不转码。
- 本地绝对路径：`specs/` 内 8 个文件共 19 行含本机绝对路径
  （历史规格记录的分支/目录位置），无凭据信息，按历史原文保留；
  `openspec/` 无此类命中。
- 邮箱/公网 IP 上下文：无命中。
- 不入库清单：无。两目录全部文件均入库（空目录 `openspec/specs/` 除外，见上）。

### /ui/docs/ 核查结论：保持忽略

主仓库 `ui/docs/` 共 117 文件约 21MB，仅两个子目录：
`design-proposals/`（73 文件，含 `.playwright-cli/` 产物）与
`superpowers/`（44 文件，动画/演示 deck 资产）。
构成以 .png 42、.yml 41、.html 15、.log 5、.woff2 3、.mp4 2 为主，
.md 仅 5 个且均为原型/品牌规格说明；含 >1MB 文件 3 个（png 1、mp4 2）。
判定为本地原型与媒体资产目录，非应入库文档，
`/ui/docs/` 忽略保持不变，未复制、未入库。
若日后其中某份设计文档需沉淀，应单独挑出审查后移入 `docs/` 入库。

### 两套分工（写在何处）

根目录 `CLAUDE.md` 的 `## Specs and Plans` 一节顺原有条目新增小节
「specs/ 与 openspec/ 分工」：`specs/` 为 spec-kit 编号功能规格
（历史与新功能规格、已落地契约真相源），`openspec/` 为变更提案流程
（`changes/` 提案 → 归档沉淀规格）；判据一句话：独立功能需编号规格全套
走 `specs/`，已有能力的增量变更先走 `openspec/changes/`。

### 验证

- `git check-ignore` 对 `specs/`、`openspec/` 下样本文件均返回未忽略（退出码 1）；
  `/ui/docs/` 样本仍被忽略。
- 入库文件数与主仓库一致：specs 236、openspec 180（不入库清单为空）。
- 提交后 `git status` 干净。

## 批次B：vitest 存量红清零

P0 摸底口径为 2361 用例 2 failed；本批在基线 `4128d779b` 实跑全量
（`pnpm install --frozen-lockfile` 后 `pnpm test`，ui/.env 从主仓库
只读复制、gitignored 未入库）为：Test Files 3 failed / 311 passed（314），
Tests 2 failed / 2364 passed（2366），另有 1 个 suite 整体加载失败
（其 4 条用例未计入总数）。逐个处置如下，无 skip、无删/放宽断言。

### 1. `scripts/check-ui-debt.test.mjs` suite 加载失败（真 bug，修被测代码）

- 现象：`SyntaxError: Invalid or unexpected token`，4 条计数口径用例
  一条都没跑。`node --check` 两文件均通过。
- 根因：被测模块 `scripts/check-ui-debt.mjs` 首行是
  `#!/usr/bin/env node`，vitest transform 不剥 shebang，import 即语法错。
- 处置：删 shebang 并在文件头注明勿加回。依据：该脚本全部调用恒为
  `node scripts/check-ui-debt.mjs`（package.json 的 check:tokens /
  check:debt，仓内无直接执行引用），shebang 本就用不上。
  同目录 audit-css-cascade / check-design-tokens 仍有 shebang，
  但无测试 import 它们，本批不动；日后给它们加 import 型测试须同样去 shebang。

### 2. `ToolCatalog.test.tsx`「opens a tool detail from a list card」（测试过期，修测试）

- 现象：`TypeError: Cannot read properties of null (reading 'useState')`，
  栈在 `usePrefersReducedMotion` ← `ToolCatalogList`。
- 根因：该用例直调 `ToolCatalogList({...})` 取元素树找卡片 onClick，
  不经 React 渲染器；组件后来（359876495「reduced 非响应式读取换 hook」
  等动效批）顶层加了 `usePrefersReducedMotion` 与 `useListItemMotion`
  两个 hook，直调时 dispatcher 为 null。组件现行契约无误，是测试写法过期。
- 处置：测试文件 mock 叶子 hook `@/hooks/usePrefersReducedMotion`
  为纯函数返回 false（与 node 环境无 matchMedia 时真实返回值一致；
  `useListItemMotion` 内部也只调它）。原断言（卡片存在、点击回调
  收到该工具）一字未改。

### 3. `src/main.test.ts`「挂载应用到 #root」（环境/时序 flaky，修测试隔离）

- 现象：全量并行跑超时 5000ms（5013ms），单跑约 1115ms 通过。
- 根因：用例只 mock 了 App 与 react-dom/client，`import('./main')`
  仍静态拉入口全部副作用依赖：lib/motion（→ motion/react）、
  lib/theme、disableDevtools 及 6 个样式表（经 Tailwind 插件 transform，
  是耗时大头）。并行负载下 import 超过默认超时，与挂载逻辑无关。
- 处置：mock 上述副作用依赖与样式表为空模块，并新增断言
  `initTheme` / `installPageVisibilityGate` 各被调用 1 次
  （入口契约只增不减）；createRoot/render 原断言不变。
  单跑耗时 1115ms → 30ms，不再对并行负载敏感，未改超时值。

### 验证（本批改动后实跑）

- 全量 vitest：Test Files 314 passed（314）；
  Tests 2370 passed / 0 failed / 0 skipped（2370，
  含恢复计入的 check-ui-debt 4 条）。批次E 可将 CI vitest 转阻塞。
- `pnpm lint`：0 errors / 125 warnings（存量 warning，
  改动三文件无新增）。
- `npx tsc -b`：退出码 0。
- `pnpm check:tokens`：通过，计数与基线持平
  （design tokens 0 violations；ui debt 七项均等于基线），
  未抬任何基线。
- lockfile 未变动（frozen-lockfile 安装）。
