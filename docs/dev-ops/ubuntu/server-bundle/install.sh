#!/usr/bin/env bash
set -euo pipefail

if [[ "$(id -u)" -ne 0 ]]; then
  echo "请使用 sudo bash install.sh 执行"
  exit 1
fi

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

if [[ ! -f "$SCRIPT_DIR/deploy.env" ]]; then
  echo "未找到 deploy.env，请先从 deploy.env.example 复制一份并填写参数"
  exit 1
fi

set -a
source "$SCRIPT_DIR/deploy.env"
set +a

UV_BIN="$(command -v uv || true)"
if [[ -z "$UV_BIN" ]]; then
  echo "未找到 uv，请先执行 bootstrap-ubuntu.sh 安装基础环境"
  exit 1
fi

require_file() {
  local target="$1"
  if [[ ! -e "$target" ]]; then
    echo "缺少文件或目录: $target"
    exit 1
  fi
}

# 兼容新旧产物命名：新脚本生成 Cute-agent/cute-tool，旧包仍是 Reactor 命名。
PAYLOAD_JAR="$SCRIPT_DIR/payload/backend/Cute-agent-app.jar"
if [[ ! -f "$PAYLOAD_JAR" ]]; then
  PAYLOAD_JAR="$SCRIPT_DIR/payload/backend/Reactor-agent-app.jar"
fi
PAYLOAD_TOOL="$SCRIPT_DIR/payload/cute-tool"
if [[ ! -d "$PAYLOAD_TOOL" ]]; then
  PAYLOAD_TOOL="$SCRIPT_DIR/payload/reactor-tool"
fi

# 校验必须存在的部署产物。
require_file "$PAYLOAD_JAR"
require_file "$SCRIPT_DIR/payload/ui-dist"
require_file "$PAYLOAD_TOOL"
require_file "$SCRIPT_DIR/payload/certs/$CERT_PEM_NAME"
require_file "$SCRIPT_DIR/payload/certs/$CERT_KEY_NAME"

# 创建服务器目录。
mkdir -p "$APP_ROOT/backend/config" "$APP_ROOT/backend/runtime" "$APP_ROOT/ui/dist" "$APP_ROOT/reactor-tool"
mkdir -p "/etc/nginx/ssl/$DOMAIN" "/etc/nginx/sites-available" "/etc/nginx/sites-enabled"

# 复制部署产物。
cp -f "$PAYLOAD_JAR" "$APP_ROOT/backend/Reactor-agent-app.jar"
rsync -a --delete "$SCRIPT_DIR/payload/ui-dist/" "$APP_ROOT/ui/dist/"
rsync -a --delete "$PAYLOAD_TOOL/" "$APP_ROOT/reactor-tool/"
cp -f "$SCRIPT_DIR/payload/certs/$CERT_PEM_NAME" "/etc/nginx/ssl/$DOMAIN/$CERT_PEM_NAME"
cp -f "$SCRIPT_DIR/payload/certs/$CERT_KEY_NAME" "/etc/nginx/ssl/$DOMAIN/$CERT_KEY_NAME"
chmod 644 "/etc/nginx/ssl/$DOMAIN/$CERT_PEM_NAME"
chmod 600 "/etc/nginx/ssl/$DOMAIN/$CERT_KEY_NAME"

# 渲染模板文件。
python3 "$SCRIPT_DIR/render_templates.py" \
  --template "$SCRIPT_DIR/templates/application-prod.yml.tmpl" \
  --output "$APP_ROOT/backend/config/application-prod.yml" \
  --env-file "$SCRIPT_DIR/deploy.env"

python3 "$SCRIPT_DIR/render_templates.py" \
  --template "$SCRIPT_DIR/templates/reactor-tool.env.tmpl" \
  --output "$APP_ROOT/reactor-tool/.env" \
  --env-file "$SCRIPT_DIR/deploy.env"

python3 "$SCRIPT_DIR/render_templates.py" \
  --template "$SCRIPT_DIR/templates/reactor-agent.conf.tmpl" \
  --output "/etc/nginx/sites-available/reactor-agent.conf" \
  --env-file "$SCRIPT_DIR/deploy.env"

python3 "$SCRIPT_DIR/render_templates.py" \
  --template "$SCRIPT_DIR/templates/reactor-agent.service.tmpl" \
  --output "/etc/systemd/system/reactor-agent.service" \
  --env-file "$SCRIPT_DIR/deploy.env"

python3 "$SCRIPT_DIR/render_templates.py" \
  --template "$SCRIPT_DIR/templates/reactor-tool.service.tmpl" \
  --output "/etc/systemd/system/reactor-tool.service" \
  --env-file "$SCRIPT_DIR/deploy.env"

# 先收敛目录权限，再以运行账户创建虚拟环境。
mkdir -p "$FILE_SAVE_PATH"
mkdir -p "$(dirname "$TOOL_SQLITE_DB_PATH")"
mkdir -p "$(dirname "$MRAG_SQLITE_PATH")"
mkdir -p "$APP_ROOT/.uv-cache" "$APP_ROOT/.uv-python"
chown -R "$APP_USER:$APP_GROUP" "$APP_ROOT"

# 使用运行账户执行 uv sync，避免 .venv 的解释器指向 /root 下的 uv 运行时。
runuser -u "$APP_USER" -- env \
  HOME="$APP_ROOT" \
  UV_CACHE_DIR="$APP_ROOT/.uv-cache" \
  UV_PYTHON_INSTALL_DIR="$APP_ROOT/.uv-python" \
  UV_HTTP_TIMEOUT="${UV_HTTP_TIMEOUT:-300}" \
  bash -lc "cd '$APP_ROOT/reactor-tool' && '$UV_BIN' sync"

# 初始化文件索引 SQLite，避免首次请求时因缺表失败。
runuser -u "$APP_USER" -- env \
  HOME="$APP_ROOT" \
  SQLITE_DB_PATH="$TOOL_SQLITE_DB_PATH" \
  bash -lc "cd '$APP_ROOT/reactor-tool' && . .venv/bin/activate && python -m reactor_tool.db.db_engine"

# 安装并启用 nginx 站点。
ln -sf /etc/nginx/sites-available/reactor-agent.conf /etc/nginx/sites-enabled/reactor-agent.conf
rm -f /etc/nginx/sites-enabled/default

nginx -t
systemctl daemon-reload
systemctl enable reactor-tool reactor-agent nginx
systemctl restart reactor-tool
systemctl restart reactor-agent
systemctl reload nginx

cat <<EOF
部署完成。

可用检查命令：
  systemctl status reactor-tool --no-pager
  systemctl status reactor-agent --no-pager
  journalctl -u reactor-tool -f
  journalctl -u reactor-agent -f
  curl http://127.0.0.1:${APP_PORT}/web/health
  curl -I https://${DOMAIN}
EOF
