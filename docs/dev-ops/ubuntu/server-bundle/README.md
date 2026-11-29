# 服务器部署包

这个目录的目标是：**整目录复制到 Ubuntu 22.04 服务器后，只修改一个 `deploy.env`，再执行脚本即可完成部署。**

## 目录结构

```text
server-bundle/
├── bootstrap-ubuntu.sh          # 首次装机脚本：安装 Java / Python / Nginx / uv
├── deploy.env.example           # 唯一需要修改的参数模板
├── install.sh                   # 渲染配置、复制产物、安装 systemd 与 nginx
├── render_templates.py          # 模板渲染脚本
└── templates/
    ├── application-prod.yml.tmpl
    ├── reactor-tool.env.tmpl
    ├── reactor-agent.conf.tmpl
    ├── reactor-agent.service.tmpl
    └── reactor-tool.service.tmpl
```

部署产物不再长期放在 `docs/` 里。`fill-payload.ps1` 会生成到：

```text
build/server-bundle-payload/payload/
├── backend/
├── ui-dist/
├── cute-tool/
└── certs/
```

上传服务器前，把 `build/server-bundle-payload/payload` 复制到
`docs/dev-ops/ubuntu/server-bundle/payload`，再整体上传 `server-bundle`。

## 使用方式

### 1. 本地准备产物

```bash
mvn clean package -pl Cute-agent-app -am -DskipTests
cd ui
pnpm build
```

### 2. 本地填充 payload

在仓库根目录执行：

```powershell
powershell -NoProfile -File fill-payload.ps1
```

脚本会读取 `Cute-agent-app/target/Cute-agent-app.jar`、`ui/dist/`、
`cute-tool/` 和证书目录，生成到 `build/server-bundle-payload/payload/`。
证书默认从 `C:\Users\WWZ\Downloads\owwzo-top-cert` 读取，可用 `-CertDir` 覆盖。

### 3. 修改参数文件

复制：

```bash
cp deploy.env.example deploy.env
```

只改 `deploy.env` 里的真实参数：

- MySQL 用户名/密码/库名
- OpenAI 兼容网关和 API Key
- DashScope API Key
- 是否启用 ES / Qdrant

### 4. 上传整个目录到服务器

例如上传到：

```text
/root/reactor-deploy/server-bundle
```

### 5. 服务器执行

首次部署：

```bash
cd /root/reactor-deploy/server-bundle
sudo bash bootstrap-ubuntu.sh
sudo cp deploy.env.example deploy.env
sudo vim deploy.env
sudo bash install.sh
```

`install.sh` 会自动完成这些初始化动作：

- 创建工具服务的 `.venv`（服务器目录仍沿用历史 `reactor-tool` 命名）
- 执行 `uv sync`
- 初始化 `autobots.db` 及其表结构
- 创建 `FILE_SAVE_PATH` 文件落盘目录

### 6. 验证

```bash
systemctl status reactor-tool --no-pager
systemctl status reactor-agent --no-pager
nginx -t
curl http://127.0.0.1:8100/web/health
curl -I https://owwzo.top
```

## 说明

- 默认域名已经预设为 `owwzo.top`
- 默认证书文件名已经预设为：
  - `_.owwzo.top.pem`
  - `_.owwzo.top.key`
- 当前模板已经去掉 `pgvector/PostgreSQL` 依赖假设，按你当前主链路只保留：
  - `MySQL`
  - `Spring Boot`
  - `cute-tool` / 服务器历史目录 `reactor-tool`
  - `Nginx`
