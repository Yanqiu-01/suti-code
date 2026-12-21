# APK 内置运行组件

固定来源和哈希见 `sources.json`、`native-sha256.json`，原始官方二进制包见 `packages/`，对应源码压缩包见 `sources/`，Termux 固定提交的构建配方见 `termux-recipes/`，完整许可见 `licenses/`。

- PRoot 5.1.107.104：Termux 官方 fork；GPL-2.0，完整原始 COPYING 含作者声明。
- talloc 2.5.0：Samba 上游；库源码许可证 LGPL-3.0，原始 Termux 包元数据标为 GPL-3.0。分发保留源码原始许可证，同时附 GPL-3.0 全文。
- libandroid-shmem 0.7：Termux 上游；BSD-3-Clause。
- Ubuntu Base 24.04.3 ARM64：首次准备时从 Ubuntu 官方下载，校验 SHA-256；不随 APK 分发。通过 Ubuntu 带签名的 APT 仓库安装语言工具。
- Android SDK：用户在应用中阅读并接受 Google SDK 许可后，从 Google 官方下载；不随 APK 分发。

## 从原始官方包重现 APK 执行文件

```sh
python3 tools/prepare-local-runtime.py
python3 tools/verify-local-runtime.py
```

准备脚本只重打包四个独立宿主可执行/共享库：将 PRoot 和 loader 命名为 Android 可提取的 `lib*.so`，将 talloc 的 SONAME 及 PRoot 的 DT_NEEDED 从 `libtalloc.so.2` 等长缩短为 `libtalloc.so`。不重排 ELF，不修改源码。完整变换在脚本中。

官方包本身以 `termux-recipes/` 中配方和 `sources.json` 记录的 Termux packages 提交构建；若从 C 源重编译，可在该提交的官方构建环境执行 `./build-package.sh -a aarch64 proot libtalloc libandroid-shmem`。对应源码已随交付源码包一并提供。

Android/Kotlin 端通过子进程协议调用 PRoot；不把 GPL 组件链接进 AndCode 的 Kotlin/Java 进程。未复制 RikkaHub 或 DroidNative 应用代码。
