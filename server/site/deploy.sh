#!/usr/bin/env bash
# 把 dist/ 部署到新加坡服务器 /var/www/phoneproxy/，首次部署时追加 Caddy 站点 pp.134-185-82-182.sslip.io。
# 可重复执行：上传包先校验 sha256 再解包；旧站点备份到 ~/phoneproxy-backup/<时间戳>；Caddyfile 改前备份、validate 通过才 reload。
# 用法：bash deploy.sh   （先运行 build.py 生成 dist/）；本地连不上新加坡时：PP_JUMP=1 bash deploy.sh
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
SECRETS="$HERE/../../local.secrets"
KEY="D:/sshkey/ssh-key-2026-10-10.key"
HOST="ubuntu@134.185.82.182"
SITE="pp.134-185-82-182.sslip.io"
JUMP_KEY="C:/Users/Nebo/Desktop/oracle-us-ssh-key-2026-10-05.key"
JUMP_HOST="ubuntu@129.153.116.60"
# PP_JUMP=1：本地到新加坡不通时（家庭网络/路由器代理时好时坏），经 Oracle 美国服务器跳转；验证用的 curl 也在美国机上跑
if [ "${PP_JUMP:-0}" = 1 ]; then
  SSH=(ssh -i "$KEY" -o ConnectTimeout=40 -o ServerAliveInterval=15 -o ProxyCommand="ssh -i $JUMP_KEY -o ConnectTimeout=25 -o ServerAliveInterval=10 -W %h:%p $JUMP_HOST" "$HOST")
else
  SSH=(ssh -i "$KEY" -o ConnectTimeout=20 -o ServerAliveInterval=15 "$HOST")
fi

[ -f "$HERE/dist/index.html" ] || { echo "dist/ 不存在，先运行 build.py"; exit 1; }
PAGE_USER=$(grep '^PAGE_USER=' "$SECRETS" | cut -d= -f2-)
PAGE_PASS=$(grep '^PAGE_PASS=' "$SECRETS" | cut -d= -f2-)

TAR="$(mktemp -d)/pp-site.tar"
tar -C "$HERE/dist" -cf "$TAR" .
SUM=$(sha256sum "$TAR" | cut -d' ' -f1)

retry() { local i; for i in 1 2 3 4 5 6; do if "$@"; then return 0; fi; echo "  retry $i…" >&2; sleep 3; done; return 1; }

echo "== upload ($(du -h "$TAR" | cut -f1))"
up() { timeout 180 "${SSH[@]}" 'cat > ~/pp-site.tar' < "$TAR" && [ "$(timeout 40 "${SSH[@]}" 'sha256sum ~/pp-site.tar | cut -d" " -f1')" = "$SUM" ]; }
retry up

echo "== install + caddy"
remote() {
timeout 180 "${SSH[@]}" "PAGE_USER='$PAGE_USER' PAGE_PASS='$PAGE_PASS' SITE='$SITE' SUM='$SUM' bash -s" <<'EOS'
set -euo pipefail
[ "$(sha256sum ~/pp-site.tar | cut -d' ' -f1)" = "$SUM" ] || { echo "upload checksum mismatch"; exit 3; }
TS=$(date +%Y%m%d%H%M%S)
if [ -d /var/www/phoneproxy ]; then mkdir -p ~/phoneproxy-backup/$TS && sudo cp -a /var/www/phoneproxy/. ~/phoneproxy-backup/$TS/; fi
sudo mkdir -p /var/www/phoneproxy.new
sudo tar -C /var/www/phoneproxy.new -xf ~/pp-site.tar
sudo chown -R root:root /var/www/phoneproxy.new && sudo chmod -R a+rX /var/www/phoneproxy.new
sudo rm -rf /var/www/phoneproxy.old; [ -d /var/www/phoneproxy ] && sudo mv /var/www/phoneproxy /var/www/phoneproxy.old
sudo mv /var/www/phoneproxy.new /var/www/phoneproxy && sudo rm -rf /var/www/phoneproxy.old
if ! grep -q "^$SITE " /etc/caddy/Caddyfile; then
  sudo cp /etc/caddy/Caddyfile /etc/caddy/Caddyfile.bak.$TS
  HASH=$(caddy hash-password --plaintext "$PAGE_PASS")
  sudo tee -a /etc/caddy/Caddyfile >/dev/null <<CADDY

$SITE {
	root * /var/www/phoneproxy
	encode gzip
	header /config/* Cache-Control "no-store"
	header /config/* X-Robots-Tag "noindex, nofollow"
	basicauth /config/* {
		$PAGE_USER $HASH
	}
	@apk path /phoneproxy.apk
	header @apk Content-Type application/vnd.android.package-archive
	file_server
}
CADDY
  if ! sudo caddy validate --config /etc/caddy/Caddyfile --adapter caddyfile >/tmp/caddy-validate.log 2>&1; then
    tail -5 /tmp/caddy-validate.log; sudo cp /etc/caddy/Caddyfile.bak.$TS /etc/caddy/Caddyfile; echo "validate failed, restored"; exit 4
  fi
  sudo systemctl reload caddy
  echo "caddy site added"
else
  echo "caddy site exists"
fi
rm -f ~/pp-site.tar
echo INSTALL_OK
EOS
}
retry remote

echo "== verify"
if [ "${PP_JUMP:-0}" = 1 ]; then
  v() { local q=""; local a; for a in "$@"; do q+=" '$a'"; done; timeout 60 ssh -i "$JUMP_KEY" -o ConnectTimeout=25 "$JUMP_HOST" "curl -s -o /dev/null -m 20 -w '%{http_code}' $q" || echo ERR; }
  hdr() { timeout 60 ssh -i "$JUMP_KEY" -o ConnectTimeout=25 "$JUMP_HOST" "curl -sI -m 20 '$1'" || true; }
else
  v() { curl -s -o /dev/null -m 20 -w "%{http_code}" "$@"; }
  hdr() { curl -sI -m 20 "$1"; }
fi
for i in 1 2 3 4 5 6 7 8; do c=$(v "https://$SITE/" || true); [ "$c" = 200 ] && break; sleep 3; done
echo "/            -> $(v "https://$SITE/")  (expect 200)"
echo "/config/     -> $(v "https://$SITE/config/")  (expect 401)"
echo "/config/ +auth -> $(v -u "$PAGE_USER:$PAGE_PASS" "https://$SITE/config/")  (expect 200)"
[ -f "$HERE/dist/phoneproxy.apk" ] && echo "/phoneproxy.apk -> $(v "https://$SITE/phoneproxy.apk") $(hdr "https://$SITE/phoneproxy.apk" | grep -i '^content-type' | tr -d '\r')"
echo "mm.enjoysub.com -> $(v https://mm.enjoysub.com/)"
retry timeout 60 "${SSH[@]}" 'echo "frps: $(systemctl is-active frps)  caddy: $(systemctl is-active caddy)"; sudo journalctl -u frps --since "-30 min" --no-pager | grep -c "login info" | sed "s/^/frps logins (30min): /"'
