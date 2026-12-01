# 在地区节点服务器上以 root 执行（由 deploy-edge.sh 生成的临时脚本送达，前面拼接了
# FRPS_TOKEN / EDGE_TOKEN / NODE_ID / PUBLIC_IP / CONTROL_URL 变量）。可重复执行。
# 只“新增”：pp-hub（-mode edge，网关 0.0.0.0:21080，插件 127.0.0.1:8095）与 frps-phone（7100）。
# 不动该机已有的 caddy、frps(127.0.0.1:7000)、其他网站与探测脚本。
set -e
TS=$(date +%Y%m%d%H%M%S)
FRP_VER=0.72.0
FRP_PKG=frp_${FRP_VER}_linux_arm64

id pp-hub >/dev/null 2>&1 || useradd --system --home /var/lib/pp-hub --shell /usr/sbin/nologin pp-hub
install -d -o pp-hub -g pp-hub -m 700 /var/lib/pp-hub
install -d -m 755 /opt/pp-hub
install -d -o root -g pp-hub -m 750 /etc/pp-hub
install -d -m 750 /etc/frp-phone
if [ -n "$(find /etc/pp-hub /etc/frp-phone -type f 2>/dev/null | head -1)" ]; then
  mkdir -p /root/pp-edge-backup-$TS && cp -a /etc/pp-hub /etc/frp-phone /root/pp-edge-backup-$TS/ 2>/dev/null || true
  echo "已备份现有配置到 /root/pp-edge-backup-$TS"
fi

# pp-hub 二进制（deploy-edge.sh 已上传并校验 /tmp/pp-hub.new）
# （重试时上一次可能已安装并删除了临时文件）
if [ -f /tmp/pp-hub.new ]; then install -m 755 /tmp/pp-hub.new /opt/pp-hub/pp-hub && rm -f /tmp/pp-hub.new; fi
[ -x /opt/pp-hub/pp-hub ] || { echo "缺少 pp-hub 二进制"; exit 1; }

# frps：从 GitHub 官方发布下载并校验 sha256
if ! /usr/local/bin/frps-phone -v 2>/dev/null | grep -qx "$FRP_VER"; then
  mkdir -p /root/frp-phone-dl && cd /root/frp-phone-dl
  [ -f $FRP_PKG.tar.gz ] || curl -fsSL -o $FRP_PKG.tar.gz https://github.com/fatedier/frp/releases/download/v$FRP_VER/$FRP_PKG.tar.gz
  curl -fsSL -o sums.txt https://github.com/fatedier/frp/releases/download/v$FRP_VER/frp_sha256_checksums.txt
  grep " $FRP_PKG.tar.gz\$" sums.txt | sha256sum -c -
  tar xzf $FRP_PKG.tar.gz
  install -m 755 $FRP_PKG/frps /usr/local/bin/frps-phone
  cd /
fi

# pp-hub edge 配置（含 edge token：root:pp-hub 640）
python3 - "$EDGE_TOKEN" "$NODE_ID" "$PUBLIC_IP" "$CONTROL_URL" <<'PY'
import json, os, sys
tok, node, ip, ctl = sys.argv[1:5]
c = {"mode": "edge", "adminListen": "127.0.0.1:8095", "gatewayListen": "0.0.0.0:21080",
     "gatewayHost": ip, "gatewayPort": 21080, "controlUrl": ctl, "edgeId": node, "edgeToken": tok,
     "stateFile": "/var/lib/pp-hub/edge-cache.json"}
p = "/etc/pp-hub/config.json"
json.dump(c, open(p + ".tmp", "w"), indent=2, ensure_ascii=False); os.replace(p + ".tmp", p)
PY
chown root:pp-hub /etc/pp-hub/config.json; chmod 640 /etc/pp-hub/config.json

# frps 配置：顶层键必须写在 [[httpPlugins]] 之前
NEW_TOML=$(mktemp)
cat > $NEW_TOML <<EOF
# Phone Proxy 地区节点 frps（由 deploy-edge.sh 生成）
bindAddr = "0.0.0.0"
bindPort = 7100
auth.method = "token"
auth.token = "$FRPS_TOKEN"
transport.tls.force = true
# 每个请求单独一条工作连接；必须与控制中心 frpsTcpMux 一致
transport.tcpMux = false
transport.maxPoolCount = 20
# 每台手机的隧道端口只在本机回环上监听，由本节点网关统一对外
proxyBindAddr = "127.0.0.1"
allowPorts = [ { start = 31000, end = 31999 } ]
log.to = "console"
log.level = "info"
[[httpPlugins]]
name = "pp-hub-edge"
addr = "127.0.0.1:8095"
path = "/frps-plugin"
ops = ["Login", "NewProxy", "CloseProxy"]
EOF
/usr/local/bin/frps-phone verify -c $NEW_TOML
FRPS_CHANGED=0
if ! cmp -s $NEW_TOML /etc/frp-phone/frps.toml; then
  install -m 640 $NEW_TOML /etc/frp-phone/frps.toml; FRPS_CHANGED=1
fi
rm -f $NEW_TOML

cat > /etc/systemd/system/pp-hub.service <<'EOF'
[Unit]
Description=Phone Proxy edge node (gateway + frps plugin, synced from control hub)
After=network-online.target
Wants=network-online.target
[Service]
User=pp-hub
ExecStart=/opt/pp-hub/pp-hub -config /etc/pp-hub/config.json
Restart=always
RestartSec=3
NoNewPrivileges=yes
ProtectSystem=strict
ReadWritePaths=/var/lib/pp-hub
LimitNOFILE=65536
[Install]
WantedBy=multi-user.target
EOF
cat > /etc/systemd/system/frps-phone.service <<'EOF'
[Unit]
Description=frps for Phone Proxy edge node
After=network-online.target pp-hub.service
Wants=network-online.target
[Service]
DynamicUser=yes
LoadCredential=frps.toml:/etc/frp-phone/frps.toml
ExecStart=/usr/local/bin/frps-phone -c ${CREDENTIALS_DIRECTORY}/frps.toml
Restart=always
RestartSec=5
NoNewPrivileges=yes
LimitNOFILE=65536
[Install]
WantedBy=multi-user.target
EOF
systemctl daemon-reload
systemctl enable pp-hub frps-phone >/dev/null 2>&1
systemctl restart pp-hub
sleep 2
if [ $FRPS_CHANGED = 1 ] || ! systemctl is-active -q frps-phone; then
  systemctl restart frps-phone; echo "frps-phone 已（重）启动"
else
  echo "frps-phone 配置未变，不重启"
fi
sleep 2
echo "--- 监听"; ss -tlnp | grep -E ":(7100|21080|8095) " | awk '{print "  "$4, $6}'
echo "--- 服务"; for s in pp-hub frps-phone caddy frps; do printf '  %-12s %s\n' "$s" "$(systemctl is-active $s)"; done
echo "--- 其他站点"; for d in mm.enjoysub.com ip.fesola.com miya.134-185-82-182.sslip.io; do printf '  %s=%s\n' $d "$(curl -s -o /dev/null -m 10 -w %{http_code} https://$d/)"; done
journalctl -u pp-hub --since "-1min" --no-pager | grep -E "同步|失败|监听" | tail -4 | cut -c40-
echo EDGE_SETUP_OK
