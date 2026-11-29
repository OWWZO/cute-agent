# Ubuntu 22.04 部署说明

本目录提供 `Cute-agent` 在 Ubuntu 22.04 云服务器上的一套最小可用部署模板；部分服务器目录和 systemd 文件名沿用历史 `reactor-*` 命名。
当前模板已经按域名 `owwzo.top` 和你提供的 Nginx 证书文件名做了默认值收敛。

## 目录说明

- `nginx/reactor-agent.conf`
  - Nginx 站点配置
  - 对外提供 `80/443`
  - 同域反代后端 `8100` 和 `reactor-tool` `1601`
- `systemd/reactor-agent.service`
  - Spring Boot 后端服务
- `systemd/reactor-tool.service`
  - Python `reactor-tool` 服务
- `env/ui.env.production.example`
  - 前端生产构建环境变量模板
- `env/reactor-tool.env.example`
  - `reactor-tool` 运行环境变量模板
- `env/reactor-agent-prod.yml.example`
  - 后端生产配置模板

## 建议服务器目录

```text
/opt/reactor/
├── backend/
│   ├── Reactor-agent-app.jar
│   ├── config/
│   │   └── application-prod.yml
│   ├── logs/
│   └── runtime/
│       └── skills/
├── ui/
│   └── dist/
└── reactor-tool/
    ├── .env
    ├── .venv/
    ├── server.py
    ├── skilloutput/
    └── file_db_dir/
```

## 推荐启动端口

- Nginx: `80 / 443`
- Spring Boot: `127.0.0.1:8100`
- reactor-tool: `127.0.0.1:1601`
- MySQL: `127.0.0.1:3306` 或内网数据库地址

## 当前域名与证书

- 域名：`owwzo.top`
- 建议证书部署目录：`/etc/nginx/ssl/owwzo.top/`
- 证书文件名：
  - `_.owwzo.top.pem`
  - `_.owwzo.top.key`

可在 Windows 本地先解压：

```powershell
tar -xvf "C:\Users\WWZ\Downloads\_.owwzo.top_nginx_rsa.tar.gz" -C C:\Users\WWZ\Downloads\owwzo-top-cert
```

然后上传到 Linux：

```bash
sudo mkdir -p /etc/nginx/ssl/owwzo.top
sudo cp _.owwzo.top.pem /etc/nginx/ssl/owwzo.top/
sudo cp _.owwzo.top.key /etc/nginx/ssl/owwzo.top/
sudo chmod 600 /etc/nginx/ssl/owwzo.top/_.owwzo.top.key
sudo chmod 644 /etc/nginx/ssl/owwzo.top/_.owwzo.top.pem
```

## 部署步骤

### 1. 上传产物

- 后端 Jar 上传到 `/opt/reactor/backend/Reactor-agent-app.jar`
- 前端 `ui/dist` 上传到 `/opt/reactor/ui/dist`
- `reactor-tool` 上传到 `/opt/reactor/reactor-tool`

### 2. 配置后端

- 复制 `env/reactor-agent-prod.yml.example` 到 `/opt/reactor/backend/config/application-prod.yml`
- 按实际 MySQL、模型网关、Qdrant、ES 地址填值

### 3. 配置 reactor-tool

- 复制 `env/reactor-tool.env.example` 到 `/opt/reactor/reactor-tool/.env`
- 至少补齐 `OPENAI_API_KEY`、`OPENAI_BASE_URL`、`DASHSCOPE_API_KEY`
- 把 `FILE_SERVER_URL` 改成公网 HTTPS 地址：
  - `https://owwzo.top/tool/v1/file_tool`

### 4. 构建前端

生产环境建议使用：

```env
SERVICE_BASE_URL=
REACTOR_TOOL_BASE_URL=https://owwzo.top/tool
VITE_Mrag_TOOL_URL=https://owwzo.top/tool
```

然后重新执行：

```bash
cd ui
pnpm build
```

### 5. 安装 systemd 服务

```bash
sudo cp docs/dev-ops/ubuntu/systemd/reactor-agent.service /etc/systemd/system/
sudo cp docs/dev-ops/ubuntu/systemd/reactor-tool.service /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable reactor-agent reactor-tool
sudo systemctl start reactor-tool
sudo systemctl start reactor-agent
```

### 6. 安装 Nginx 配置

```bash
sudo cp docs/dev-ops/ubuntu/nginx/reactor-agent.conf /etc/nginx/sites-available/reactor-agent.conf
sudo ln -s /etc/nginx/sites-available/reactor-agent.conf /etc/nginx/sites-enabled/reactor-agent.conf
sudo nginx -t
sudo systemctl reload nginx
```

## 验证命令

```bash
curl http://127.0.0.1:8100/web/health
curl http://127.0.0.1:1601/docs
curl -I https://owwzo.top
curl -I https://owwzo.top/web/health
```

## 注意事项

- 后端必须显式使用 `prod` 启动，不能沿用仓库默认 `dev`
- 前端生产包不能继续写死 `http://127.0.0.1:8100`
- `reactor-tool` 的 `FILE_SERVER_URL` 必须是公网可访问的 HTTPS 地址
- SSE 反代必须关闭 `proxy_buffering`
- `8100`、`1601`、`3306` 不建议直接暴露公网
