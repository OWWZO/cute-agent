#!/usr/bin/env bash
set -euo pipefail

# 仅允许 root 执行，避免 /etc 与 /opt 写入权限问题。
if [[ "$(id -u)" -ne 0 ]]; then
  echo "请使用 sudo bash bootstrap-ubuntu.sh 执行"
  exit 1
fi

export DEBIAN_FRONTEND=noninteractive

apt update
apt install -y nginx openjdk-17-jre-headless python3 python3-pip python3-venv curl tar rsync

# Ubuntu 22.04 上直接使用 pip 安装 uv，满足 reactor-tool 的依赖同步。
python3 -m pip install -U pip
python3 -m pip install uv

systemctl enable nginx

echo "基础环境安装完成。"
