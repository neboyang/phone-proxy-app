#!/usr/bin/env bash
# 本机执行：编译 simdev → 上传 → 在美国服务器上跑 deploy/selftest-remote.sh（独立测试 frps + 模拟设备，不影响生产）。
set -euo pipefail
cd "$(dirname "$0")"
KU=${KU:-C:/Users/Nebo/Desktop/oracle-us-ssh-key-2026-10-05.key}
HOST=ubuntu@129.153.116.60
GO=${GO:-"/c/Program Files/Go/bin/go"}
. ../../local.secrets
export GOPROXY=https://goproxy.cn,direct
CGO_ENABLED=0 GOOS=linux GOARCH=arm64 "$GO" build -trimpath -ldflags "-s -w" -o dist/simdev ./cmd/simdev
SUM=$(sha256sum dist/simdev | cut -d' ' -f1)
for i in 1 2 3 4 5; do
  timeout 300 ssh -i "$KU" -o ConnectTimeout=20 "$HOST" 'cat > /tmp/simdev && chmod +x /tmp/simdev' < dist/simdev || true
  R=$(timeout 60 ssh -i "$KU" -o ConnectTimeout=20 "$HOST" "sha256sum /tmp/simdev | cut -d' ' -f1" || true)
  [ "$R" = "$SUM" ] && break
done
[ "$R" = "$SUM" ] || { echo "simdev 上传失败"; exit 1; }
for i in 1 2 3; do
  { printf 'ADMIN_PASS=%q\nFRPS_TOKEN=%q\n' "$HUB_ADMIN_PASS" "$US_FRPS_TOKEN"; cat deploy/selftest-remote.sh; } \
    | timeout 400 ssh -i "$KU" -o ConnectTimeout=20 -o ServerAliveInterval=15 "$HOST" 'bash -s' && break
  echo "SSH 重试 $i"
done
