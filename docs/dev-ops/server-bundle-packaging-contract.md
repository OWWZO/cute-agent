---
title: Ubuntu server-bundle 打包、填充与模板渲染边界契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: fill-payload + server-bundle payload + template rendering
source_zread:
supersedes:
superseded_by:
---

# Ubuntu server-bundle 打包、填充与模板渲染边界契约

## 它解决什么问题

`fill-payload.ps1` 决定哪些构建产物进入部署包，server-bundle 的 `install.sh` 与 `render_templates.py` 决定这些产物如何落到 Ubuntu 服务器。本文补齐 README 之外的稳定契约：输入、输出、模板变量和产物命名兼容边界。

## 适用范围

- 本地 payload 生成。
- `deploy.env` 到各类配置模板的渲染。
- `install.sh` 对 payload 的校验、复制和服务安装。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `fill-payload.ps1`
  - `docs/dev-ops/ubuntu/server-bundle/render_templates.py`
  - `docs/dev-ops/ubuntu/server-bundle/deploy.env.example`
  - `docs/dev-ops/ubuntu/server-bundle/install.sh`
- 保护测试：
  - 无自动化测试；用 `install.sh` 的 `require_file` 和 `nginx -t` 作为人工保护入口。
- 已知漂移：
  - 服务器目录和 systemd / nginx 文件名仍保留历史 `reactor-*` 命名，但 payload 已兼容 `Cute-agent-app.jar` 与 `cute-tool/`。

## payload 输入与输出

`fill-payload.ps1` 读取：

- `Cute-agent-app/target/Cute-agent-app.jar`
- `ui/dist/`
- `cute-tool/` 的精简集合：`.env_template`、`.gitignore`、`.python-version`、`pyproject.toml`、`uv.lock`、`README.md`、`server.py`、`start.sh`、`start.ps1`、`cute_tool/`、`tests/`
- 证书目录下的 `_.owwzo.top.pem` 与 `_.owwzo.top.key`

输出到 `build/server-bundle-payload/payload/`：

- `backend/Cute-agent-app.jar`
- `ui-dist/`
- `cute-tool/`
- `certs/_.owwzo.top.pem`
- `certs/_.owwzo.top.key`

脚本会先清空四个 payload 子目录，再复制；证书目录默认从 `C:\Users\WWZ\Downloads\owwzo-top-cert` 读取，可通过 `-CertDir` 覆盖。上传前需要把 payload 复制到 `docs/dev-ops/ubuntu/server-bundle/payload`。

## 模板渲染

`deploy.env` 使用简单 `key=value`，忽略空行和注释。`render_templates.py` 把模板中的 `{{VAR_NAME}}` 按 env 替换，写出目标文件，不做类型转换、校验或转义。

`install.sh` 渲染的目标：

- `application-prod.yml`
- `reactor-tool/.env`
- nginx 站点配置
- backend systemd unit
- tool systemd unit

## install.sh 兼容边界

- 优先找 `payload/backend/Cute-agent-app.jar`，找不到再找 `Reactor-agent-app.jar`。
- 优先找 `payload/cute-tool`，找不到再找 `payload/reactor-tool`。
- 服务器目录仍创建 `/opt/reactor/...`，复制后的文件名仍可能是 `Reactor-agent-app.jar` / `reactor-tool/`。
- 必须要求 root、存在 `deploy.env`、存在 `uv`，并校验 backend / ui-dist / tool / certs 全部存在。
- 证书权限：pem `644`，key `600`。

## 关键不变量

- payload 生成不进入 `docs/` 长期目录，只临时复制到 server-bundle。
- 四类 payload 缺一不可：backend、ui-dist、cute-tool、certs。
- cute-tool 只复制运行和测试必需项，不复制整个缓存目录。
- 模板渲染是纯字符串替换，真实密钥只来自 `deploy.env`。
- `uv sync` 必须以运行账户执行，避免 `.venv` 指向 `/root` 下的 uv 运行时。
- nginx 与 systemd 的历史命名不能当作当前 artifact 命名真相源。

## 修改检查清单

- 是否改变 payload 目录名或必需文件？
- 是否改变 cute-tool 精简复制清单？
- 是否改变 `{{VAR_NAME}}` 格式？
- 是否把密钥写入模板或提交到 Git？
- 是否同步更新 `docs/architecture/deployment-view.md`？

## 相关文档

- `docs/dev-ops/ubuntu/server-bundle/README.md`
- `docs/architecture/deployment-view.md`
