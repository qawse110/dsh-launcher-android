# @deepseek-ai/node-addon-system Android arm64 flock binding

本目录携带 DSH 0.3.0-rc.4 所需 POSIX flock 的 Android arm64 构建，用于修复
`ERR_FLOCK_UNSUPPORTED_PLATFORM: flock is not supported on android-arm64`。

## 来源与许可

- 上游 npm 包：`@deepseek-ai/node-addon-system@0.1.2`（DeepSeek Harness 依赖）。
- 上游原生源码：[`flock.c`](flock.c)，原样取自该 npm tarball 的 `src/flock.c`，未修改。
- 上游随包 `LICENSE` 原文保存在 [`LICENSE`](LICENSE)：MIT License, Copyright (c) 2026 DeepSeek。
  注意：该版本 `package.json` 的 `license` 字段写的是 BSD-3-Clause，但实际随包 LICENSE 文本为 MIT；
  此处按随包 LICENSE 原文保留，发布前可向上游确认元数据不一致。
- 该 addon 使用 Node-API v8；Node-API 头文件来自构建期依赖 `node-api-headers@1.9.0`，未随 APK 分发。

## 构建记录

- 编译工具：Android NDK 26.3.11579264，`aarch64-linux-android24-clang`（arm64-v8a，API 24）。
- 编译选项：`-shared -fPIC -O2 -fvisibility=hidden -Wl,-soname,flock-arm64.node -Wl,-z,max-page-size=16384`。
- 产物：`android-arm64/flock-arm64.node`，11,672 字节。
- SHA-256：`815783b38a2590988667e4c68764b0b5d52c1ff97886a37e235fda6cbdfb652f`。
- ELF 只依赖 Android bionic 的 `libdl.so`、`libc.so`；未定义符号为 Node 宿主导出的23个 `napi_*` 和 bionic 的 `flock`/`calloc`/`free`/`__errno` 等。

复现命令（在仓库根目录运行，NDK_ROOT 指向 NDK 26，HEADERS 指向 npm `node-api-headers@1.9.0/package/include`）：

```sh
"$NDK_ROOT/toolchains/llvm/prebuilt/windows-x86_64/bin/clang.exe" \
  --target=aarch64-linux-android24 -shared -fPIC -O2 -fvisibility=hidden \
  -I"$HEADERS" -o third_party/node-addon-system/android-arm64/flock-arm64.node \
  third_party/node-addon-system/flock.c \
  -Wl,-soname,flock-arm64.node -Wl,-z,max-page-size=16384
```

## 分发方式与契约

`app/src/main/assets/stub-dsh.mjs` 内嵌该产物的 Base64（二者应保持字节一致）。安装/启动时
stub 找到 pnpm/npm 布局下的 `@deepseek-ai/node-addon-system/lib/flock.js`，将二进制写到同目录
`flock-android-arm64.node`（0700），并以同导出 `tryLockExclusive(fd)` 的小型 ESM 包装器替换原文件。
原生绑定对调用方 fd 执行非阻塞 `flock(fd, LOCK_EX | LOCK_NB)`，成功回调 errno 0，竞争返回 11(EAGAIN)；
包装器保持上游错误形态（code=`EAGAIN`/`EWOULDBLOCK`、errno、syscall=`flock`），由 DSH 的 jsonl 与 sqlite
持久化 lease 共用；不修改 DSH 包、不改变由 close 释放锁的生命周期。
