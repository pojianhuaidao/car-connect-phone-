package com.andrerinas.openheadunit;

/**
 * 执行一条 shell 命令（Shizuku 用户服务，shell uid）。
 *
 * 返回值格式：第一行 {@code exit=<退出码>}，其后为合并后的 stdout+stderr。
 *
 * 原先只返回 int 退出码；在线更新安装需要解析 {@code pm install} 的
 * "Success" / "Failure [INSTALL_FAILED_*]" 输出才能回退系统安装界面（见
 * com.qplay.app.update.InstallDispatcher），故改为回传输出。服务端与客户端
 * 均在本应用内，无跨端兼容问题。
 */
interface IShizuku {
    String execShell(String command);
}
