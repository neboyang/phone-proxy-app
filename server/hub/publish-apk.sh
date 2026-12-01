#!/usr/bin/env bash
# 把 APK 发布到公开主页（https://pp.129-153-116-60.sslip.io/ 的「下载 App」）。
#   bash publish-apk.sh <apk 路径> <版本号>
# 上传后校验 sha256，原子替换 /var/lib/pp-hub/download/{phone-proxy.apk,apk.json}；旧包留一份 .prev 便于回退。
set -euo pipefail
APK=${1:?用法：bash publish-apk.sh <apk> <版本号>}
VER=${2:?缺少版本号}
KU=${KU:-C:/Users/Nebo/Desktop/oracle-us-ssh-key-2026-10-05.key}
HOST=ubuntu@129.153.116.60
SUM=$(sha256sum "$APK" | cut -d' ' -f1)
SIZE=$(stat -c %s "$APK")
ssh_retry() { for i in 1 2 3 4 5; do timeout 300 ssh -i "$KU" -o ConnectTimeout=20 -o ServerAliveInterval=15 "$HOST" "$@" && return 0; echo "  SSH 重试 $i…" >&2; sleep 3; done; return 1; }

echo "== 上传 $(du -h "$APK" | cut -f1)"
for i in 1 2 3 4 5; do
  timeout 600 ssh -i "$KU" -o ConnectTimeout=20 -o ServerAliveInterval=15 "$HOST" 'cat > /tmp/pp-apk.new' < "$APK" || true
  R=$(ssh_retry "sha256sum /tmp/pp-apk.new 2>/dev/null | cut -d' ' -f1" || true)
  [ "$R" = "$SUM" ] && break
  echo "  校验不一致，重传 $i"
done
[ "$R" = "$SUM" ] || { echo "上传失败"; exit 1; }

echo "== 安装"
ssh_retry "sudo bash -s" <<EOS
set -e
D=/var/lib/pp-hub/download
install -d -o pp-hub -g pp-hub -m 755 \$D
[ -f \$D/phone-proxy.apk ] && cp -p \$D/phone-proxy.apk \$D/phone-proxy.apk.prev && cp -p \$D/apk.json \$D/apk.json.prev || true
install -o pp-hub -g pp-hub -m 644 /tmp/pp-apk.new \$D/phone-proxy.apk.tmp
printf '{"version":"%s","size":%s,"sha256":"%s","updatedAt":"%s"}\n' '$VER' '$SIZE' '$SUM' "\$(date -u +%Y-%m-%dT%H:%M:%SZ)" > \$D/apk.json.tmp
chown pp-hub:pp-hub \$D/apk.json.tmp
mv \$D/phone-proxy.apk.tmp \$D/phone-proxy.apk && mv \$D/apk.json.tmp \$D/apk.json
rm -f /tmp/pp-apk.new
cat \$D/apk.json
EOS

echo "== 验证（在服务器上经公网域名下载并比对 sha256）"
ssh_retry "curl -s -m 20 https://pp.129-153-116-60.sslip.io/api/public/home | head -c 200; echo; echo \"下载校验：\$(curl -s -m 300 https://pp.129-153-116-60.sslip.io/download/phone-proxy.apk | sha256sum | cut -d' ' -f1)\"; echo \"期望：    $SUM\""
