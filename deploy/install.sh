#!/usr/bin/env bash
set -euo pipefail

# 发卡监听 · 授权服务 一键安装
# 用法：./deploy/install.sh <域名> [管理账号] [管理密码]
#   例：./deploy/install.sh sq.92fk.top admin MyP@ssw0rd
# 不传账号密码会交互式询问。

DOMAIN="${1:-}"
ADMIN_USER="${2:-}"
ADMIN_PASS="${3:-}"
APP_NAME="sqapk"
APP_DIR="/opt/${APP_NAME}"
PORT="${PORT:-8787}"

[[ -n "$DOMAIN" ]] || { echo "缺少域名"; exit 1; }
if [[ -z "$ADMIN_USER" ]]; then read -r -p "管理账号(默认 admin): " ADMIN_USER; ADMIN_USER="${ADMIN_USER:-admin}"; fi
if [[ -z "$ADMIN_PASS" ]]; then read -r -s -p "管理密码(输入不回显): " ADMIN_PASS; echo; fi
[[ -n "$ADMIN_PASS" ]] || { echo "缺少管理密码"; exit 1; }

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
# 只把密码的加盐哈希写进 systemd，不在服务文件里留明文密码
ADMIN_PASSWORD_HASH="$("$NODE_BIN" -e "const c=require('crypto');const s=c.randomBytes(16).toString('hex');console.log(s+':'+c.scryptSync(process.argv[1],s,64).toString('hex'))" "$ADMIN_PASS")"
cat > "/etc/systemd/system/${APP_NAME}.service" <<EOF
[Unit]
Description=SQ APK License Server
After=network.target

[Service]
Type=simple
WorkingDirectory=${APP_DIR}
Environment=PORT=${PORT}
Environment=SQAPK_ADMIN_USER=${ADMIN_USER}
Environment=SQAPK_ADMIN_PASSWORD_HASH=${ADMIN_PASSWORD_HASH}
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
  echo "  [跳过] 未找到 $CADDYFILE，请手动添加：${DOMAIN} { reverse_proxy 127.0.0.1:${PORT} }"
fi

echo "[6/6] 完成"
cat <<EOF

================================================================
  部署完成
  授权后台     : https://${DOMAIN}/
  APK 授权接口 : https://${DOMAIN}/v1/activate
  管理账号     : ${ADMIN_USER}
  管理密码     : ${ADMIN_PASS}
================================================================
  卸载     : ./deploy/uninstall.sh ${DOMAIN}
  改密码   : 重新运行本脚本并传新账号密码即可
EOF