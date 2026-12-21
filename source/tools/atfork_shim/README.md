# atfork shim（libqatfork.so）

Android 5.x 兼容层：给 ICCOA SDK 的原生库补齐 `__register_atfork`（bionic 自 API 23 起才提供）。

## 内容

| 文件 | 说明 |
|---|---|
| `qatfork.c` | 5 行 no-op `__register_atfork` 实现，唯一可维护的生成方式 |
| `build.ps1` | 用 NDK clang 编译 arm64-v8a / armeabi-v7a，产物写入 `app/src/main/jniLibs/<abi>/` |

随包二进制（已就位，取自上游 QPlay 0.8.25）：

- `app/src/main/jniLibs/arm64-v8a/libqatfork.so` — 5040 B
- `app/src/main/jniLibs/armeabi-v7a/libqatfork.so` — 3536 B

## 加载点

`IccoaManager.initSdk()`：`Build.VERSION.SDK_INT < 23` 时先 `System.loadLibrary("qatfork")`，
成功则继续尝试 `adapter.init()`；失败仅记日志并走 `startFallbackRescue()`，不影响 BLE 兜底广播。

## 为什么没有 gen_atfork_shim.py

上游 0.8.13 起曾用 `tools/gen_atfork_shim.py` 手工拼装 ELF，0.8.21 已废弃并删除：手工 ELF 段对齐全违规、
缺节头表、W+X 合并段，在真实 bionic（5.1 的 CheckPhdr / 6.0 的 CFI）上会被拒载。
改用 NDK 真编译器生成标准 ELF 后 6.0+ 强制加载实测通过。**不要重新引入手工拼装路线。**
