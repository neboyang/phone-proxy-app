# 在美国服务器上以 root 执行（由 deploy.sh 经 ssh 标准输入送达，前面拼接了 FRPS_TOKEN / ADMIN_PASS 两个变量）。
# 只“新增”：pp-hub 服务、pp-hub-frpc（连现有共享 frps 注册域名路由）、pp-hub-caddy（终止 TLS）。
# 不修改现有 frps(/opt/frp)、sa-portal-*、openai-clash-web-frpc、sing-box、tor 的任何配置。
# 可重复执行。
set -e
DOMAIN=pp.129-153-116-60.sslip.io
TS=$(date +%Y%m%d%H%M%S)

id pp-hub >/dev/null 2>&1 || useradd --system --home /var/lib/pp-hub --shell /usr/sbin/nologin pp-hub
install -d -o pp-hub -g pp-hub -m 700 /var/lib/pp-hub /var/lib/pp-hub/caddy
install -d -m 755 /opt/pp-hub
install -d -o root -g pp-hub -m 750 /etc/pp-hub
[ -d /etc/pp-hub ] && [ -n "$(ls -A /etc/pp-hub 2>/dev/null)" ] && cp -a /etc/pp-hub /root/pp-hub-etc-backup-$TS

# 二进制：pp-hub 由 deploy.sh 上传到 /tmp/pp-hub.new；frpc/caddy 复用 sa-portal 已有的同版本二进制（复制一份，互不影响）
install -m 755 /tmp/pp-hub.new /opt/pp-hub/pp-hub
[ -x /opt/pp-hub/frpc ] || install -m 755 /opt/sa-portal/frpc /opt/pp-hub/frpc
[ -x /opt/pp-hub/caddy ] || install -m 755 /opt/sa-portal/caddy /opt/pp-hub/caddy

# 配置（已存在则保留网关监听等可能被 cutover 改过的字段，只更新哈希/token）
HASH=$(printf %s "$ADMIN_PASS" | /opt/pp-hub/pp-hub -hash)
python3 - "$HASH" "$FRPS_TOKEN" <<'PY'
import json, os, sys
p = "/etc/pp-hub/config.json"
c = json.load(open(p)) if os.path.exists(p) else {
    "hubUrl": "https://pp.129-153-116-60.sslip.io",
    "adminListen": "127.0.0.1:8095",
    "gatewayListen": "127.0.0.1:21090",   # 切换前只在本机；cutover.sh 改为 0.0.0.0:21080
    "gatewayHost": "129.153.116.60", "gatewayPort": 21080,
    "frpsServer": "129.153.116.60", "frpsPort": 7100, "frpsProto": "tcp",
    "portMin": 31000, "portMax": 31999, "stateFile": "/var/lib/pp-hub/state.json"}
c["adminPassHash"] = sys.argv[1]
c["frpsToken"] = sys.argv[2]
json.dump(c, open(p + ".tmp", "w"), indent=2, ensure_ascii=False)
os.replace(p + ".tmp", p)
PY
chown root:pp-hub /etc/pp-hub/config.json; chmod 640 /etc/pp-hub/config.json

# 注册到现有共享 frps 的 http/https 域名路由（与 sa-portal 相同做法）
SHARED_TOKEN=$(sed -n 's/^auth\.token *= *"\(.*\)"/\1/p' /opt/frp/frps.toml)
cat > /etc/pp-hub/frpc.json <<EOF
{
  "serverAddr": "127.0.0.1", "serverPort": 7000,
  "auth": {"method": "token", "token": "$SHARED_TOKEN"},
  "log": {"to": "console", "level": "warn"},
  "proxies": [
    {"name": "pp-hub-http", "type": "http", "localIP": "127.0.0.1", "localPort": 18082, "customDomains": ["$DOMAIN"]},
    {"name": "pp-hub-https", "type": "https", "localIP": "127.0.0.1", "localPort": 18445, "customDomains": ["$DOMAIN"],
     "transport": {"proxyProtocolVersion": "v2"}}
  ]
}
EOF
chown root:pp-hub /etc/pp-hub/frpc.json; chmod 640 /etc/pp-hub/frpc.json

cat > /etc/pp-hub/Caddyfile <<EOF
{
	admin off
	http_port 18082
	https_port 18445
	auto_https disable_redirects
	servers 127.0.0.1:18445 {
		# 只用 HTTP/1.1：实测 HTTP/2 下慢速长下载（跨境 30~40KB/s）约 258 秒被切断（curl exit 92）
		protocols h1
		listener_wrappers {
			proxy_protocol {
				allow 127.0.0.1/32
			}
			tls
		}
	}
}

$DOMAIN {
	bind 127.0.0.1
	tls {
		issuer acme {
			dir https://acme-v02.api.letsencrypt.org/directory
			disable_tlsalpn_challenge
		}
	}
	header Strict-Transport-Security "max-age=31536000"
	@plugin path /frps-plugin*
	respond @plugin 404
	reverse_proxy 127.0.0.1:8095 {
		header_up X-Real-IP {remote_host}
	}
}

http://$DOMAIN {
	bind 127.0.0.1
	redir https://$DOMAIN{uri} 308
}
EOF
chown root:pp-hub /etc/pp-hub/Caddyfile; chmod 640 /etc/pp-hub/Caddyfile

cat > /etc/systemd/system/pp-hub.service <<'EOF'
[Unit]
Description=Phone Proxy hub (gateway + device API + admin console)
After=network-online.target
Wants=network-online.target
[Service]
User=pp-hub
ExecStart=/opt/pp-hub/pp-hub -config /etc/pp-hub/config.json
Restart=always
RestartSec=3
AmbientCapabilities=
NoNewPrivileges=yes
ProtectSystem=strict
ReadWritePaths=/var/lib/pp-hub
LimitNOFILE=65536
[Install]
WantedBy=multi-user.target
EOF
cat > /etc/systemd/system/pp-hub-frpc.service <<'EOF'
[Unit]
Description=pp-hub console routes on shared frps (pp.129-153-116-60.sslip.io)
After=network-online.target frps.service
[Service]
User=pp-hub
ExecStart=/opt/pp-hub/frpc -c /etc/pp-hub/frpc.json
Restart=always
RestartSec=5
NoNewPrivileges=yes
[Install]
WantedBy=multi-user.target
EOF
cat > /etc/systemd/system/pp-hub-caddy.service <<'EOF'
[Unit]
Description=pp-hub console TLS (caddy, behind shared frps)
After=network-online.target
[Service]
User=pp-hub
Environment=XDG_DATA_HOME=/var/lib/pp-hub/caddy XDG_CONFIG_HOME=/var/lib/pp-hub/caddy
ExecStart=/opt/pp-hub/caddy run --config /etc/pp-hub/Caddyfile --adapter caddyfile
Restart=always
RestartSec=5
NoNewPrivileges=yes
[Install]
WantedBy=multi-user.target
EOF
systemctl daemon-reload
systemctl enable pp-hub pp-hub-frpc pp-hub-caddy >/dev/null 2>&1
systemctl restart pp-hub pp-hub-caddy pp-hub-frpc
sleep 3
for s in pp-hub pp-hub-frpc pp-hub-caddy frps sa-portal-caddy sa-portal-frpc openai-clash-web-frpc frps-phone; do
  printf '%-24s %s\n' "$s" "$(systemctl is-active $s)"
done
rm -f /tmp/pp-hub.new
echo REMOTE_SETUP_OK
