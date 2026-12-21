package com.qplay.app;

/** 字段齐全但没有 notifyOnApCreated 方法——验证降级路径。 */
public class NoNotifyWifiApService {
    public String mSsid;
    public String mPassphrase;
    public int mChannel;
    public String mIpAddress;
    public String mMac;
    public boolean mIsSystemApEnabled;
    public Runnable mApInfoNotifier;
}
