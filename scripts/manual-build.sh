#!/usr/bin/env bash
# 离线手动构建 debug APK（不经 Gradle）。
#
# 为什么需要：本机沙箱拦截 Java 进程的 TCP（Gradle 连 fork 出的 daemon 都连不上，
# 也拉不到 AGP 插件）。项目刻意不依赖 androidx，只用 android.jar + Kotlin 标准库，
# 所以可以直接用 SDK 工具链完成：
#   aapt2 compile/link -> javac(R.java) -> kotlinc -> d8 -> 打入 dex 与 libfrpc.so
#   -> zipalign -> apksigner（debug keystore）
# 有网络的机器上请直接用 ./gradlew assembleDebug，产物等价。
#
# 环境变量可覆盖：JAVA_HOME / ANDROID_SDK / KOTLIN_HOME
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export JAVA_HOME="${JAVA_HOME:-$HOME/tools/jdk-17.0.21+9}"
KOTLIN_HOME="${KOTLIN_HOME:-$HOME/tools/kotlin-1.9.24}"
SDK="${ANDROID_SDK:-$HOME/Android/Sdk}"
export PATH="$JAVA_HOME/bin:$KOTLIN_HOME/bin:$PATH"

BT="$SDK/build-tools/35.0.0"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"
STDLIB="$KOTLIN_HOME/lib/kotlin-stdlib.jar"
APP="$ROOT/app/src/main"
OUT="$ROOT/manual-build"
PKG=com.nebo.phoneproxy
VERSION_CODE=1
VERSION_NAME=0.1.0

for f in "$BT/aapt2" "$BT/d8" "$BT/zipalign" "$BT/apksigner" "$ANDROID_JAR" "$STDLIB"; do
  [ -e "$f" ] || { echo "缺少工具：$f" >&2; exit 1; }
done

# 保留 debug.keystore，其余清空
mkdir -p "$OUT"
find "$OUT" -mindepth 1 -maxdepth 1 ! -name debug.keystore -exec rm -rf {} +
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex" "$OUT/apkroot/lib/arm64-v8a"

echo "== [1/7] aapt2 compile"
"$BT/aapt2" compile --dir "$APP/res" -o "$OUT/res.zip"

echo "== [2/7] aapt2 link（AGP 会从 namespace 注入 package，这里手动注入）"
sed "s#<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">#<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\" package=\"$PKG\">#" \
  "$APP/AndroidManifest.xml" > "$OUT/AndroidManifest.xml"
grep -q "package=\"$PKG\"" "$OUT/AndroidManifest.xml" || { echo "manifest 注入 package 失败" >&2; exit 1; }
"$BT/aapt2" link -o "$OUT/app-unaligned.apk" -I "$ANDROID_JAR" \
  --manifest "$OUT/AndroidManifest.xml" --java "$OUT/gen" -A "$APP/assets" \
  --min-sdk-version 26 --target-sdk-version 34 \
  --version-code $VERSION_CODE --version-name $VERSION_NAME \
  "$OUT/res.zip"

echo "== [3/7] javac R.java"
javac -encoding UTF-8 -nowarn --release 17 -classpath "$ANDROID_JAR" -d "$OUT/classes" \
  $(find "$OUT/gen" -name '*.java')

echo "== [4/7] kotlinc"
kotlinc -jvm-target 17 -no-reflect \
  -classpath "$ANDROID_JAR:$OUT/classes" -d "$OUT/classes" \
  $(find "$APP/java" -name '*.kt')

echo "== [5/7] d8"
(cd "$OUT/classes" && jar cf "$OUT/app-classes.jar" .)
"$BT/d8" --debug --min-api 26 --lib "$ANDROID_JAR" --output "$OUT/dex" "$OUT/app-classes.jar" "$STDLIB"

echo "== [6/7] 打包 dex + jniLibs"
cp "$OUT/app-unaligned.apk" "$OUT/app-debug-unsigned.apk"
(cd "$OUT/dex" && zip -q -j "$OUT/app-debug-unsigned.apk" classes*.dex)
if [ -f "$APP/jniLibs/arm64-v8a/libfrpc.so" ]; then
  cp "$APP/jniLibs/arm64-v8a/libfrpc.so" "$OUT/apkroot/lib/arm64-v8a/"
  (cd "$OUT/apkroot" && zip -q "$OUT/app-debug-unsigned.apk" lib/arm64-v8a/libfrpc.so)
  echo "   已打入 lib/arm64-v8a/libfrpc.so"
else
  echo "   ⚠ 未找到 jniLibs/arm64-v8a/libfrpc.so：APK 不含 frpc（运行 scripts/download-frpc.sh）"
fi

echo "== [7/7] zipalign + apksigner"
if [ ! -f "$OUT/debug.keystore" ]; then
  # 标准 Android debug keystore 约定口令 "android"，仅用于调试签名
  keytool -genkeypair -keystore "$OUT/debug.keystore" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
"$BT/zipalign" -f -p 4 "$OUT/app-debug-unsigned.apk" "$OUT/app-debug-aligned.apk"
"$BT/apksigner" sign --ks "$OUT/debug.keystore" --ks-pass pass:android --key-pass pass:android \
  --ks-key-alias androiddebugkey --out "$OUT/app-debug.apk" "$OUT/app-debug-aligned.apk"
"$BT/apksigner" verify "$OUT/app-debug.apk"

mkdir -p "$ROOT/app/build/outputs/apk/debug"
cp "$OUT/app-debug.apk" "$ROOT/app/build/outputs/apk/debug/app-debug.apk"
echo "BUILD OK: app/build/outputs/apk/debug/app-debug.apk ($(du -h "$OUT/app-debug.apk" | cut -f1))"
