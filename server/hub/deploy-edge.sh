#!/usr/bin/env bash
# 部署 / 更新新加坡地区节点（edge）：交叉编译 pp-hub → 经美国机跳板上传并校验 → 服务器端安装（deploy/edge-setup.sh）。
# 密钥（SG_FRPS_TOKEN、SG_EDGE_TOKEN）从 ../../local.secrets 读取，拼进临时脚本经 ssh 标准输入送达，用完即删。
# 可重复执行；frps 配置未变化时不重启隧道服务。
set -euo pipefail
cd "$(dirname "$0")"
K=${K:-D:/sshkey/ssh-key-2026-10-10.key}
KU=${KU:-C:/Users/Nebo/Desktop/oracle-us-ssh-key-2026-10-05.key}
HOST=ubuntu@134.185.82.182
JUMP=ubuntu@129.153.116.60
NODE_ID=sg
PUBLIC_IP=134.185.82.182
CONTROL_URL=https://pp.129-153-116-60.sslip.io
GO=${GO:-"/c/Program Files/Go/bin/go"}
. ../../local.secrets
: "${SG_FRPS_TOKEN:?缺少 SG_FRPS_TOKEN}" "${SG_EDGE_TOKEN:?缺少 SG_EDGE_TOKEN}"

SSH=(ssh -i "$K" -o ConnectTimeout=25 -o ServerAliveInterval=15 -o ProxyCommand="ssh -i $KU -o ConnectTimeout=20 -W %h:%p $JUMP" "$HOST")
ssh_retry() { local i; for i in 1 2 3 4 5; do timeout 300 "${SSH[@]}" "$@" && return 0; echo "  SSH 重试 $i…" >&2; sleep 3; done; return 1; }

echo "== 编译"
export GOPROXY=https://goproxy.cn,direct
mkdir -p dist
CGO_ENABLED=0 GOOS=linux GOARCH=arm64 "$GO" build -trimpath -ldflags "-s -w" -o dist/pp-hub .
SUM=$(sha256sum dist/pp-hub | cut -d' ' -f1)

echo "== 上传（$(du -h dist/pp-hub | cut -f1)）"
R=""
for i in 1 2 3 4 5; do
  timeout 300 "${SSH[@]}" 'cat > /tmp/pp-hub.new' < dist/pp-hub || true
  R=$(timeout 60 "${SSH[@]}" "sha256sum /tmp/pp-hub.new 2>/dev/null | cut -d' ' -f1" || true)
  [ "$R" = "$SUM" ] && break
  echo "  校验不一致，重传 $i"
done
[ "$R" = "$SUM" ] || { echo "上传失败"; exit 1; }

echo "== 服务器端安装"
TMP=$(mktemp); chmod 600 "$TMP"; trap 'rm -f "$TMP"' EXIT
{ printf 'FRPS_TOKEN=%q\nEDGE_TOKEN=%q\nNODE_ID=%q\nPUBLIC_IP=%q\nCONTROL_URL=%q\n' "$SG_FRPS_TOKEN" "$SG_EDGE_TOKEN" "$NODE_ID" "$PUBLIC_IP" "$CONTROL_URL"; cat deploy/edge-setup.sh; } > "$TMP"
ssh_retry 'sudo bash -s' < "$TMP" | grep -v -i token
