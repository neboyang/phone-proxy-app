#!/usr/bin/env bash
# 从 frp 官方 GitHub Release 下载 frpc（android_arm64），校验 SHA256 后放进 App。
#
# 用法：scripts/download-frpc.sh [版本号，默认 0.72.0]
#
# 放置位置：
#   app/src/main/jniLibs/arm64-v8a/libfrpc.so   ← 主路径（Android 10+ 只允许执行 APK 自带、
#                                                  由系统解压到 nativeLibraryDir 的文件）
#   --also-assets 时额外复制到 app/src/main/assets/frpc/frpc（兼容任务书的 assets 路线，
#                                                  会让 APK 大一倍，默认不放）
#
# 只从 github.com/fatedier/frp 官方 release 拉取，不使用任何第三方镜像或重打包。
set -euo pipefail

VERSION="${1:-0.72.0}"
ALSO_ASSETS=0
for a in "$@"; do [ "$a" = "--also-assets" ] && ALSO_ASSETS=1; done
[[ "$VERSION" == --* ]] && VERSION=0.72.0

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
NAME="frp_${VERSION}_android_arm64"
BASE="https://github.com/fatedier/frp/releases/download/v${VERSION}"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

echo "下载 ${NAME}.tar.gz 与官方 checksum 文件 ..."
curl -fsSL -o "$WORK/frp_sha256_checksums.txt" "$BASE/frp_sha256_checksums.txt"
curl -fsSL -o "$WORK/${NAME}.tar.gz" "$BASE/${NAME}.tar.gz"

EXPECTED="$(awk -v f="${NAME}.tar.gz" '$2==f {print $1}' "$WORK/frp_sha256_checksums.txt")"
ACTUAL="$(sha256sum "$WORK/${NAME}.tar.gz" | awk '{print $1}')"
if [ -z "$EXPECTED" ] || [ "$EXPECTED" != "$ACTUAL" ]; then
  echo "SHA256 校验失败：expected=${EXPECTED:-<checksum 文件里没有该包>} actual=$ACTUAL" >&2
  exit 1
fi
echo "SHA256 OK: $ACTUAL"

mkdir -p "$WORK/x"
tar -xzf "$WORK/${NAME}.tar.gz" -C "$WORK/x" "${NAME}/frpc" "${NAME}/LICENSE"

mkdir -p "$ROOT/app/src/main/jniLibs/arm64-v8a"
install -m 0755 "$WORK/x/${NAME}/frpc" "$ROOT/app/src/main/jniLibs/arm64-v8a/libfrpc.so"
cp "$WORK/x/${NAME}/LICENSE" "$ROOT/app/src/main/assets/licenses/frp-LICENSE.txt"
echo "$VERSION" > "$ROOT/app/src/main/assets/frpc/VERSION"
echo "$ACTUAL  ${NAME}.tar.gz" > "$ROOT/app/src/main/assets/frpc/SHA256"
echo "已放置：app/src/main/jniLibs/arm64-v8a/libfrpc.so"

if [ "$ALSO_ASSETS" = 1 ]; then
  install -m 0755 "$WORK/x/${NAME}/frpc" "$ROOT/app/src/main/assets/frpc/frpc"
  echo "已放置：app/src/main/assets/frpc/frpc"
fi
