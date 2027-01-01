# Java 直读 Home 迁移 Python 任务计划

> 日期：2026-12-31
> 基准：王电脑 `D:\Java Code\ai-agent\Cute-agent` master `0675c274e`
> 批准：王 2026-12-31 17:53「那你就按你这个计划来改吧。先分三批，一批一批的来改。然后改完之后来进行真实的验收，进行测试。」
> 范围外：本地 Bash/Shell 先不管（王 2026-12-31 17:47 明确）；顶部黑色状态条先不用管。

## 1. 背景与目标

共享根目录迁移后，文件系统真相与主链路在 Python（cute-tool）：
workspace 六工具、文件面板、上传/预览/下载字节直连均已走 Home API，
协议面只有 owner + Home 相对路径。

但 Java 仍握着 Home 物理根派生能力（`homePhysicalRoot()`，
`CUTE_HOME_ROOT/<userId>/home`），周边一圈工具仍同机直读直写 Home。
代码注释自认「同机本地通道」「双机部署时这些消费方须与 Python 同机
或改走 Home API」（`WorkspacePaths.java:7-10`）。
现在分机（4C4G Java + 2C4G Python），这一圈会直接断。

目标：Java 不再直读直写用户 Home，只做签票、调度、登记；
Home 字节读写全部经 Python Home API / 流式上传接口。
改完后 Java 侧 grep 不到用户 Home 物理路径的活代码消费
（本地 Bash/Shell 除外，见 §6）。

通俗版：主干已经走 Python，现在把生图、报告、附件、CLI 产物
这些「Java 自己伸手进 Home 文件夹」的旁路，全部改成
「把字节流式递给 Python，由 Python 落进 Home」。

## 2. 现状清单（2026-12-31 实查 master `0675c274e`）

已完全走 Python（不动）：

- workspace read/write/edit/list/glob/grep + cd：经 `HomeFileClient`
  → `CuteToolHomeFileClient` 调 Python `/v1/home/*`，
  Home 不可用直接报错，不降级本地路径。
- 文件面板 tree/listLayer/homeVersion/changeCwd：走 Home API。
- 上传/预览/下载：Java 只签票、查 `file_record`、调 Python verify；
  字节浏览器直连 Python，content 接口 302 到 Python 签名 URL。
  预览票不过期（王 2026-12-30 定），上传票与 file_download 仍 900 秒。
- CodeMode Home 模式读写、用户技能 list/read、产物登记确认删中转。

仍直读/直写用户 Home（本计划要清的，全部是活代码）：

| # | 位置 | 直读行为 | 批次 |
|---|---|---|---|
| 1 | `WorkspaceFileApplicationService.stat()` → `LocalFsWorkspaceProvider/Store` | `/files/stat` 本地 `readAttributes`，没走已有的 `homeFileClient.stat` | 一 |
| 2 | `WorkspaceArchiveApplicationService` → `LocalFsWorkspaceProvider.writeArchive` | 整包下载 Java 本地 `Files.walk` + `Files.copy` 打 zip | 一 |
| 3 | `CanvasPublishTool` | 本地 `Files.size/isRegularFile/toRealPath` 校验（内容已走 Python 签名 URL） | 一 |
| 4 | `CodeInterpreterTool` | 本地 `Files.list` 列 Home 根文件名 | 一 |
| 5 | `WorkspaceService.resolveAndEnsureHomeRoot` / `AbstractWorkspacePathTool.requireCwdRoot` | Java 本地 `createDirectories` 建 Home/workspace、cwd 目录 | 一 |
| 6 | `ImageGenerationTool` | 参考图本地 `readAllBytes` 转 data URL；生成图直接 `Files.write` 进 Home | 二 |
| 7 | `DeepSearchTool` | 报告直接 `Files.writeString` 进 Home 再登记 | 二 |
| 8 | `RunSqlTool` | CSV 直接写进 Home/cwd 物理目录，再读回字节上传登记 | 二 |
| 9 | `WorkspaceSessionFileMaterializer` | 会话附件下载后直接写进 Home | 二 |
| 10 | `ToolObservationBudget` | 观察结果直接写 Home `.cute/observations`，本地 list/删旧 | 二 |
| 11 | CLI/Browser/HostCli 捕获链 | cwd 即 Home 物理路径，子进程往 Home 内 capture root 写产物，Java 本地 walk 快照/diff、读 size/probe 后登记 | 三 |
| 12 | Browser/Doc 工具 | 把 Home 物理路径作为 `workspace_root` 传给远端解析器 | 三 |
| 13 | 系统技能库 `runtime/skills` | Java 直接扫/读/装/改/删/威胁扫描/物化（非用户 Home） | 三评估 |
| 14 | `CuteToolFileArtifactAdapter` register 模式 | 只把 `localPath` 发给 Python 让它自己读，共享卷假设 | 三 |
| 15 | 死残留 | `LocalFsWorkspaceStore.list/open` 无调用方、`WorkspaceTextCodec` 文件方法无调用方、CodeMode/Graal 本地模式回退直读直写 | 一顺带删 |

合理保留（不阻塞分机，不动）：

- Java 本地中转/临时文件：CodeMode spool、浏览器视口临时 PNG、
  产物登记读中转字节。
- Java 运营文件：热点快照、favicon 缓存、JWT 密钥、Channel 锁等，
  与用户 Home 无关。
- 本地 Bash/Shell（`WorkspaceBashExecutor` 本地 ProcessBuilder
  在 Home 物理 cwd 执行）：王明确先不管，见 §6。

## 3. 总原则

1. **不写临时文件再上传**（王 2026-12-31 17:35 纠正）：
   Java 手里已有字节/流的，直接流式传 Python 接口落 Home；
   只有子进程自己写盘的（CLI/HostCli）才用独立工作夹中转。
2. **路径契约不变**：模型与前端看到的仍是 Home 相对路径
   （`workspace/...`、`memory/...`、`skills/...`、`.cute/...`、根 `MEMORY.md`），
   迁移对模型无感；前端截取补前缀、登记 homePath 精确命中逻辑不动。
3. **不留兼容旧链路**：每批改完删掉对应本地直读代码，
   不新旧双轨、不加开关回退本地。
4. **精准修改**：只碰清单内消费方；无关未提交改动不碰、不卷入提交；
   杂文件（autobots.db、runtime/hotspot/、docs/reports 两报告等）不提交。
5. **一批一验收**：每批改完先定向测试 + 全栈重启健康检查，
   再进下一批；三批全完跑真实浏览器验收（§7）。
6. 提交走 master、Conventional Commits 中文说明、作者 OWWZO +
   Co-authored-by Muse；push 等王点头。

## 4. 第一批：接口换调（Python 已有接口，Java 改调）

做法：Java 不再本地扫盘，改调已有 Home API；删本地实现。

- [ ] `/files/stat` 改走 `homeFileClient.stat`，删
      `LocalFsWorkspaceProvider/Store` 的 stat 本地实现。
- [ ] 整包下载：Python 侧新增/确认 archive 流式打包接口
      （按 owner + 相对路径 walk Home、流式 zip 输出、黑名单同面板口径：
      node_modules/target/.git/.venv/dist/build 与 `.cute/tmp|trash|worktrees`
      不打包，`.cute/artifacts` 可打包）；Java 只签票/转发流，
      不本地 walk/copy。接口不存在则本批在 Python 补齐，带测试。
- [ ] `CanvasPublishTool` 校验改走 Home API stat（size/isRegularFile），
      删 `toRealPath` 物理路径校验，路径守卫以 Home 为界在 Python 侧。
- [ ] `CodeInterpreterTool` 列 Home 根改走 Home API list。
- [ ] 建 Home/workspace/cwd 目录改走 Python mkdir 接口
      （幂等：已存在不报错）；Java 不再 `createDirectories` 用户 Home。
- [ ] 删死残留：`LocalFsWorkspaceStore.list/open` 无调用方方法、
      `WorkspaceTextCodec` 文件读写方法；CodeMode/Graal 本地模式回退
      评估后删除或显式报错（无 Home 身份不直读本地）。
- [ ] grep 复查：本批涉及文件不再引用 `homePhysicalRoot()`；
      剩余引用只应剩第二、三批与本地 Bash。

验证：

- Java 定向测试（stat/archive/canvas/code-interpreter/workspace 路径）先红后绿。
- Python archive 接口测试（如新增）：黑名单不进包、相对结构保持、
  大文件流式不全量进内存。
- 接口实测：stat 返回与改前一致；整包下载解压结构与 Home 一致、
  黑名单目录不在包内；不存在路径报错口径不变。

## 5. 第二批：流式上传（字节直传 Python 落 Home，不写临时文件）

做法：Java 拿到字节/流后，直接调 Python 流式登记/写入接口
（复用已有 `registerArtifactStream` / transfer 通道，
不足则补「按 owner + Home 相对路径流式写入」接口）：
边传边哈希、原子落位、记账进 `home_file`/`home_change`，
返回 homePath + 带票 previewUrl。单文件上限口径与现有登记一致，
超限显式报错不静默截断。

- [ ] `ImageGenerationTool`：生成图字节流式写 Home 指定相对路径；
      参考图改经 Home API 读（Range/流式）转 data URL，
      不本地 `readAllBytes`。生图历史 owner 隔离与按请求身份重签不动。
- [ ] `DeepSearchTool`：报告字符串/流直接写 Home 相对路径并登记，
      删 `Files.writeString`。
- [ ] `RunSqlTool`：CSV 生成即流式上传登记，删「先写 Home 再读回」往返。
- [ ] `WorkspaceSessionFileMaterializer`：附件下载流直传 Python
      落 `workspace/uploads/`（或原相对路径），不落 Java 本地 Home。
- [ ] `ToolObservationBudget`：观察结果流式写 `.cute/observations`；
      清旧改走 Home API list/delete（或 Python 侧保留策略），
      不本地 list/删。
- [ ] 统一登记返回：homePath、previewUrl 带票、file_record 状态
      `pending → ready` 口径与现有直连一致；失败不留半成品文件
      （Python 原子落位保证），Java 侧报错透传不标绿。

验证：

- 每工具定向测试：落点相对路径、登记记账、previewUrl 可打开、
  跨用户隔离（owner 不串）。
- 大文件流式实测：生图/CSV 大体积不全量进 Java 内存
  （观察堆/耗时），超限显式报错。
- 接口实测：五条链路各真跑一次，文件出现在文件面板、
  跨会话可见、E2B 同步能增量带走（home_change 有记录）。

## 6. 第三批：CLI 独立工作夹打包登记 + 收尾

王定案（2026-12-31 17:47–17:53）：CLI/HostCli 用独立工作夹机制，
产物打包流式登记同步到 Python 端；保持整个相对结构，
路径对应到 Python 端 Home，对大模型无感。

做法：

- [ ] CLI/Browser/HostCli 捕获链：子进程 cwd 改为 Java 本地
      独立临时工作夹（按 session/capture 隔离，结构镜像 Home 相对路径，
      如 `<tmp>/<captureId>/workspace/...`、`.cute/artifacts/<tool>/<captureId>/`）；
      执行前快照、执行后 diff 只在工作夹内做，不再 walk Home。
- [ ] 产物按相对路径打包流式传 Python 登记：原样落进 Home 对应目录，
      登记确认后删工作夹；静默写工作夹外仍靠对账记账的口径保留，
      但对账范围收窄到工作夹。
- [ ] 执行时需读 Home 已有文件的场景：按需经 Home API 拉取相关文件/
      目录进工作夹（只拉引用到的，不全量同步 Home）；
      拉取清单与黑名单口径写明，拉不到显式报错不静默空跑。
      bsk `screenshot` 的 `--out` 注入改指工作夹内相对路径。
- [ ] Browser/Doc 工具：不再传 Home 物理路径 `workspace_root`，
      改传 owner + Home 相对路径，或字节流；远端解析器需要的
      文件经 Home API 取。
- [ ] `CuteToolFileArtifactAdapter` register 模式（发 localPath 让
      Python 自己读）退役：统一 upload 流式模式，删共享卷假设。
- [x] 系统技能库 `runtime/skills` 评估二选一并记录结论：
      留 Java 本地（与用户 Home 无关，分机时随 Java 部署）或迁 Python；
      王未拍板前不擅自迁，评估结论写回本文档。
      评估结论（2026-12-31 第三批）：留本地、随部署走，不迁 Python。
      理由：`runtime/skills` 是仓库资产（约 27 个系统技能），Java 扫/读
      做提示词与技能视图、Python 推送进沙箱，两边各带一份只读仓库
      副本即可；用户技能已在 Home 并走 Python。迁 Python 需新增
      list/read/install/威胁扫描/物化 API，收益低风险高。第三批已
      停传物理 `skillLibraryRoot`，Python 用自有 `runtime/skills`
      副本或本机 `SKILL_LIBRARY_ROOT`/`SKILL_DIR` 配置。
- [ ] 全量 grep 收尾：Java 活代码引用 `homePhysicalRoot()` /
      用户 Home 物理路径的，只剩本地 Bash/Shell 一处（见下）；
      `WorkspacePaths` 注释更新为新口径。

本地 Bash/Shell（范围外）：

- `WorkspaceBashExecutor` 本地 ProcessBuilder 在 Home 物理 cwd 执行，
  王明确先不管。本计划不改它；分机部署前需单独决策
  （搬 Python 节点执行 / E2B / 保留同机），在此登记不遗忘。

验证：

- CLI 真跑：bsk screenshot、HostCli 产物落 Home 对应相对路径，
  文件面板可见、嵌图预览正常、登记无重复。
- 结构保持：多层目录产物打包后相对结构与工作夹一致，
  模型终答路径与改前一致（Home 相对、无物理前缀）。
- 读已有文件场景：CLI 读 Home 已有文件能拉到；拉不到报错可见。
- 工作夹清理：成功/失败/超时后临时夹均删除，不残留。

## 7. 真实验收（王要求：改完真实浏览器验收 + 测试）

三批全完、全栈重启（前端 3000 / Java 8100 / cute-tool 1601/1602
四端口健康）后，按王口径跑真实浏览器验收：
模拟用户走整体流程，不要代码验收代替。

验收清单：

- [ ] 新建会话写报告 + 图表：嵌图、Markdown 预览、终态预览定位正常。
- [ ] 生图：生成图落 Home、历史显示、跨会话可见。
- [ ] DeepSearch/RunSql 各真跑一次：报告/CSV 落点与预览正常。
- [ ] 附件上传 + 会话附件物化：文件面板可见、预览正常。
- [ ] CLI 浏览器工具操纵本机浏览器：列标签页等真跑，
      不再出现协议类失败；bsk screenshot 产物预览正常。
- [ ] 文件面板：stat、整包下载解压结构、逐层展开、刷新恢复正常。
- [ ] 跨会话共享、硬刷新旧会话预览/嵌图不失效（预览不过期口径）。
- [ ] 影响面：同名文件不串图、改文件预览自动刷新、子 Agent 产物。
- [ ] 全量测试：Java / Python / 前端相关套件跑完，
      既有失败与新增失败分开报告，不把既有失败算成本次回归。
- [ ] grep 终查：Java 用户 Home 物理路径活引用只剩本地 Bash；
      结果贴回本文档验收记录。

验收环境说明：localhost 分工照旧——ego lite 开标签页，
浏览器扩展接管操作；扩展离线时先请王打开并确认在线。
顶部黑色状态条不验收、不修。

## 8. 风险与挂账

- Python archive/流式写入接口若需新增，注意 2C4G 节点内存：
  全程流式，不全量进内存；与 CodeMode 300MB 单次上限口径对齐。
- CLI 按需拉取漏文件会导致执行结果与同机时代不一致：
  拉取范围宁可显式报错，不静默降级。
- owner→节点映射仍未做（分机阻塞项，与本计划并行挂账）；
  本计划只清 Java 直读，不含双机部署本身。
- cute-tool 单 worker / 跨进程锁、服务器装 rg、0600 权限、
  `CUTE_HOME_ROOT` 绝对路径等部署清单项照旧挂账，
  见 `docs/architecture/home-deployment-checklist.md`。
- 存量数据不迁移：已落 Home 的文件原样保留，
  本计划只改写入/读取通道，不动存量结构。

## 9. 执行顺序与汇报

1. 第一批接口换调 → 定向测试 + 接口实测 → 提交 master。
2. 第二批流式上传 → 定向测试 + 五链路实测 → 提交 master。
3. 第三批 CLI 工作夹 + 收尾 grep → CLI 真跑验证 → 提交 master。
4. 全栈重启 → 真实浏览器验收（§7）→ 逐项汇报：
   原来什么样、为什么改、怎么改、现在能看到什么；
   未测满项明说，不报成已修好。
5. push 等王点头；本文档验收记录随批更新。
