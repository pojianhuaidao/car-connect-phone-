/*
 * libqatfork.so —— __register_atfork 的 no-op shim（Android 5.x 兼容层）
 *
 * 背景：
 *   ICCOA SDK 的 libovmsink.so / libusbio.so 都引用 __register_atfork，该符号由 bionic
 *   自 Android 6.0（API 23）起提供。Android 5.x 上 dlopen 这些库必然
 *   UnsatisfiedLinkError(__register_atfork)，SDK init 连第一道门都进不去。
 *
 * 做法：
 *   随包带一个同名导出该符号的极简 so。API < 23 时先用 System.loadLibrary("qatfork")
 *   把它载入进程，之后 SDK 加载原生库时那条未定义符号就解析到这里。
 *   车机进程不做 fork，atfork 处理器留空即可，无副作用。
 *
 * 构建：
 *   tools/atfork_shim/build.ps1（需要 NDK r26d 及以上）
 *   约定产物大小：arm64-v8a 5040 B / armeabi-v7a 3536 B（与上游 0.8.25 随包二进制同源）。
 *
 * 注意：
 *   上游 0.8.21 起已废弃此前用 tools/gen_atfork_shim.py 手工拼装 ELF 的做法 ——
 *   手工 ELF 段对齐全违规、缺节头表，会在真实 bionic（5.1 / 6.0）上被 CheckPhdr 拒载。
 *   本文件是唯一可维护的生成方式，不要再回到手工拼 ELF。
 */

int __register_atfork(void *prepare, void *parent, void *child, void *dso_handle) {
    (void) prepare;
    (void) parent;
    (void) child;
    (void) dso_handle;
    return 0;
}
