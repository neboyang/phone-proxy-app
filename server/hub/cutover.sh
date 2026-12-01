#!/usr/bin/env bash
# 正式切换到多手机节点模式（由主线程/运维执行；可重复执行）。
#
#   bash cutover.sh            切换
#   bash cutover.sh --rollback 回滚到切换前（恢复最近一次备份）
#
# 切换会做：
#   1. 备份 /etc/frp-phone/frps.toml 与 /etc/pp-hub/config.json 到 /root/pp-cutover-<时间戳>/
#   2. frps-phone：隧道端口只绑回环（proxyBindAddr=127.0.0.1）、允许 31000–31999、开启 pp-hub 插件（Login/NewProxy/CloseProxy）
#      → 旧版 App（没有 device_id/device_key）登录会被拒绝，旧的 21080 公网代理随之下线
#   3. pp-hub 网关从 127.0.0.1:21090 改为 0.0.0.0:21080（接管公网入口）
#   4. 先重启 frps-phone 释放 21080，再重启 pp-hub；验证监听与服务状态
# 不改：现有 frps(/opt/frp)、sa-portal-*、openai-clash-web-frpc、iptables（21080/7100 已放行，31000–31999 不需对外）
set -euo pipefail
cd "$(dirname "$0")"
KU=${KU:-C:/Users/Nebo/Desktop/oracle-us-ssh-key-2026-10-05.key}
HOST=ubuntu@129.153.116.60
MODE=${1:-cutover}

REMOTE=$(cat <<'EOS'
set -e
MODE="$1"
if [ "$MODE" = "--rollback" ]; then
  B=$(ls -d /root/pp-cutover-* 2>/dev/null | sort | tail -1)
  [ -n "$B" ] || { echo "没有找到备份"; exit 1; }
  cp "$B/frps.toml" /etc/frp-phone/frps.toml
  cp "$B/config.json" /etc/pp-hub/config.json
  chown root:pp-hub /etc/pp-hub/config.json; chmod 640 /etc/pp-hub/config.json
  systemctl restart pp-hub; sleep 1; systemctl restart frps-phone; sleep 2
  echo "已回滚到 $B"
else
  B=/root/pp-cutover-$(date +%Y%m%d%H%M%S); mkdir -p "$B"
  cp /etc/frp-phone/frps.toml "$B/frps.toml"; cp /etc/pp-hub/config.json "$B/config.json"
  echo "已备份到 $B"
  TOKEN=$(sed -n 's/^auth\.token *= *"\(.*\)"/\1/p' /etc/frp-phone/frps.toml)
  cat > /etc/frp-phone/frps.toml <<EOF
# Phone Proxy frps（多手机节点模式，由 pp-hub cutover.sh 生成）
bindAddr = "0.0.0.0"
bindPort = 7100
auth.method = "token"
auth.token = "$TOKEN"
transport.tls.force = true
# 每个请求单独一条工作连接（2026-11-30 实测并发小请求快约 2 倍）；必须与 pp-hub 的 frpsTcpMux 一致
transport.tcpMux = false
transport.maxPoolCount = 20
# 每台手机的隧道端口只在本机回环上监听，由 pp-hub 网关统一对外
proxyBindAddr = "127.0.0.1"
allowPorts = [ { start = 31000, end = 31999 } ]
log.to = "console"
log.level = "info"
[[httpPlugins]]
name = "pp-hub"
addr = "127.0.0.1:8095"
path = "/frps-plugin"
ops = ["Login", "NewProxy", "CloseProxy"]
EOF
  chmod 640 /etc/frp-phone/frps.toml
  /usr/local/bin/frps-phone verify -c /etc/frp-phone/frps.toml
  python3 - <<'PY'
import json, os
p = "/etc/pp-hub/config.json"; c = json.load(open(p))
c["gatewayListen"] = "0.0.0.0:21080"
c["frpsTcpMux"] = False
json.dump(c, open(p + ".tmp", "w"), indent=2, ensure_ascii=False); os.replace(p + ".tmp", p)
PY
  chown root:pp-hub /etc/pp-hub/config.json; chmod 640 /etc/pp-hub/config.json
  systemctl restart frps-phone; sleep 2
  systemctl restart pp-hub; sleep 2
fi
echo "--- 监听"
ss -tlnp | grep -E ":(7100|21080|21090|8095) " | awk '{print $4, $6}'
echo "--- 公网上不应有 31xxx 监听："; ss -tln | grep -E "0\.0\.0\.0:31[0-9]{3} " || echo "（无，正确）"
for s in frps-phone pp-hub pp-hub-frpc pp-hub-caddy frps sa-portal-caddy; do printf '%-16s %s\n' "$s" "$(systemctl is-active $s)"; done
EOS
)

for i in 1 2 3 4 5; do
  if timeout 120 ssh -i "$KU" -o ConnectTimeout=20 "$HOST" "sudo bash -s -- $MODE" <<<"$REMOTE"; then exit 0; fi
  echo "SSH 重试 $i"; sleep 3
done
exit 1
