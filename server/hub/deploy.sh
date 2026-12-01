#!/usr/bin/env bash
# 本机执行：交叉编译 → 上传 pp-hub → 服务器端安装（remote-setup.sh）→ 验证。
# 密钥（US_FRPS_TOKEN、HUB_ADMIN_PASS）从 ../../local.secrets 读取，经 ssh 标准输入送达，不出现在命令行参数里。
set -euo pipefail
cd "$(dirname "$0")"
KU=${KU:-C:/Users/Nebo/Desktop/oracle-us-ssh-key-2026-10-05.key}
HOST=ubuntu@129.153.116.60
GO=${GO:-"/c/Program Files/Go/bin/go"}
. ../../local.secrets
: "${US_FRPS_TOKEN:?缺少 US_FRPS_TOKEN}" "${HUB_ADMIN_PASS:?缺少 HUB_ADMIN_PASS}"

ssh_retry() { for i in 1 2 3 4 5; do timeout 300 ssh -i "$KU" -o ConnectTimeout=20 -o ServerAliveInterval=15 "$HOST" "$@" && return 0; echo "  SSH 重试 $i…" >&2; sleep 3; done; return 1; }

echo "== 编译"
export GOPROXY=https://goproxy.cn,direct
mkdir -p dist
CGO_ENABLED=0 GOOS=linux GOARCH=arm64 "$GO" build -trimpath -ldflags "-s -w" -o dist/pp-hub .
SUM=$(sha256sum dist/pp-hub | cut -d' ' -f1)

echo "== 上传（$(du -h dist/pp-hub | cut -f1)）"
for i in 1 2 3 4 5; do
  timeout 300 ssh -i "$KU" -o ConnectTimeout=20 "$HOST" 'cat > /tmp/pp-hub.new' < dist/pp-hub || true
  R=$(ssh_retry "sha256sum /tmp/pp-hub.new 2>/dev/null | cut -d' ' -f1" || true)
  [ "$R" = "$SUM" ] && break
  echo "  校验不一致，重传 $i"
done
[ "$R" = "$SUM" ] || { echo "上传失败"; exit 1; }

echo "== 服务器端安装"
{ printf 'FRPS_TOKEN=%q\nADMIN_PASS=%q\n' "$US_FRPS_TOKEN" "$HUB_ADMIN_PASS"; cat deploy/remote-setup.sh; } | ssh_retry 'sudo bash -s' | grep -v -i token

echo "== 验证"
ssh_retry 'for i in $(seq 1 20); do c=$(curl -s -o /dev/null -w "%{http_code}" https://pp.129-153-116-60.sslip.io/); [ "$c" = 200 ] && break; sleep 3; done; echo "管理后台首页: $c"; echo "未登录访问状态接口: $(curl -s -o /dev/null -w "%{http_code}" https://pp.129-153-116-60.sslip.io/api/admin/state)（应为 401）"; echo "公网访问插件路径: $(curl -s -o /dev/null -w "%{http_code}" -X POST https://pp.129-153-116-60.sslip.io/frps-plugin)（应为 404）"; echo "sa.fesola.com: $(curl -s -o /dev/null -w "%{http_code}" https://sa.fesola.com/)"'
