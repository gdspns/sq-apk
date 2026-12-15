#!/usr/bin/env bash
set -euo pipefail

# 发卡监听 · 授权服务 一键安装
# 用法：在仓库根目录运行  ./deploy/install.sh <域名>
#   例：./deploy/install.sh sq.92fk.top
# 前提：本脚本所在仓库的 server/ 目录会被拷贝到服务器（当前机器）部署。

DOMAIN="${1:-}"
APP_NAME="sqapk"
APP_DIR="/opt/${APP_NAME}"
PORT="${PORT:-8787}"

if [[ -z "$DOMAIN" ]]; then
  read -r -p "请输入域名(不带 http/https，如 sq.92fk.top): " DOMAIN
fi
[[ -n "$DOMAIN" ]] || { echo "缺少域名"; exit 1; }

SRC_DIR="$(cd "$(dirname "$0")/.." && pwd)/server"
[[ -d "$SRC_DIR" ]] || { echo "找不到 server/ 源码目录：$SRC_DIR"; exit 1; }

echo "[1/6] 检查/安装 Node.js ..."
if ! command -v node >/dev/null 2>&1; then
  apt-get update -y >/dev/null
  apt-get install -y nodejs npm >/dev/null
fi
NODE_BIN="$(command -v node)"
echo "  node: $("$NODE_BIN" -v)"

echo "[2/6] 部署源码到 $APP_DIR ..."
mkdir -p "$APP_DIR"
cp -r "$SRC_DIR"/. "$APP_DIR"/

echo "[3/6] 安装依赖 ..."
( cd "$APP_DIR" && npm install --omit=dev --no-fund --no-audit >/dev/null 2>&1 || npm install --no-fund --no-audit )

echo "[4/6] 写入 systemd 服务 ..."
cat > "/etc/systemd/system/${APP_NAME}.service" <<EOF
[Unit]
Description=SQ APK License Server
After=network.target

[Service]
Type=simple
WorkingDirectory=${APP_DIR}
Environment=PORT=${PORT}
ExecStart=${NODE_BIN} ${APP_DIR}/src/server.js
Restart=always
RestartSec=3

[Install]
WantedBy=multi-user.target
EOF
systemctl daemon-reload
systemctl enable --now "$APP_NAME" >/dev/null
sleep 2

echo "[5/6] 配置 Caddy 反向代理 ..."
CADDYFILE="/etc/caddy/Caddyfile"
if [[ -f "$CADDYFILE" ]]; then
  if grep -Fq "$DOMAIN" "$CADDYFILE"; then
    echo "  已有 $DOMAIN 记录，跳过"
  else
    cp "$CADDYFILE" "$CADDYFILE.bak-$(date +%Y%m%d%H%M%S)"
    cat >> "$CADDYFILE" <<EOF

${DOMAIN} {
    reverse_proxy 127.0.0.1:${PORT}
}
EOF
  fi
  if systemctl is-active --quiet caddy 2>/dev/null; then
    systemctl reload caddy 2>/dev/null || true
  else
    caddy reload --config "$CADDYFILE" --adapter caddyfile 2>/dev/null || true
  fi
else
  echo "  [跳过] 未找到 $CADDYFILE，请手动添加："
  echo "  ${DOMAIN} { reverse_proxy 127.0.0.1:${PORT} }"
fi

echo "[6/6] 完成"
TOKEN="$(node -e "try{console.log(require('${APP_DIR}/data/db.json').meta.adminToken)}catch(e){console.log('未生成，见 ' + '${APP_DIR}/data/db.json')}" 2>/dev/null || true)"
cat <<EOF

================================================================
  部署完成
  授权后台        : https://${DOMAIN}/
  APK 授权接口    : https://${DOMAIN}/v1/activate
  管理令牌(adminToken): ${TOKEN}
================================================================
  卸载： ./deploy/uninstall.sh ${DOMAIN}
EOF