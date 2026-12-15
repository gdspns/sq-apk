#!/usr/bin/env bash
set -euo pipefail

# 发卡监听 · 授权服务 一键卸载
# 用法：./deploy/uninstall.sh <域名>   （域名用于从 Caddy 配置里移除对应站块）

DOMAIN="${1:-}"
APP_NAME="sqapk"
APP_DIR="/opt/${APP_NAME}"

echo "卸载 ${APP_NAME} ..."

systemctl disable --now "$APP_NAME" 2>/dev/null || true
rm -f "/etc/systemd/system/${APP_NAME}.service"
systemctl daemon-reload
rm -rf "$APP_DIR"

CADDYFILE="/etc/caddy/Caddyfile"
if [[ -f "$CADDYFILE" ]]; then
  if [[ -n "$DOMAIN" ]]; then
    cp "$CADDYFILE" "$CADDYFILE.bak-$(date +%Y%m%d%H%M%S)"
    # 删除从 domain 所在行开始、到与之配对的第一个 } 结束的整块
    python3 - "$CADDYFILE" "$DOMAIN" <<'PY'
import sys, re
f, d = sys.argv[1], sys.argv[2]
s = open(f, encoding='utf-8').read()
pat = re.compile(r'^' + re.escape(d) + r'\s*\{.*?\n\}\s*\n', re.M | re.S)
s2 = pat.sub('', s)
open(f, 'w', encoding='utf-8').write(s2)
PY
    echo "  已从 Caddyfile 移除 $DOMAIN"
  fi
  if systemctl is-active --quiet caddy 2>/dev/null; then
    systemctl reload caddy 2>/dev/null || true
  else
    caddy reload --config "$CADDYFILE" --adapter caddyfile 2>/dev/null || true
  fi
fi

echo "已卸载（服务、systemd、$APP_DIR 均已移除）。"
echo "如果部署时在别处还有源码副本，请自行删除。"