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
