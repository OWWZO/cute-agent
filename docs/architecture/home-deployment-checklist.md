---
title: 共享 Home 部署前清单
type: explanation
status: active
owner: wwz
created: 2026-12-29
last_reviewed: 2026-12-29
verified_commit: 81247fc11
scope: java + cute-tool home deployment
source_zread:
supersedes:
superseded_by:
---

# 共享 Home 部署前清单（阶段 6）

> 状态：本地清理已完成（旧链路删除、存量 `skilloutput` 全量丢弃）；
> 双机部署验收**未做**，等服务器信息与批准后按本清单逐项执行并留证据。
> 本清单只钉死部署口径，不代表已部署。

## 拓扑口径

- Java（编排/会话/SSE）与 Python cute-tool（Home 文件服务唯一真相）分机：
  Home 真相只在 Python 节点磁盘，Java 不直碰文件系统（同机本地通道
  见下「同机物理通道」一节，分机时逐个切走或下线）。
- Python 内部 Home API 只走内网 + HMAC；公网只暴露文件传输入口
  （签名票据），内部 API 不出内网。
- Python 宕机降级：文件工具明确报错（`home_unavailable`），不回退旧
  本地链；聊天主链不受影响。

## 逐项清单

### 1. 单 worker 锁死（CAS 进程内）

- Home 写 CAS 锁是进程内锁，多 worker 会失效。部署必须单 worker
  （uvicorn `--workers 1`），或先落地文件锁再扩 worker。
- 验证：进程参数截图/命令输出留档；并发写同一文件冲突用例跑通。

### 2. ripgrep 安装验证（不打包、只认 PATH）

- `rg` 不随包分发，Home grep 主引擎只认 PATH 上的 `rg`
  （或 `CUTE_RG_PATH` 显式指定）。
- 按目标机架构（x86_64 / aarch64）装对应 rg，部署后在运行用户下
  执行 `rg --version` 留档；无 rg 时走 Python fallback（慢但可用），
  不得静默当主引擎已生效。

### 3. 文件权限 0600 与运行用户

- Home 新文件默认 0600；运行用户必须是 Home 目录属主，目录 0700。
- 验证：新建文件 `stat` 权限留档；Java 侧同机通道若保留，运行用户
  须能读同一 Home，否则切走。

### 4. `CUTE_HOME_ROOT` 绝对路径且双端同值

- 必须是绝对路径（相对路径随 cwd 漂移）；Java 配置
  `autobots.autoagent.workspace.home-root` 与 Python 环境变量
  `CUTE_HOME_ROOT` 指向同一目录（同机）或各自节点口径写清（分机时
  Java 侧只作逻辑派生，不读盘）。
- docker-compose 已统一 `CUTE_HOME_ROOT=/data/home-data`、共享卷
  `cute-data:/data`；旧 `/data/skilloutput` 与 `WORKSPACE_ROOT` /
  `FILE_SAVE_PATH` 已删除，不得再加回。

### 5. 协议版本

- Java `HomeFileClient` 与 Python Home API 协议版本对齐后再切流量；
  升级顺序：先 Python 后 Java，旧 Java 不得连新协议。
- 验证：health/版本端点输出留档，六工具冒烟（read/write/edit/list/
  glob/grep）各一次。

### 6. 备份最低限度

- Home 目录与 Python SQLite 索引/变更日志**成套**备份（只备文件不备
  索引会丢 version/记账）；备份频率与保留期写进运维记录。
- 恢复演练至少一次：恢复后 home_version 探针与文件列表一致。

### 7. 同步黑名单维护

- E2B 全 Home 同步黑名单（依赖/编译产物/密钥/`.cute/tmp|trash|
  worktrees` 不同步，`.cute/artifacts` 同步）改动须同步更新
  `docs/reference/cute-tool-runtime-contracts.md` 与黄金用例；
  单文件同步上限 100MB、上传上限 500MB 口径不变。

### 8. 存量与死链

- 存量 `skilloutput` 全量丢弃不迁移（已拍板）；旧会话文件链接死链
  优雅降级（按不存在处理，不建空目录、不拼旧路径）。
- visitor/无 Home 身份：文件工具与 E2B 执行明确拒绝，不降级。

## 同机物理通道（分机前须逐个处理）

以下消费方当前按 owner 派生 Home 物理根走同机本地通道
（`AgentContext.homePhysicalRoot()` / `WorkspaceService.resolveHomeRoot`），
`workspaceRoot` 本身只是逻辑标识 `home:<userId>`：

- CLI/浏览器/生图/文档/Canvas/CodeInterpreter/DeepSearch/Code Mode
  等产物与 cwd 消费方；
- `WorkspaceSessionFileMaterializer`（会话文件落 cwd）；
- `LocalFsWorkspaceProvider`（文件面板同机读盘，旧会话返回空降级）。

分机时这些通道要么改走 Home API/直连传输，要么明确下线；
在此之前双机部署不得宣称完成。
