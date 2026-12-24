# 架构降熵 P0 进度（四批汇总）

> 背景与路线图见《Cute架构降熵分析总报告-2026-12-24》（P0 止血四项）。
> 执行分支 `OWWZO/arch-entropy-p0`（worktree `arch-entropy-p0`），
> 四批均已独立提交、**未 push、未合并 master**；合并时机与冲突面见文末待拍板。
> 本文件随批次4 之后单独提交，提交号以 `git log` 为准。

## 批次1：主 CI 门禁

提交：`e7f2dd213`（门禁基线重置）、`1d9b299d2`（新增 CI workflow）。

- `e7f2dd213` 基线重置承认回潮、只许再降：nativeTitle 126→155、
  halfSpacing 544→629、ringAll 62→66、rounded3xl 2→12、
  arbitraryRounded 5→10、audit-css `!important` 0/0→8/5；
  ESLint 存量 23 error 进 `ui/eslint-suppressions.json`；
  另清 tracking 违规 1 处。
- `1d9b299d2` 新增 `.github/workflows/ci.yml`：push master + PR 触发，
  三个 job（frontend / java / cute-tool）。
  - 阻塞：`check:tokens`、`audit:css:check`、`pnpm lint`、`tsc`、前端 build、
    Java BoundaryTest。
  - 报告模式（continue-on-error）：vitest、Java 全量、pytest。
    转阻塞条件：存量清零，或环境型失败显式 exclude/deselect 并登记理由，
    且 CI 连续一周全绿。
- 摸底存量红（落地时本地实测）：vitest 2 failed / 2361；
  Java 全量 3940 用例 18 failures + 43 errors（多为环境型）；
  pytest 9 failed + 2 collection errors。
- CI 未 push、未生效；push 后首次运行结果待观察。

## 批次2：.gitignore 真相源修复

提交：`127b5eddd`（gitignore 修复）、`df58a133b`（docs 入库）。

- `127b5eddd`：`.gitignore` 删除 `/docs/`、`/CLAUDE.md`、`/AGENTS.md`
  忽略；env example 加否定规则放行；修 `application-eval.yml` 双行。
- `df58a133b`：入库此前被 `/docs/` 忽略挡在仓外的 89 个 docs 文档
  （入库前密钥扫描无真密钥；`deploy.env` 不入库、仍被忽略，
  其密钥轮换另见报告 §6）。
- 未动、待王拍板：`specs/` 236 文件约 2.2MB、`openspec/` 180 文件
  约 0.64MB，二选一或宣布本地-only；`/ui/docs/` 仍被忽略、未处理。

## 批次3：边车鉴权

提交：`cd2edd319`。

- cute-tool 全局 HMAC 鉴权：共享密钥环境变量 `CUTE_TOOL_SHARED_SECRET`，
  未配时回退 `CUTE_INTERNAL_EVENT_SECRET`；未配密钥时只放行 loopback；
  默认绑 `127.0.0.1`；Java 侧 OkHttp 拦截器统一签名。
- 残余风险：preview/download 的 GET 豁免签名，签名 URL 方案留后续。
- 王联调需：Java 与 cute-tool 两处填同一密钥，并重启 Java + cute-tool。

## 批次4：守卫补全

提交：`c022bce71`。

### Java 三条白名单规则（`DddArchitectureGuardTest`）

存量逐文件登记白名单，只禁新增；白名单条目已无违规时测试报错
要求删条目，白名单只许减少。计数为 2026-12-24 实查：

| 规则 | 存量 | 说明 / 清理路径 |
| --- | --- | --- |
| trigger 不得 import domain | 41 文件 | trigger pom 未声明 domain 依赖、靠 case 传递偷渡；改经 case 应用服务与 api/types DTO 中转，热点 5 文件随热点独立模块（P3）消失 |
| case 不得 import api（含热点 DTO） | 10 文件 | 旧规则只禁 `api.dto`/`api.response`、变相豁免热点，本批收紧为禁全部 api 包；存量全为热点 DTO，下沉 types 或随热点独立模块迁出 |
| domain 不得 import Spring | 73 文件 | stereotype/beans/transaction 为主；装配注解迁出 domain 改 app 显式注册、事务与工具依赖改构造器注入端口，rag 13 文件随 dataquery 隔离（P3）迁出 |

附带修复：`DddArchitectureGuardTest` 不匹配 CI 的 `*BoundaryTest`
模式、此前进不了 CI 阻塞，本批在 `ci.yml` 中显式列入。

### trigger pom 删除 infrastructure 依赖

trigger main 内 import infrastructure 为 0，但该依赖是 test scope 且
并非冗余：`HotspotMediaContractTest` 真装配 infrastructure 的
`ImageProxyService`/`OgImageRenderer`。处理方式：该测试与共用
`PublicOutletTestFixture` 的另 4 个热点契约测试一并迁到 app
（组装根，包名不变、纯 rename），再删 trigger pom 的
infrastructure test 依赖。契约测试不丢（迁移后 18 用例全绿），
全模块 test-compile 通过。

### 前端 ESLint import 边界

`ui/eslint.config.js` 新增规则（无新依赖，`no-restricted-imports` +
`no-restricted-syntax` 覆盖静态 import、动态 `import()`、inline
`import()` 类型、export-from）：禁 components→pages、
services→pages、types→services、utils→services。

实查存量与处理：

| 反向边 | 实查 | 处理 |
| --- | --- | --- |
| components→pages | 4 条边 / 2 文件（全为 hover/focus 动态预取） | 已修：预载登记抽到 `src/router/preload.ts`，components 调 `preloadWorkspaceView(view)` |
| services→pages | 2 条边 / 2 文件（引页面 types） | 已修：类型下沉 `services/imageGenerationTypes.ts`、`services/mragWorkspaceTypes.ts`，页面 `types.ts` 留 re-export shim，页面内部零改动 |
| types→services | 6 条边 / 1 文件（`types/chat.ts` inline import） | 已修：会话共享类型下沉 `types/conversationSession.ts`，`services/agentConversation.ts` 留 re-export 兼容引用方 |
| utils→services | 17 条边 / 10 文件 | 登记 `ui/eslint-suppressions.json` 只许减少（与 services→utils 15 条构成双向环，拆环要动 request/origin/authTransport 分层，留后续批次）；清后跑 `pnpm exec eslint . --prune-suppressions` 收缩 |

### 验证（批次4）

- 违规演示（演示后已撤销）：Java 给非白名单 trigger 文件加一条
  domain import，`triggerMustNotImportDomainBeyondWhitelist` 报错拦下；
  前端临时文件放静态别名、相对路径、动态 import、inline 类型四种
  components→pages 写法，ESLint 报 4 error 全拦；utils 的
  export-from services 亦被拦。
- BoundaryTest 13 类 37 用例 + `DddArchitectureGuardTest` 9 用例 +
  迁移热点契约测试 18 用例全绿；trigger+app compile 与全模块
  test-compile 通过。
- `pnpm lint` 0 errors（125 warnings 与批次1 基线一致）；
  `tsc -b --force` 通过。

## 存量白名单 / 基线重置清单（只许减少）

- 前端 token/debt/css 基线（批次1 重置值见上）：后续批次冲高会被
  `check:tokens` / `audit:css:check` 拦下，清债后同步下调基线。
- ESLint suppressions：批次1 存量 23 error + 批次4 utils→services
  17 条（10 文件，计数见 `ui/eslint-suppressions.json`）。
- Java 白名单：trigger→domain 41、case→api 10、domain→Spring 73
  （逐文件清单在 `DddArchitectureGuardTest`，过期条目测试会报错）。
- 报告模式存量红：vitest 2、Java 全量 18F+43E、pytest 9F+2 collection
  errors，清零或显式 exclude 后按批次1 条件转阻塞。

## 待王拍板

1. specs 与 openspec 留哪套、是否入库（批次2 未动）。
2. CI push 激活时机；报告模式三套测试转阻塞的时机与存量红清零排期。
3. cute-tool preview/download GET 签名 URL 方案（批次3 残余风险）；
   联调密钥填写与重启由王操作。
4. `/ui/docs/` 忽略是否放行（批次2 未处理）。
5. 本分支合并回 master 的时机：与批次E（主仓库 ui 改动）的冲突面
   主要是 `check-design-tokens.mjs` 基线段与 ui 少量文件
   （eslint 配置/suppressions、router、services/types 下沉文件、
   MessageToolbar/ModelPicker 两处预载调用）。
