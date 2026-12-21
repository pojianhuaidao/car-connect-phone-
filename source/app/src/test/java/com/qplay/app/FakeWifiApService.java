package com.qplay.app;

/**
 * 反编译 {@code WifiApService} 的字段级仿真（仅单测用）。
 *
 * 字段名与反编译源 26–45 行逐一对齐，{@code ApServiceInjector} 按这些名字反射写入；
 * {@code notifyOnApCreated} 同为 private，签名 (String,String,String,String,int)。
 */
public class FakeWifiApService {

    public String mSsid;
    public String mPassphrase;
    public String mMac;
    public String mIpAddress;
    public int mChannel = 36;
    public boolean mIsSystemApEnabled;
    public Runnable mApInfoNotifier;

    // notifyOnApCreated 的录制槽
    public int notifyCount;
    public String lastSsid;
    public String lastPassword;
    public String lastIp;
    public String lastMac;
    public int lastFrequency = -1;

    private void notifyOnApCreated(String ssid, String password, String ip, String mac, int frequency) {
        notifyCount++;
        lastSsid = ssid;
        lastPassword = password;
        lastIp = ip;
        lastMac = mac;
        lastFrequency = frequency;
    }
}
