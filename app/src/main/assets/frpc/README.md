# frpc 二进制放置说明

- 主路径：`app/src/main/jniLibs/arm64-v8a/libfrpc.so`（官方 frp_<ver>_android_arm64 里的 `frpc` 改名）。
  Android 10+（targetSdk ≥ 29）禁止 exec 应用私有目录里的文件，只有 APK 自带、由系统解压到
  nativeLibraryDir 的文件才能执行，所以默认放这里。
- 兜底路径：本目录下的 `frpc`（`scripts/download-frpc.sh --also-assets`），App 会复制到私有目录
  chmod +x 后尝试执行；直接 exec 失败会再尝试 `/system/bin/linker64 frpc`（未真机验证）。
- 两处都没有时，App 状态页显示“frpc 二进制缺失”，SOCKS5 仍可运行。

`VERSION` / `SHA256` 由下载脚本写入，记录内置的 frp 版本与官方包校验值。
