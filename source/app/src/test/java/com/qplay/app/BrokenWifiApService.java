package com.qplay.app;

/** 缺一个注入目标字段（mIsSystemApEnabled）——验证降级路径。 */
public class BrokenWifiApService {
    public String mSsid;
    public String mPassphrase;
    public int mChannel;
    public String mIpAddress;
    public String mMac;
    public Runnable mApInfoNotifier;

    private void notifyOnApCreated(String ssid, String password, String ip, String mac, int frequency) {
    }
}
