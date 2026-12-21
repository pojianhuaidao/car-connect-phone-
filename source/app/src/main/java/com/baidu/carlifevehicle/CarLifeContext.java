package com.baidu.carlifevehicle;

import android.content.Context;

/**
 * Global context holder for CarLife SDK (replaces deleted BaseActivity.mContext).
 * CarLifeManager calls set() during init.
 */
public class CarLifeContext {
    private static Context sContext;

    public static void set(Context context) {
        sContext = context.getApplicationContext();
    }

    public static Context get() {
        return sContext;
    }
}
